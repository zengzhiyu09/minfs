package com.ksyun.campus.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.client.domain.ReplicaData;
import com.ksyun.campus.client.util.HttpClientUtil;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 分布式文件系统的输出流实现。
 * 它的核心作用是将用户写入的连续字节流，在内部进行缓冲和分块，
 * 然后通过与 MetaServer 和 DataServer 的复杂交互，将这些数据块以多副本的形式
 * 可靠地写入到分布式文件系统中。
 * 它对用户隐藏了所有分布式存储的复杂性。
 * 数据的源头: 你的应用程序（用户代码）。
 * 你的操作: 你的程序调用 fsOutputStream.write(myData)，将你程序内存中的数据写入（Write Out）到 FSOutputStream 对象里。这个过程对于你的程序来说，就是输出。
 * 数据的流动: 数据从你的应用程序，流出到 FSOutputStream 对象的内部缓冲区。
 * 数据的目的地: 远程的分布式文件系统（具体来说是 dataServer 的磁盘）。
 * FSOutputStream 的工作: 当缓冲区满或者你调用 close() 时，FSOutputStream 会负责将这些数据通过网络发送，最终写入到远程的dataServer上。
 */
@Slf4j
public class FSOutputStream extends OutputStream {

    private final String filePath;
    private final String metaServerUrl;
    private final String fileSystemName; // 保存文件系统名称（命名空间）
    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final int BLOCK_SIZE = 8 * 1024 * 1024; // 8 MB
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(BLOCK_SIZE);
    private boolean closed = false;

    /**
     * 构造函数，由 EFileSystem.create() 方法调用。
     * @param path           文件的完整路径
     * @param metaServerUrl  主 MetaServer 的地址
     * @param fileSystemName 文件系统名称（命名空间）
     */
    public FSOutputStream(String path, String metaServerUrl, String fileSystemName) {
        if (path == null || metaServerUrl == null || fileSystemName == null || fileSystemName.isEmpty()) {
            throw new IllegalArgumentException("文件路径、MetaServer地址和文件系统名称不能为空。");
        }
        this.filePath = path;
        this.metaServerUrl = metaServerUrl;
        this.fileSystemName = fileSystemName;
        log.info("【FSOutputStream】已为文件 '{}' (命名空间: {}) 创建输出流。", path, this.fileSystemName);
    }

    @Override
    public synchronized void write(int b) throws IOException {
        ensureOpen();
        buffer.write(b);
        if (buffer.size() >= BLOCK_SIZE) {
            flushBlock();
        }
    }

    @Override
    public void write(byte[] b) throws IOException {
        write(b, 0, b.length);
    }

    @Override
    public synchronized void write(byte[] b, int off, int len) throws IOException {
        ensureOpen();
        if ((off < 0) || (off > b.length) || (len < 0) || ((off + len) > b.length) || ((off + len) < 0)) {
            throw new IndexOutOfBoundsException();
        } else if (len == 0) {
            return;
        }
        int remaining = len;
        int currentOffset = off;
        while (remaining > 0) {
            int spaceLeft = BLOCK_SIZE - buffer.size();
            int amountToWrite = Math.min(remaining, spaceLeft);
            buffer.write(b, currentOffset, amountToWrite);
            if (buffer.size() >= BLOCK_SIZE) {
                flushBlock();
            }
            remaining -= amountToWrite;
            currentOffset += amountToWrite;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        try {
            log.info("【FSOutputStream】正在关闭流，准备刷写最后一个数据块...");
            flushBlock();

            String closeFileUrl = metaServerUrl + "/close?path=" + filePath;
            HttpClientUtil.doPost(closeFileUrl, createApiHeaders(), null, -1);

            log.info("【FSOutputStream】文件 '{}' (命名空间: {}) 的输出流已成功关闭。", filePath, fileSystemName);
        } finally {
            closed = true;
            buffer.close();
            super.close();
        }
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("输出流已被关闭 (Stream closed)");
        }
    }

    private void flushBlock() throws IOException {
        if (buffer.size() == 0) {
            return;
        }

        String addBlockUrl = metaServerUrl + "/addblock?path=" + filePath;
        String replicaListJson = HttpClientUtil.doPost(addBlockUrl, createApiHeaders(), null, -1);
        if (replicaListJson == null) {
            throw new IOException("无法从 MetaServer 获取新数据块的存储位置。");
        }

        List<ReplicaData> replicas;
        try {
            replicas = objectMapper.readValue(replicaListJson, new TypeReference<List<ReplicaData>>() {});
        } catch (Exception e) {
            throw new IOException("解析来自 MetaServer 的副本列表失败: " + replicaListJson, e);
        }

        if (replicas == null || replicas.size() < 3) {
            throw new IOException("MetaServer 未返回足够的副本位置（需要至少3个）。");
        }

        String blockId = replicas.get(0).id;
        byte[] dataToWrite = buffer.toByteArray();
        log.info("【管道写入】启动，路径: {}, 块ID: {}, 大小: {} bytes, 命名空间: {}",
                filePath, blockId, dataToWrite.length, this.fileSystemName);

        ReplicaData primaryReplica = replicas.get(0);
        List<ReplicaData> secondaryReplicas = replicas.subList(1, replicas.size());
        String replicaForwardTo = secondaryReplicas.stream()
                .map(replica -> replica.dsNode)
                .collect(Collectors.joining(","));

        String writeUrl = String.format("http://%s/write?blockId=%s&replicaForwardTo=%s",
                primaryReplica.dsNode, blockId, replicaForwardTo);

        log.info("【管道写入】向主副本 {} 发送数据，并指令其转发至: [{}]",
                primaryReplica.dsNode, replicaForwardTo);

        // --- 关键修改：准备并传递 Header ---
        Map<String, String> dataHeaders = createApiHeaders();

        boolean success;
        try (ByteArrayInputStream inputStream = new ByteArrayInputStream(dataToWrite)) {
            String response = HttpClientUtil.doPost(writeUrl, dataHeaders, inputStream, dataToWrite.length);
            success = response != null && (response.equalsIgnoreCase("true") || response.equalsIgnoreCase("\"OK\""));
        }

        if (!success) {
            throw new IOException("向主副本 " + primaryReplica.dsNode + " 写入数据块 " + blockId + " 失败。");
        }

        log.info("【管道写入】块 {} 写入流程已成功启动并收到最终确认。", blockId);
        buffer.reset();
    }

    private Map<String, String> createApiHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("X-FileSystem-Name", this.fileSystemName);
        return headers;
    }
}

