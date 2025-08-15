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
 */
@Slf4j
public class FSOutputStream extends OutputStream {

    // EFileSystem 传入的上下文信息
    /**
     * 当前正在写入的文件的完整路径。
     */
    private final String filePath;
    /**
     * 当前 Master MetaServer 的地址，用于所有元数据相关的请求。
     */
    private final String metaServerUrl;

    /**
     * 用于将 MetaServer 返回的 JSON 字符串反序列化为 Java 对象。
     */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 数据块的默认大小。当写入的数据达到这个大小时，会自动触发一次网络上传。
     * 这是一个关键的性能参数，决定了文件被切分的粒度。
     */
    private static final int BLOCK_SIZE = 8 * 1024 * 1024; // 8 MB

    /**
     * 内存中的字节缓冲区。所有用户通过 write() 方法写入的数据都先暂存在这里。
     */
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(BLOCK_SIZE);

    /**
     * 标记流是否已被用户关闭，用于防止在关闭后继续写入数据。
     */
    private boolean closed = false;
    /**
     * 记录已成功写入（并刷写到 DataServer）的总字节数。
     */
    private long totalBytesWritten = 0;
    private final String fileSystemName;
    private int flushCounter = 0;

    /**
     * 构造函数，由 EFileSystem.create() 方法调用。
     * 它接收所有必要的信息来与后端服务进行交互。
     *
     * @param path          文件的完整路径
     * @param metaServerUrl 主 MetaServer 的地址
     */
    public FSOutputStream(String path, String metaServerUrl,String fileSystemName) {
        if (path == null || metaServerUrl == null) {
            throw new IllegalArgumentException("文件路径和MetaServer地址不能为空。");
        }
        this.filePath = path;
        this.metaServerUrl = metaServerUrl;
        this.fileSystemName = fileSystemName;
        log.info("【FSOutputStream】已为文件 '{}' 创建输出流。", path);
    }
    private Map<String, String> createApiHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("fileSystemName", this.fileSystemName);
        return headers;
    }


    /**
     * 写入单个字节到内部缓冲区。
     */
    @Override
    public synchronized void write(int b) throws IOException {
        ensureOpen();
        buffer.write(b);
        // 当缓冲区大小达到或超过块大小时，自动触发刷写（上传）操作
        if (buffer.size() >= BLOCK_SIZE) {
            flushBlock();
        }
    }

    /**
     * 写入一个完整的字节数组。
     */
    @Override
    public void write(byte[] b) throws IOException {
        write(b, 0, b.length);
    }

    /**
     * 写入一个字节数组的一部分。这是最核心的 write 方法。
     */
    @Override
    public synchronized void write(byte[] b, int off, int len) throws IOException {
        ensureOpen();
        // 参数校验
        if (b == null) {
            throw new NullPointerException();
        } else if ((off < 0) || (off > b.length) || (len < 0) || ((off + len) > b.length) || ((off + len) < 0)) {
            throw new IndexOutOfBoundsException();
        } else if (len == 0) {
            return;
        }

        // 这个循环是为了处理一次写入的数据量大于缓冲区剩余空间的情况。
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

    /**
     * 关闭输出流。这是一个必须被调用的关键方法，以确保所有数据都被写入。
     */
    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return; // 防止重复关闭
        }
        try {
            // 1. 刷写最后一个数据块
            //    当文件写完后，缓冲区里通常还会有一些剩余的数据（不满一个BLOCK_SIZE），
            //    必须在 close() 时将它们作为最后一个块上传。
            log.info("【FSOutputStream】正在关闭流，准备刷写最后一个数据块...");
            flushBlock();
            // 2. 计算文件的最终总大小
            long finalSize = this.totalBytesWritten; // totalBytesWritten 记录了所有已刷写块的总大小

            // 2. 通知 MetaServer 文件写入已完成。
            //    这个请求可以让 MetaServer 精确地更新文件的最终大小、修改时间等元数据。
            String closeFileUrl = metaServerUrl + "/write?path=" + filePath+ "&size=" + finalSize;;
            HttpClientUtil.doPostAndGetResponse(closeFileUrl, createApiHeaders(), null, -1);

            log.info("【FSOutputStream】文件 '{}' 的输出流已成功关闭。", filePath);
        } finally {
            // 3. 标记为已关闭并释放所有本地资源
            closed = true;
            buffer.close();
            super.close();
        }
    }

    /**
     * 内部辅助方法，确保在每次 write 操作前，流都是打开状态。
     */
    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("输出流已被关闭 (Stream closed)");
        }
    }

    /**
     * 将缓冲区中的数据作为一个数据块，通过“复制管道”模型上传。
     * 这是整个类的核心和最复杂的逻辑。
     */
    private void flushBlock() throws IOException {
        int currentBlockSize = buffer.size(); // 记录下当前块的实际大小
        flushCounter++; // 每次调用都增加计数
        log.info("【FSOutputStream】第 {} 次调用 flushBlock() 开始...", flushCounter);
        // 如果缓冲区是空的（比如连续调用两次flush），则无需任何操作
        if (buffer.size() == 0) {
            return;
        }

        // --- 步骤 1: 联系 MetaServer (总调度)，获取新块的存储指令 ---
        String addBlockUrl = metaServerUrl + "/addblock?path=" + filePath;
        HttpClientUtil.HttpResponseWrapper addBlockResponse = HttpClientUtil.doPostAndGetResponse(addBlockUrl, createApiHeaders(), null, -1);
        if (!addBlockResponse.isSuccess()) {
            throw new IOException("无法从 MetaServer 获取新数据块的存储位置。状态码: " + addBlockResponse.getStatusCode());
        }
        String replicaListJson = addBlockResponse.getBody();
        if (replicaListJson == null || replicaListJson.isEmpty()) {
            throw new IOException("MetaServer 返回了空的副本位置列表。");
        }

        List<ReplicaData> replicas;
        try {
            // 将 MetaServer 返回的 JSON 数组反序列化为一个 ReplicaData 对象列表
            replicas = objectMapper.readValue(replicaListJson, new TypeReference<List<ReplicaData>>() {});
        } catch (Exception e) {
            throw new IOException("解析来自 MetaServer 的副本列表失败: " + replicaListJson, e);
        }

        // 健壮性检查
        if (replicas.isEmpty()) {
            throw new IOException("MetaServer 未返回任何副本位置。");
        }

        // 从返回的列表中获取块ID（假设同一个块的所有副本ID都相同）
        String blockId = replicas.get(0).getId();
        byte[] dataToWrite = buffer.toByteArray();
        log.info("【管道写入】启动，路径: {}, 块ID: {}, 大小: {} bytes", filePath, blockId, dataToWrite.length);

        // --- 步骤 2: 准备复制管道信息 ---
        // 按照约定，列表中的第一个 DataServer 是主副本
        ReplicaData primaryReplica = replicas.get(0);
        // 列表中其余的都是次要副本
        List<ReplicaData> secondaryReplicas = replicas.subList(1, replicas.size());

        // 将次要副本的地址拼接成逗号分隔的字符串，例如 "ip2:port2,ip3:port3"
        // 这个字符串将作为参数，指令主副本将数据转发给谁
        String replicaForwardTo = secondaryReplicas.stream()
                .map(ReplicaData::getDsNode)
                .collect(Collectors.joining(","));

        // --- 步骤 3: 客户端只向主副本发起写入请求 ---
        String writeUrl = String.format("http://%s/write?blockId=%s&replicaForwardTo=%s",
                primaryReplica.getDsNode(), blockId, replicaForwardTo);

        log.info("【管道写入】向主副本 {} 发送数据，并指令其转发至: [{}]", primaryReplica.getDsNode(), replicaForwardTo);
        HttpClientUtil.HttpResponseWrapper writeResponse;
        try (ByteArrayInputStream inputStream = new ByteArrayInputStream(dataToWrite)) {
            // 使用 HttpClientUtil 将数据块内容作为请求体发送出去
            log.info("开始发送请求");
            writeResponse = HttpClientUtil.doPostAndGetResponse(writeUrl, createApiHeaders(), inputStream, dataToWrite.length);
        }
        log.info("有东西吗"+ writeResponse);
        if (writeResponse.isSuccess()) {
            log.info("【管道写入】成功收到最终确认！块ID: {}, 主副本: {}", blockId, primaryReplica.getDsNode());
        } else {
            throw new IOException("向主副本 " + primaryReplica.getDsNode() + " 写入数据块 " + blockId + " 失败。"
                    + "状态码: " + writeResponse.getStatusCode() + ", 响应: " + writeResponse.getBody());
        }

        log.info("【管道写入】块 {} 写入流程已成功启动并收到最终确认。", blockId);
        this.totalBytesWritten += currentBlockSize;
        // --- 步骤 4: 清空内存缓冲区，为接收下一个数据块做准备 ---
        buffer.reset();
    }
}