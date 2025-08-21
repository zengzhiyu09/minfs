package com.ksyun.campus.metaserver.services;

import lombok.extern.slf4j.Slf4j;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.api.CuratorWatcher;
import org.apache.zookeeper.CreateMode;
import org.apache.zookeeper.WatchedEvent;
import org.apache.zookeeper.Watcher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.stereotype.Component;
import javax.annotation.PreDestroy;
import java.net.InetAddress;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
public class RegistService implements ApplicationRunner {

    @Autowired
    private CuratorFramework client;

    @Autowired
    private ServletWebServerApplicationContext context;

    // --- 路径常量 ---
    private static final String REGISTRY_ROOT = "/minfs/metaServers";
    private static final String ELECTION_ROOT = "/minfs/election";
    private static final String MASTER_PARENT_PATH = "/minfs/master"; // Master子节点的父路径

    // --- 实例状态变量 ---
    private String myRegistryPath; // 当前实例的服务注册节点路径
    private String myZNodePath;    // 当前实例的选举节点路径
    private String myMasterNodePath; // 当前实例作为Master时创建的宣告节点路径
    private final AtomicBoolean isLeader = new AtomicBoolean(false);
    @Autowired
    private MetaService metaService;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        // 在应用启动时，执行注册和选举
        registerAndElect();
    }

    public void registerAndElect() throws Exception {
        // 1. 确保所有需要的父路径都存在
        createParentPathsIfNeeded();

        // 2. 注册自己的实例信息，用于服务发现
        myRegistryPath = client.create()
                .withMode(CreateMode.EPHEMERAL)
                .forPath(REGISTRY_ROOT + "/" + getInstanceId());
        log.info("实例 {} 成功注册到 {}", getInstanceId(), REGISTRY_ROOT);

        // 3. 参与Leader选举，创建临时顺序节点
        myZNodePath = client.create()
                .withMode(CreateMode.EPHEMERAL_SEQUENTIAL)
                .forPath(ELECTION_ROOT + "/node-");
        log.info("实例 {} 参与选举，创建节点 {}", getInstanceId(), myZNodePath);

        // 4. 触发第一次选举检查
        attemptToBecomeLeader();
    }

    /**
     * 核心选举逻辑：检查自己是否应该成为Leader。
     */
    private synchronized void attemptToBecomeLeader() throws Exception {
        List<String> children = client.getChildren().forPath(ELECTION_ROOT);
        Collections.sort(children);

        String myNodeName = myZNodePath.substring(ELECTION_ROOT.length() + 1);

        // 如果我是最小的节点
        if (!children.isEmpty() && myNodeName.equals(children.get(0))) {
            // 防止重复执行 becomeLeader 逻辑
            if (!isLeader.getAndSet(true)) {
                becomeLeader();
            }
        } else {
            // 如果我不是 Leader，确保 isLeader 状态为 false
            isLeader.set(false);
            // 找到我前面的那个节点并监听它
            int myIndex = children.indexOf(myNodeName);
            if (myIndex > 0) {
                String previousNodePath = ELECTION_ROOT + "/" + children.get(myIndex - 1);
                watchPreviousNode(previousNodePath);
            } else if (myIndex == -1) {
                log.error("严重错误：在选举列表中找不到自己的节点 {}，可能需要重启或重试。", myZNodePath);
            }
        }
    }

    /**
     * 使用 CuratorWatcher 监听前一个节点是否被删除。
     */
    private void watchPreviousNode(String path) throws Exception {
        CuratorWatcher watcher = event -> {
            if (event.getType() == Watcher.Event.EventType.NodeDeleted) {
                log.info("检测到前置节点 {} 已删除，重新尝试成为Leader...", event.getPath());
                attemptToBecomeLeader();
            }
        };

        // 设置监听：如果前一个节点还存在，就监听它
        if (client.checkExists().usingWatcher(watcher).forPath(path) != null) {
            log.info("我不是Leader，正在监听前一个节点: {}", path);
        } else {
            // 如果在我设置监听的瞬间，前一个节点恰好也挂了，那么立即重新检查
            log.warn("准备监听的节点 {} 已不存在，立即重新选举", path);
            attemptToBecomeLeader();
        }
    }

    /**
     * 当成为Leader后，执行的操作：在/minfs/master下创建自己的宣告节点。
     */
    private void becomeLeader() throws Exception {
        log.info("实例 {} 成功当选为 LEADER！", getInstanceId());
        isLeader.set(true);

        // 1. 清理可能存在的旧的Master子节点
        List<String> oldMasters = client.getChildren().forPath(MASTER_PARENT_PATH);
        for (String oldMaster : oldMasters) {
            log.warn("发现旧的Master宣告节点 {}，正在清理...", oldMaster);
            try {
                client.delete().forPath(MASTER_PARENT_PATH + "/" + oldMaster);
            } catch (Exception e) {
                log.error("清理旧Master节点 {} 失败", oldMaster, e);
            }
        }

        // 2. 创建自己的Master宣告节点
        myMasterNodePath = MASTER_PARENT_PATH + "/" + getInstanceId();
        try {
            client.create()
                    .withMode(CreateMode.EPHEMERAL) // 必须是临时的！
                    .forPath(myMasterNodePath);
            log.info("作为Leader，已成功在 {} 下创建主节点宣告 {}", MASTER_PARENT_PATH, myMasterNodePath);
            metaService.init();
        } catch (Exception e) {
            log.error("作为Leader，创建主节点宣告 {} 失败！可能存在竞争，将放弃Leader身份并重新选举。", myMasterNodePath, e);
            isLeader.set(false);
            attemptToBecomeLeader(); // 立即重新尝试
        }
    }

    /**
     * 检查当前实例是否为 Leader。
     */
    public boolean isLeader() {
        return isLeader.get();
    }

    @PreDestroy
    public void cleanUp() {
        log.info("服务关闭，节点 {}, {} 和 {} 将被ZK自动清理。", myRegistryPath, myZNodePath, myMasterNodePath);
        if (client != null) {
            client.close();
            log.info("Curator客户端已关闭。");
        }
    }

    private void createParentPathsIfNeeded() throws Exception {
        for (String path : new String[]{REGISTRY_ROOT, ELECTION_ROOT, MASTER_PARENT_PATH}) {
            if (client.checkExists().forPath(path) == null) {
                client.create().creatingParentsIfNeeded().withMode(CreateMode.PERSISTENT).forPath(path);
            }
        }
    }

    public String getInstanceId() throws Exception {
        String host = InetAddress.getLocalHost().getHostAddress();
        WebServer server = context.getWebServer();
        int port = server.getPort();
        return host + ":" + port;
    }
}