/*
package com.ksyun.campus.metaserver.services;

// 引入所有需要的类
import com.ksyun.campus.metaserver.replication.WalPublisher;
import com.ksyun.campus.metaserver.replication.WalSubscriber;
import lombok.extern.slf4j.Slf4j;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.recipes.cache.NodeCache;
import org.apache.curator.framework.recipes.cache.NodeCacheListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

*/
/**
 * 主从复制调度服务。
 * 这是一个核心的状态管理器，负责根据 Leader 选举结果，动态地在本实例上
 * 启动或停止 Publisher (Master角色) 或 Subscriber (Slave角色)。
 *//*

@Service
@Slf4j
public class ReplicationService {

    // --- 注入的 Spring Beans ---
    @Autowired
    private CuratorFramework client;
    @Autowired
    private RegistService registService;

    // --- 从 application.properties 读取的配置 ---
    @Value("${sqlite.path}")
    private String dbPath;
    @Value("${replication.port}")
    private int replicationPort;

    // --- 复制组件实例 ---
    private WalPublisher publisher;
    private WalSubscriber subscriber;
    private Thread publisherThread;
    private Thread subscriberThread;

    // --- 状态变量 ---
    private volatile String currentMasterAddress; // 缓存从 ZK 读取的当前 Master 地址
    private NodeCache masterNodeCache; // Curator 提供的节点监听器，比原生 Watcher 更健壮

    */
/**
     * 服务初始化方法，在 Spring Bean 创建后执行。
     *//*

    @PostConstruct
    public void init() throws Exception {
        // 服务启动时，立即开始监听 Master 地址的变化
        watchMasterNode();
    }

    */
/**
     * 服务关闭前的清理方法。
     *//*

    @PreDestroy
    public void shutdown() {
        log.info("[复制服务] 正在关闭...");
        stopPublisher();
        stopSubscriber();
        try {
            if (masterNodeCache != null) {
                masterNodeCache.close();
            }
        } catch (Exception e) {
            log.error("[复制服务] 关闭 Master 节点监听器时出错", e);
        }
    }

    // --- 由 RegistService 调用的公共 API ---

    */
/**
     * 当本实例被选举为 Leader 时，由 RegistService 调用此方法。
     * 职责：将当前实例的角色提升为 Master。
     *//*

    public synchronized void promoteToMaster() throws Exception {
        log.info("[复制服务] 接收到提升为 MASTER 的信号 (实例: {})。", registService.getInstanceId());
        // 1. 停止作为 Slave 的一切活动
        stopSubscriber();
        // 2. 启动作为 Master 的活动
        startPublisher();
    }

    */
/**
     * 当本实例失去 Leader 身份时，由 RegistService 调用此方法。
     * 职责：将当前实例的角色降级为 Slave。
     *//*

    public synchronized void demoteToSlave() throws Exception {
        log.info("[复制服务] 接收到降级为 SLAVE 的信号 (实例: {})。", registService.getInstanceId());
        // 1. 停止作为 Master 的一切活动
        stopPublisher();
        // 2. 根据最新的 Master 地址，尝试启动作为 Slave 的活动
        updateMasterAndStartSubscriber();
    }

    // --- 内部核心逻辑 ---

    */
/**
     * 使用 Curator 的 NodeCache 来持续监听 /minfs/master 节点的数据变化。
     * 这是所有非 Leader 节点能够动态发现和跟随新 Leader 的关键。
     *//*

    private void watchMasterNode() throws Exception {
        // ZK 中存储 Master 信息的节点路径
        final String ZK_MASTER_INFO_PATH = "/minfs/master";

        masterNodeCache = new NodeCache(client, ZK_MASTER_INFO_PATH);

        NodeCacheListener listener = () -> {
            log.info("[复制服务] 检测到 Master 节点信息变更，重新同步状态...");
            // 收到任何变更，都重新获取 Master 地址并决定是否重启 Subscriber
            updateMasterAndStartSubscriber();
        };

        masterNodeCache.getListenable().addListener(listener);
        masterNodeCache.start(true); // true 表示启动时立即从 ZK 加载一次初始数据

        log.info("[复制服务] 已成功启动对 Master 节点 {} 的监听。", ZK_MASTER_INFO_PATH);
    }

    */
