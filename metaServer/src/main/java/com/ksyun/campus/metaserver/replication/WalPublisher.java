package com.ksyun.campus.metaserver.replication; // 请确保包名正确

import lombok.extern.slf4j.Slf4j;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WAL 文件发布者 (运行在 Master 节点)。
 * 负责监听一个TCP端口，并将本地数据库的WAL文件变更流式传输给所有连接的Subscriber。
 * 这个版本不依赖外部的 Constants.java 文件。
 */
@Slf4j
public class WalPublisher {

    // --- 协议和文件格式常量 (与 WalSubscriber 保持同步) ---
    private static final int WAL_HEADER_SIZE = 32;
    private static final int WAL_FRAME_HEADER_SIZE = 24;
    private static final int PAGE_SIZE = 4096;
    private static final int FRAME_SIZE = WAL_FRAME_HEADER_SIZE + PAGE_SIZE;
    private static final byte MSG_TYPE_HEARTBEAT = 0;
    private static final byte MSG_TYPE_WAL_FRAME = 1;
    private static final byte MSG_TYPE_WAL_RESET = 2;
    private static final int HEARTBEAT_INTERVAL_MS = 5000;
    // --- 常量定义结束 ---

    private final String walPath;
    private final int port;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private final ConcurrentHashMap<Socket, ClientHandler> clients = new ConcurrentHashMap<>();
    private Thread acceptThread;

    public WalPublisher(String dbPath, int port) {
        this.walPath = dbPath + "-wal";
        this.port = port;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            log.warn("[发布者] Publisher 已经在运行中。");
            return;
        }
        serverSocket = new ServerSocket(port);
        log.info("[发布者] 服务已启动，监听端口 {}", port);
        log.info("[发布者] 正在监控 WAL 文件: {}", walPath);

        acceptThread = new Thread(() -> {
            while (running.get()) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    log.info("[发布者] 新的订阅者已连接: {}", clientSocket.getRemoteSocketAddress());
                    ClientHandler handler = new ClientHandler(clientSocket);
                    clients.put(clientSocket, handler);
                    new Thread(handler).start();
                } catch (SocketException e) {
                    if (running.get()) log.error("[发布者] Server socket 异常，可能正在关闭", e);
                } catch (IOException e) {
                    if (running.get()) log.error("[发布者] 接收客户端连接时出错", e);
                }
            }
        });
        acceptThread.setName("wal-publisher-accept-thread");
        acceptThread.start();
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        log.info("[发布者] 正在关闭...");
        clients.values().forEach(ClientHandler::shutdown);
        clients.clear();
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            log.error("[发布者] 关闭 server socket 时出错", e);
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    private class ClientHandler implements Runnable {
        private final Socket socket;
        private final AtomicBoolean clientRunning = new AtomicBoolean(true);

        ClientHandler(Socket socket) {
            this.socket = socket;
        }

        public void shutdown() {
            clientRunning.set(false);
            try {
                if (socket != null && !socket.isClosed()) {
                    socket.close();
                }
            } catch (IOException e) { /* 忽略关闭异常 */ }
        }

        @Override
        public void run() {
            try (DataInputStream in = new DataInputStream(socket.getInputStream());
                 DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {

                long currentPosition = in.readLong();
                log.info("[发布者] 客户端 {} 从位置 {} 开始同步。", socket.getRemoteSocketAddress(), currentPosition);

                long lastHeartbeatTime = System.currentTimeMillis();

                while (clientRunning.get() && !socket.isClosed()) {
                    File walFile = new File(walPath);

                    if (!walFile.exists() || walFile.length() < WAL_HEADER_SIZE) {
                        if (currentPosition > 0) {
                            log.info("[发布者] 检测到 WAL 文件被重置，通知客户端 {}", socket.getRemoteSocketAddress());
                            out.writeByte(MSG_TYPE_WAL_RESET);
                            out.flush();
                            currentPosition = 0;
                        }
                        Thread.sleep(100);
                        continue;
                    }

                    long walFileSize = walFile.length();
                    if (currentPosition > walFileSize) {
                        log.warn("[发布者] 客户端位置 {} 超前于 WAL 文件大小 {}，通知其重置。", currentPosition, walFileSize);
                        out.writeByte(MSG_TYPE_WAL_RESET);
                        out.flush();
                        currentPosition = 0;
                    }

                    if (currentPosition < walFileSize) {
                        try (RandomAccessFile raf = new RandomAccessFile(walFile, "r")) {
                            raf.seek(currentPosition);
                            while (currentPosition + FRAME_SIZE <= walFileSize) {
                                byte[] frameData = new byte[FRAME_SIZE];
                                raf.readFully(frameData);

                                out.writeByte(MSG_TYPE_WAL_FRAME);
                                out.writeInt(FRAME_SIZE);
                                out.write(frameData);
                                out.flush();

                                currentPosition += FRAME_SIZE;
                            }
                        }
                    }

                    if (System.currentTimeMillis() - lastHeartbeatTime > HEARTBEAT_INTERVAL_MS) {
                        out.writeByte(MSG_TYPE_HEARTBEAT);
                        out.flush();
                        lastHeartbeatTime = System.currentTimeMillis();
                    }

                    Thread.sleep(200);
                }
            } catch (IOException e) {
                log.debug("[发布者] 与订阅者 {} 的连接断开或发生IO错误: {}", socket.getRemoteSocketAddress(), e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.info("[发布者] 客户端处理器 {} 被中断。", socket.getRemoteSocketAddress());
            } finally {
                clients.remove(socket);
                shutdown();
                log.info("[发布者] 已关闭与 {} 的连接。", socket.getRemoteSocketAddress());
            }
        }
    }
}