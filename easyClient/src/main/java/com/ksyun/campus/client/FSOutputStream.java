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
import java.util.List;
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
     * 构造函数，由 EFileSystem.create() 方法调用。
     * 它接收所有必要的信息来与后端服务进行交互。
     *
     * @param path          文件的完整路径
     * @param metaServerUrl 主 MetaServer 的地址
     */
    public FSOutputStream(String path, String metaServerUrl) {
        if (path == null || metaServerUrl == null) {
            throw new IllegalArgumentException("文件路径和MetaServer地址不能为空。");
        }
        this.filePath = path;
        this.metaServerUrl = metaServerUrl;
        log.info("【FSOutputStream】已为文件 '{}' 创建输出流。", path);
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
        if ((off < 0) || (off > b.length) || (len < 0) || ((off + len) > b.length) || ((off + len) < 0)) {
            throw new IndexOutOfBoundsException();
        } else if (len == 0) {
            return;
        }

        // 这个循环是为了处理一次写入的数据量大于缓冲区剩余空间的情况。
        // 例如，缓冲区还剩1MB空间，但用户要写入3MB数据，这个循环会执行多次，
        // 第一次写1MB并刷写，第二次写1MB并刷写，第三次写1MB并等待下一次写入。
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

            // 2. （可选但推荐）通知 MetaServer 文件写入已完成。
            //    这个请求可以让 MetaServer 精确地更新文件的最终大小、修改时间等元数据。
            String closeFileUrl = metaServerUrl + "/close?path=" + filePath;
            HttpClientUtil.doPost(closeFileUrl, null, -1);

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
        // 如果缓冲区是空的（比如连续调用两次flush），则无需任何操作
        if (buffer.size() == 0) {
            return;
        }

        // --- 步骤 1: 联系 MetaServer (总调度)，获取新块的存储指令 ---
        String addBlockUrl = metaServerUrl + "/addblock?path=" + filePath;
        // 发起 POST 请求，MetaServer 会为我们分配一个新的块ID和3个副本的存储位置
        String replicaListJson = HttpClientUtil.doPost(addBlockUrl, null, -1);
        if (replicaListJson == null) {
            throw new IOException("无法从 MetaServer 获取新数据块的存储位置。");
        }

        List<ReplicaData> replicas;
        try {
            // 将 MetaServer 返回的 JSON 数组反序列化为一个 ReplicaData 对象列表
            replicas = objectMapper.readValue(replicaListJson, new TypeReference<List<ReplicaData>>() {});
        } catch (Exception e) {
            throw new IOException("解析来自 MetaServer 的副本列表失败: " + replicaListJson, e);
        }

        // 健壮性检查
        if (replicas == null || replicas.size() < 3) {
            throw new IOException("MetaServer 未返回足够的副本位置（需要至少3个）。");
        }

        // 从返回的列表中获取块ID（假设同一个块的所有副本ID都相同）
        String blockId = replicas.get(0).id;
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
                .map(replica -> replica.dsNode)
                .collect(Collectors.joining(","));

        // --- 步骤 3: 客户端只向主副本发起写入请求 ---
        /*
                    * 主副本 DS1 (收到客户端请求):
            接收数据和 replicaForwardTo="ds2:port,ds3:port" 指令。
            并行操作:
            本地写入: 将数据写入自己的磁盘。
            远程转发: 向 DS2 发起一个 /write 请求，请求中附带数据和新的 replicaForwardTo="ds3:port" 指令。
            等待确认: 等待 DS2 返回的ACK。
            最终确认: 当自己写入成功并且收到了 DS2 的ACK后，才向客户端返回最终的成功ACK。
            次要副本 DS2 (收到 DS1 的请求):
            它的行为和 DS1 几乎一样，只是它的上游是 DS1，下游是 DS3。
            它会把数据写入本地，并转发给 DS3（此时 replicaForwardTo 为空）。
            它会等待 DS3 的ACK，然后在自己也写入成功后，向 DS1 返回ACK。
            最后一个副本 DS3 (收到 DS2 的请求):
            它收到请求时，发现 replicaForwardTo 为空，知道自己是管道的末端。
            它的职责最简单: 只需将数据写入本地磁盘。
            写入成功后，立即向上游 DS2 返回ACK。
            * */
        String writeUrl = String.format("http://%s/write?blockId=%s&replicaForwardTo=%s",
                primaryReplica.dsNode, blockId, replicaForwardTo);

        log.info("【管道写入】向主副本 {} 发送数据，并指令其转发至: [{}]", primaryReplica.dsNode, replicaForwardTo);
        boolean success;
        try (ByteArrayInputStream inputStream = new ByteArrayInputStream(dataToWrite)) {
            // 使用 HttpClientUtil 将数据块内容作为请求体发送出去
            String response = HttpClientUtil.doPost(writeUrl, inputStream, dataToWrite.length);
            // 检查响应，确认整个管道写入是否成功
            success = response != null && (response.equalsIgnoreCase("true") || response.equalsIgnoreCase("\"OK\""));
        }

        if (!success) {
            // 如果最终的确认失败，抛出异常，让上层用户知道写入失败
            throw new IOException("向主副本 " + primaryReplica.dsNode + " 写入数据块 " + blockId + " 失败。");
        }

        log.info("【管道写入】块 {} 写入流程已成功启动并收到最终确认。", blockId);

        // --- 步骤 4: 清空内存缓冲区，为接收下一个数据块做准备 ---
        buffer.reset();
    }
}