/**
     * 更新缓存的 Master 地址，并根据新地址和当前角色决定是否启动/重启 Subscriber。
     *//*

    private synchronized void updateMasterAndStartSubscriber() {
        try {
            byte[] data = masterNodeCache.getCurrentData() != null ? masterNodeCache.getCurrentData().getData() : null;
            String newMasterAddress = (data != null && data.length > 0) ? new String(data, StandardCharsets.UTF_8) : null;

            // 如果地址没有变化，则无需任何操作
            if (Objects.equals(newMasterAddress, currentMasterAddress)) {
                return;
            }

            log.info("[复制服务] Master 地址已更新。旧地址: '{}', 新地址: '{}'", currentMasterAddress, newMasterAddress);
            currentMasterAddress = newMasterAddress;

            // 关键决策点：只有当我不是 Leader 时，我才需要作为 Slave 去同步
            if (!registService.isLeader()) {
                stopSubscriber(); // 先停止连接旧 Master 的 Subscriber
                startSubscriber();  // 再启动连接新 Master 的 Subscriber
            }
        } catch (Exception e) {
            log.error("[复制服务] 获取或监听 Master 节点数据失败，停止所有复制活动。", e);
            currentMasterAddress = null;
            stopSubscriber();
        }
    }

    */
/**
     * 启动 Publisher 线程。
     *//*

    private void startPublisher() {
        if (publisher == null) {
            log.info("[复制服务] 正在启动 WalPublisher (端口: {})...", replicationPort);
            publisher = new WalPublisher(dbPath, replicationPort);
            publisherThread = new Thread(() -> {
                try {
                    publisher.start();
                } catch (Exception e) {
                    // 检查 isRunning 是为了避免在正常关闭时也打印错误日志
                    if (publisher != null && publisher.isRunning()) log.error("WalPublisher 线程异常退出", e);
                }
            });
            publisherThread.setName("wal-publisher-thread");
            publisherThread.start();
        }
    }

    */
/**
     * 启动 Subscriber 线程。
     *//*

    private void startSubscriber() throws Exception {
        // 防止重复启动
        if (subscriberThread != null && subscriberThread.isAlive()) {
            return;
        }

        // 多重安全检查
        if (registService.isLeader()) {
            log.info("[复制服务] 本实例是 Leader，不会启动 Subscriber。");
            return;
        }
        if (currentMasterAddress == null) {
            log.warn("[复制服务] 无法启动 Subscriber：Master 地址未知。");
            return;
        }
        if (currentMasterAddress.equals(registService.getInstanceId())) {
            log.warn("[复制服务] 无法启动 Subscriber：Master 地址是本机地址，但本机不是 Leader，可能 ZK 信息有延迟。等待下次更新...");
            return;
        }

        if (subscriber == null) {
            String[] parts = currentMasterAddress.split(":");
            String masterHost = parts[0];
            log.info("[复制服务] 正在启动 WalSubscriber，准备连接到 Master ({})", currentMasterAddress);
            subscriber = new WalSubscriber(masterHost, replicationPort, dbPath);
            subscriberThread = new Thread(() -> {
                try {
                    subscriber.start();
                } catch (Exception e) {
                    if (subscriber != null && subscriber.isRunning()) log.error("WalSubscriber 线程异常退出", e);
                }
            });
            subscriberThread.setName("wal-subscriber-thread");
            subscriberThread.start();
        }
    }

    */
/**
     * 优雅地停止 Publisher 线程和资源。
     *//*

    private void stopPublisher() {
        if (publisher != null) {
            publisher.stop();
            publisher = null;
        }
        if (publisherThread != null) {
            publisherThread.interrupt();
            try {
                // 等待线程一小段时间以确保其结束
                publisherThread.join(1000);
            } catch (InterruptedException ignored) {}
            publisherThread = null;
        }
    }

    */
/**
     * 优雅地停止 Subscriber 线程和资源。
     *//*

    private void stopSubscriber() {
        if (subscriber != null) {
            subscriber.stop();
            subscriber = null;
        }
        if (subscriberThread != null) {
            subscriberThread.interrupt();
            try {
                subscriberThread.join(1000);
            } catch (InterruptedException ignored) {}
            subscriberThread = null;
        }
    }
}*/
