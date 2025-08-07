package com.ksyun.campus.metaserver.services;

import com.ksyun.campus.metaserver.util.ZkUtil; // 确保引入的是我们复用的 ZkUtil
import lombok.extern.slf4j.Slf4j;
import org.apache.zookeeper.*;
import org.apache.zookeeper.data.Stat;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.Collections;
import java.util.List;

/**
 * 负责 MetaServer 启动时向 ZooKeeper 注册，并参与主节点选举的服务。
 * 它实现了 ApplicationRunner 接口，因此会在 Spring Boot 应用启动后自动运行。
 * 它也实现了 Watcher 接口，用于接收来自 ZooKeeper 的关于前置节点消失的通知。
 */
@Component
@Slf4j
public class RegistService implements ApplicationRunner, Watcher {

    @Autowired
    private ZkUtil zkUtil; // 注入由 ZkConfig 创建的 ZkUtil Bean

    @Autowired
    private Environment environment;

    @Autowired
    private MetaService metaService;

    // ZooKeeper 中用于领导者选举的父路径
    private static final String LEADER_ELECTION_PATH = "/minfs/metaservers";
    // ZooKeeper 中用于存储当前 Master 信息的路径
    private static final String MASTER_INFO_PATH = "/minfs/master";

    // 用于存储本实例在 ZooKeeper 中创建的临时有序节点的完整路径
    private String myZNodePath;

    /**
     * Spring Boot 应用启动完成后，会自动调用此 run 方法。
     * @param args 应用程序启动参数
     */
    @Override
    public void run(ApplicationArguments args) throws Exception {
        registToCenter();
    }

    /**
     * 向 ZooKeeper 注册本实例并启动选举流程。
     */
    public void registToCenter() throws Exception {
        ZooKeeper zk = zkUtil.getZooKeeper();

        // 1. 确保选举的父路径存在，如果不存在则创建
        if (zk.exists(LEADER_ELECTION_PATH, false) == null) {
            try {
                // 原生API需要手动递归创建父路径
                if (zk.exists("/minfs", false) == null) {
                    zk.create("/minfs", new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
                }
                zk.create(LEADER_ELECTION_PATH, new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
                log.info("【MetaServer注册】成功创建选举父路径: {}", LEADER_ELECTION_PATH);
            } catch (KeeperException.NodeExistsException ignore) {
                // 并发创建时，节点可能已存在，属于正常情况
            }
        }

        // 2. 准备本实例的标识信息，并创建临时有序节点
        String host = InetAddress.getLocalHost().getHostAddress();
        String port = environment.getProperty("server.port", "8080");
        String instanceId = host + ":" + port;
        String nodePathPrefix = LEADER_ELECTION_PATH + "/ms-";

        myZNodePath = zk.create(nodePathPrefix, instanceId.getBytes(), ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.EPHEMERAL_SEQUENTIAL);
        log.info("【MetaServer注册】本实例 {} 已在 ZK 创建节点: {}", instanceId, myZNodePath);

        // 3. 开始执行选举检查
        checkLeader();
    }

    /**
     * 检查本实例在所有候选者中是否为领导者（序号最小）。
     */
    private void checkLeader() throws Exception {
        ZooKeeper zk = zkUtil.getZooKeeper();

        // 获取所有候选者节点，并按序号排序
        List<String> children = zk.getChildren(LEADER_ELECTION_PATH, false);
        Collections.sort(children);

        // 从完整路径中截取出节点名
        String myNodeName = myZNodePath.substring(LEADER_ELECTION_PATH.length() + 1);

        // 在排序后的列表中找到自己的位置
        int myIndex = children.indexOf(myNodeName);

        if (myIndex == -1) {
            log.error("【主节点选举】严重错误：在子节点列表中找不到自己创建的节点 {}！可能需要重启服务。", myNodeName);
            return;
        }

        if (myIndex == 0) {
            // 如果索引为0，说明自己的序号最小，成为领导者
            becomeLeader();
        } else {
            // 否则，成为追随者，并监听序号恰好在自己前面的那个节点
            String predecessorNodeName = children.get(myIndex - 1);
            watchPredecessor(predecessorNodeName);
        }
    }

    /**
     * 当实例成为领导者时，执行此方法。
     */
    private void becomeLeader() throws Exception {
        log.info("【主节点选举】本实例 {} 已成功当选为主节点 (Master)!", myZNodePath);

        ZooKeeper zk = zkUtil.getZooKeeper();

        // a. 获取自己节点中存储的数据（即 "ip:port"）
        byte[] myData = zk.getData(myZNodePath, false, null);

        // b. 将自己的信息写入到公共的 Master 信息节点，供客户端发现
        if (zk.exists(MASTER_INFO_PATH, false) != null) {
            zk.setData(MASTER_INFO_PATH, myData, -1);
        } else {
            zk.create(MASTER_INFO_PATH, myData, ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
        }
        log.info("【主节点选举】已将主节点信息 '{}' 写入 ZK 路径: {}", new String(myData), MASTER_INFO_PATH);

        // c. 通知 MetaService 更新其角色状态
        metaService.setRole(true);
    }

    /**
     * 当实例成为追随者时，执行此方法来监听前一个节点。
     * @param predecessorNodeName 序号在自己前面的节点的名称
     */
    private void watchPredecessor(String predecessorNodeName) throws Exception {
        ZooKeeper zk = zkUtil.getZooKeeper();
        String predecessorPath = LEADER_ELECTION_PATH + "/" + predecessorNodeName;
        log.info("【主节点选举】本实例 {} 是从节点 (Slave)，正在监听前一个节点: {}", myZNodePath, predecessorPath);

        // 使用 exists API 为前置节点设置一个一次性的 Watcher。
        // 当该节点被删除时，Watcher 会被触发。
        // 第三个参数 `this` 表示由当前 RegistService 实例来处理 Watcher 事件。
        Stat stat = zk.exists(predecessorPath, this);

        // 这是一个竞态条件处理：如果在我们设置监听的瞬间，前一个节点恰好已经消失了，
        // 那么 stat 会返回 null，Watcher 不会被设置。此时需要立即重新检查选举。
        if (stat == null) {
            log.warn("【主节点选举】尝试监听时，前置节点 {} 已消失，立即重新进行选举检查。", predecessorPath);
            checkLeader();
        }
    }

    /**
     * 实现了 Watcher 接口的 process 方法。
     * 当被监听的事件（即前置节点被删除）发生时，此方法由 ZooKeeper 的事件线程调用。
     * @param event 描述事件信息的对象
     */
    @Override
    public void process(WatchedEvent event) {
        // 我们只关心“节点被删除”这一类型的事件
        if (event.getType() == Event.EventType.NodeDeleted) {
            log.info("【主节点选举】监听到前置节点 {} 已被删除，重新开始选举检查...", event.getPath());
            try {
                // 收到通知后，立即重新执行选举检查逻辑，看看自己是否能成为新的领导者
                checkLeader();
            } catch (Exception e) {
                log.error("【主节点选举】在处理前置节点删除事件并重新选举时发生错误", e);
            }
        }
    }
}