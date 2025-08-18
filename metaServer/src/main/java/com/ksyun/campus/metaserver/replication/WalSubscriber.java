package com.ksyun.campus.metaserver.replication; // 请确保包名正确

import lombok.extern.slf4j.Slf4j;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WAL 文件订阅者 (运行在 Slave 节点)。
 * 负责连接到 Publisher，接收 WAL 变更流，并将其应用到本地的只读 SQLite 数据库。
 * 这个版本不依赖外部的 Constants.java 文件。
 */
@Slf4j
public class WalSubscriber {

    // --- 协议和文件格式常量 (与 WalPublisher 保持同步) ---
    private static final byte MSG_TYPE_HEARTBEAT = 0;
    private static final byte MSG_TYPE_WAL_FRAME = 1;
    private static final byte MSG_TYPE_WAL_RESET = 2;
    // --- 常量定义结束 ---

    private final String masterHost;
    private final int masterPort;
    private final String localDbPath;
    private final String localWalPath;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Connection localDbConnection;
    private Thread checkpointThread;
    private Thread replicationThread;

    public WalSubscriber(String masterHost, int masterPort, String localDbPath) {
        this.masterHost = masterHost;
        this.masterPort = masterPort;
        this.localDbPath = localDbPath;
        this.localWalPath = localDbPath + "-wal";
    }

    public void start() {
        if (!running.compareAndSet(false, true)) {
            log.warn("[订阅者] Subscriber 已经在运行中。");
            return;
        }

        replicationThread = new Thread(this::runReplicationLoop);
        replicationThread.setName("wal-subscriber-replication-thread");
        replicationThread.start();
    }

    private void runReplicationLoop() {
        while (running.get()) {
            try (Socket socket = new Socket(masterHost, masterPort);
                 DataInputStream in = new DataInputStream(socket.getInputStream());
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {

                log.info("[订阅者] 已连接到发布者 {}:{}", masterHost, masterPort);
                prepareLocalDatabase();
                startCheckpointThread();

                long localWalSize = getLocalWalSize();
                out.writeLong(localWalSize);
                out.flush();
                log.info("[订阅者] 已发送本地 WAL 大小 {} 给发布者。", localWalSize);

                while (running.get() && !socket.isClosed()) {
                    byte messageType = in.readByte();
                    switch (messageType) {
                        case MSG_TYPE_HEARTBEAT:
                            break;
                        case MSG_TYPE_WAL_FRAME:
                            int frameSize = in.readInt();
                            byte[] frameData = new byte[frameSize];
                            in.readFully(frameData);
                            applyFrameToLocalWal(frameData);
                            log.trace("[订阅者] 接收并应用了一个大小为 {} 的 WAL 页帧", frameSize);
                            break;
                        case MSG_TYPE_WAL_RESET:
                            log.warn("[订阅者] 收到发布者的 WAL 重置信号，将清空本地状态并重新同步。");
                            resetLocalWal();
                            out.writeLong(0);
                            out.flush();
                            break;
                        default:
                            log.error("[订阅者] 收到未知的消息类型: {}", messageType);
                    }
                }
            } catch (IOException e) {
                if (running.get()) {
                    log.error("[订阅者] 与发布者的连接断开或出错: {}。将在5秒后重连...", e.getMessage());
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        log.info("[订阅者] 正在关闭...");
        if (replicationThread != null) replicationThread.interrupt();
        if (checkpointThread != null) checkpointThread.interrupt();
        try {
            if (localDbConnection != null && !localDbConnection.isClosed()) {
                localDbConnection.close();
            }
        } catch (SQLException e) {
            log.error("[订阅者] 关闭数据库连接时出错", e);
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    // --- 以下是私有辅助方法 ---

    private void prepareLocalDatabase() {
        try {
            if (localDbConnection == null || localDbConnection.isClosed()) {
                Class.forName("org.sqlite.JDBC");
                localDbConnection = DriverManager.getConnection("jdbc:sqlite:" + localDbPath);
                try (Statement stmt = localDbConnection.createStatement()) {
                    stmt.execute("PRAGMA journal_mode=WAL;");
                    stmt.execute("PRAGMA synchronous=NORMAL;");
                }
                log.info("[订阅者] 本地数据库已准备就绪: {}", localDbPath);
            }
        } catch (SQLException | ClassNotFoundException e) {
            log.error("[订阅者] 準備本地資料庫失敗", e);
            throw new RuntimeException(e);
        }
    }

    private long getLocalWalSize() {
        File walFile = new File(localWalPath);
        return walFile.exists() ? walFile.length() : 0;
    }

    private void applyFrameToLocalWal(byte[] frameData) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(localWalPath, "rw")) {
            raf.seek(raf.length());
            raf.write(frameData);
        }
    }

    private void resetLocalWal() {
        runCheckpoint();
        File walFile = new File(localWalPath);
        if (walFile.exists() && walFile.delete()) {
            log.info("[订阅者] 本地 WAL 文件已成功重置。");
        }
    }

    private void startCheckpointThread() {
        if (checkpointThread != null && checkpointThread.isAlive()) return;
        checkpointThread = new Thread(() -> {
            while (running.get()) {
                try {
                    Thread.sleep(10000);
                    runCheckpoint();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        });
        checkpointThread.setName("wal-subscriber-checkpoint-thread");
        checkpointThread.start();
    }

    private void runCheckpoint() {
        if (localDbConnection != null) {
            try (Statement stmt = localDbConnection.createStatement()) {
                stmt.execute("PRAGMA wal_checkpoint(TRUNCATE);");
                log.trace("[订阅者] 本地 WAL checkpoint 操作成功。");
            } catch (SQLException e) {
                log.warn("[订阅者] 本地 WAL checkpoint 操作失败: {}", e.getMessage());
            }
        }
    }
}