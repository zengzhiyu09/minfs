package com.ksyun.campus.client.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.zookeeper.*;
import org.apache.zookeeper.data.Stat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
public class ZkUtil {

    private final String zkAddress;

    private static final int SESSION_TIMEOUT = 5000; // 会话超时时间，单位：毫秒
    private ZooKeeper zooKeeper;

    // 在 ZooKeeper 中约定的路径
    private static final String MASTER_META_SERVER_PATH = "/minfs/metaServers/master"; // 存储主节点地址的路径
    private static final String PARENT_PATH = "/minfs/metaServers";                   // 父路径

    // 使用原子引用类型，保证多线程环境下对 Master 地址的读写安全
    private final AtomicReference<String> masterServerAddress = new AtomicReference<>();

    // 使用CountDownLatch来同步，确保在 ZK 完全初始化完成前，外部调用会阻塞等待
    private volatile CountDownLatch initializationLatch = new CountDownLatch(1);

    /**
     * 公开的构造函数，用于创建 ZkUtil 实例。
     * @param zkAddress ZooKeeper 连接地址，例如 "host1:2181,host2:2181"
     */
    public ZkUtil(String zkAddress) {
        if (zkAddress == null || zkAddress.trim().isEmpty()) {
            throw new IllegalArgumentException("ZooKeeper地址不能为空");
        }
        this.zkAddress = zkAddress;
    }

    /**
     * 3. 公开的初始化方法。
     * 移除了 @PostConstruct 注解。此方法必须由创建 ZkUtil 实例的代码手动调用。
     */
    public void init() {
        connect();
    }

    /**
     * 核心的连接与初始化逻辑。
     * 使用 synchronized 确保在会话过期等场景下不会发生并发重连。
     */
    private synchronized void connect() {
        try {
            initializationLatch = new CountDownLatch(1);
            log.info("【ZkUtil】开始尝试连接 ZooKeeper，地址: {}", zkAddress);
            zooKeeper = new ZooKeeper(zkAddress, SESSION_TIMEOUT, new GlobalWatcher());

            boolean connected = initializationLatch.await(10, TimeUnit.SECONDS);
            if (!connected) {
                // 在SDK中，抛出运行时异常通常是合理的，因为它表示一个无法恢复的配置或环境问题
                throw new IllegalStateException("【ZkUtil】等待 ZooKeeper 连接超时！请检查ZK服务是否可用以及地址是否正确: " + zkAddress);
            }
            log.info("【ZkUtil】ZooKeeper 客户端已成功连接。");

        } catch (IOException | InterruptedException e) {
            log.error("【ZkUtil】建立 ZooKeeper 连接失败，将在2秒后重试...", e);
            try {
                Thread.sleep(2000);
                connect(); // 失败后递归调用进行重连
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt(); // 恢复中断状态
            }
        }
    }


    /**
     * 全局 Watcher，主要负责处理客户端与服务器之间的连接状态变更。
     * (内部类，保持不变)
     */
    private class GlobalWatcher implements Watcher {
        @Override
        public void process(WatchedEvent event) {
            if (event.getState() == Event.KeeperState.SyncConnected) {
                log.info("【全局Watcher】与 ZooKeeper 的连接已建立或恢复。");
                initializationLatch.countDown();
                setupMasterNodeWatcher();
            } else if (event.getState() == Event.KeeperState.Disconnected) {
                log.warn("【全局Watcher】与 ZooKeeper 的连接已断开，客户端将自动尝试重连...");
            } else if (event.getState() == Event.KeeperState.Expired) {
                log.error("【全局Watcher】ZooKeeper 会话已过期！必须重新初始化所有连接和监听器。");
                closeQuietly();
                connect();
            }
        }
    }

    /**
     * 专门负责监听 Master 节点的 Watcher。
     * (内部类，保持不变)
     */
    private class MasterNodeWatcher implements Watcher {
        @Override
        public void process(WatchedEvent event) {
            log.debug("【Master节点Watcher】被触发，路径: {}, 事件类型: {}", event.getPath(), event.getType());
            setupMasterNodeWatcher();
        }
    }

    /**
     * 设置对 Master 节点的监听。
     * (核心逻辑，保持不变)
     */
    private void setupMasterNodeWatcher() {
        try {
            Stat parentStat = zooKeeper.exists(PARENT_PATH, false);
            if (parentStat == null) {
                try {
                    zooKeeper.create(PARENT_PATH, new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
                    log.info("【ZkUtil】父路径 {} 不存在，已成功创建。", PARENT_PATH);
                } catch (KeeperException.NodeExistsException ignore) { /* ignore */ }
            }

            Stat stat = zooKeeper.exists(MASTER_META_SERVER_PATH, new MasterNodeWatcher());

            if (stat != null) {
                byte[] data = zooKeeper.getData(MASTER_META_SERVER_PATH, new MasterNodeWatcher(), stat);
                String newAddress = new String(data, StandardCharsets.UTF_8);
                String oldAddress = masterServerAddress.getAndSet(newAddress);
                if (!newAddress.equals(oldAddress)) {
                    log.info("【ZkUtil】主 MetaServer 地址已更新。旧地址: '{}', 新地址: '{}'", oldAddress, newAddress);
                }
            } else {
                String oldAddress = masterServerAddress.getAndSet(null);
                if (oldAddress != null) {
                    log.warn("【ZkUtil】主 MetaServer 节点已消失（可能发生宕机）。旧地址是: '{}'", oldAddress);
                }
            }
        } catch (KeeperException | InterruptedException e) {
            log.error("【ZkUtil】设置 Master 节点监听时发生异常", e);
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }


    /**
     * 公共方法，获取当前的主 metaServer 地址。
     * (保持不变)
     */
    public String getMasterServerAddress() {
        try {
            if (!initializationLatch.await(5, TimeUnit.SECONDS)) {
                log.warn("【ZkUtil】获取 Master 地址时，等待 ZK 初始化超时。");
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("【ZkUtil】等待 ZK 初始化时线程被中断。");
            return null;
        }
        return masterServerAddress.get();
    }

    /**
     * 获取底层的 ZooKeeper 客户端实例。
     * (保持不变)
     */
    public ZooKeeper getZooKeeper() {
        return zooKeeper;
    }

    /**
     * 安全地关闭 ZooKeeper 连接。
     * (保持不变)
     */
    private void closeQuietly() {
        if (zooKeeper != null) {
            try {
                zooKeeper.close();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 4. 公开的销毁方法。
     * 移除了 @PreDestroy 注解。必须由使用者在程序结束时手动调用以释放资源。
     */
    public void destroy() {
        log.info("【ZkUtil】服务销毁，正在关闭与 ZooKeeper 的连接...");
        closeQuietly();
    }
}