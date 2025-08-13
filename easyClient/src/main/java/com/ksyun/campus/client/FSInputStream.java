package com.ksyun.campus.client;

import com.ksyun.campus.client.domain.ReplicaData;
import com.ksyun.campus.client.domain.StatInfo;
import com.ksyun.campus.client.util.HttpClientUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 分布式文件系统的输入流实现。
 * 这个类的核心作用是将底层分散在多个DataServer上的、带有多副本的数据块，
 * 对上层用户抽象成一个单一的、连续的、可靠的字节输入流。
 * 用户可以像读取本地文件一样，从这个流中顺序读取整个文件的内容。
 */
@Slf4j
public class FSInputStream extends InputStream {


    /**
     * 文件的元数据，在构造时由 EFileSystem 传入。
     * 它包含了文件的路径、大小以及最重要的——所有数据块副本的扁平化列表。
     */
    private final StatInfo fileStat;

    /**
     * 核心数据结构1：将扁平化的副本列表按 blockId 进行分组后存储。
     * Key: 数据块的ID (String)
     * Value: 属于该数据块的所有副本信息 (List<ReplicaData>)
     * 这个Map是在构造函数中一次性构建的，用于快速查找一个块的所有副本位置。
     */
    private final Map<String, List<ReplicaData>> blockToReplicasMap;

    /**
     * 核心数据结构2：维护一个有序的块ID列表。
     * 它的顺序决定了文件内容的读取顺序。
     * 读取时，我们会按此列表的顺序逐一处理数据块。
     */
    private final List<String> orderedBlockIds;

    // --- 流的内部状态变量 ---

    /**
     * 指向 orderedBlockIds 列表的指针，表示当前正在读取或将要读取的数据块的索引。
     */
    private int currentBlockIdIndex = 0;

    /**
     * 当前正在读取的数据块的底层输入流。
     * 这实际上是一个来自 HttpClient 的网络输入流，直接连接到某个DataServer。
     * 当一个块被读完或需要切换到下一个块时，它会被关闭并置为null。
     */
    private InputStream currentBlockStream = null;

    /**
     * 持有当前网络连接的底层HTTP响应对象。
     * 我们必须持有它，因为关闭这个响应对象是释放HTTP连接回连接池的正确方式。
     */
    private CloseableHttpResponse currentResponse = null;
    private final String fileSystemName;
    /**
     * 标记整个FSInputStream是否已被用户关闭。
     */
    private boolean closed = false;
    private Map<String, String> createApiHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("fileSystemName", this.fileSystemName);
        return headers;
    }
    /**
     * 构造函数，由 EFileSystem.open() 方法调用。
     * @param statInfo 包含文件所有元数据（特别是扁平化的副本列表）的对象
     */
    public FSInputStream(StatInfo statInfo,String fileSystemName) {
        if (statInfo == null) {
            throw new IllegalArgumentException("文件元数据 StatInfo 不能为空。");
        }
        this.fileStat = statInfo;
        this.fileSystemName = fileSystemName;
        List<ReplicaData> flatReplicaList = statInfo.getReplicaData();
        if (flatReplicaList == null || flatReplicaList.isEmpty()) {
            // 如果文件是空的或没有数据块，初始化为空集合
            this.blockToReplicasMap = Collections.emptyMap();
            this.orderedBlockIds = Collections.emptyList();
        } else {
            // 核心预处理逻辑：
            // 1. 使用 Java Stream API 的 groupingBy 对扁平列表进行分组
            this.blockToReplicasMap = flatReplicaList.stream()
                    .collect(Collectors.groupingBy(ReplicaData::getId));

            // 2. 提取所有唯一的块ID
            this.orderedBlockIds = new ArrayList<>(this.blockToReplicasMap.keySet());
            // 3. 对块ID进行排序，以保证文件内容按正确的顺序被读取。
            //    这要求MetaServer生成的块ID是可按字典序排序的（例如 "file-part-000", "file-part-001"）。
            Collections.sort(this.orderedBlockIds);
        }
        log.info("【FSInputStream】已为文件 '{}' 创建输入流，共 {} 个唯一数据块。", statInfo.getPath(), this.orderedBlockIds.size());
    }

    /**
     * 读取单个字节。这是 InputStream 的基本方法。
     */
    @Override
    public int read() throws IOException {
        ensureOpen(); // 检查流是否已关闭
        // 确保我们有一个可用的数据块流。如果当前块读完，此方法会尝试打开下一个。
        if (!ensureBlockStreamIsOpen()) {
            return -1; // 如果所有块都读完了，返回-1表示文件结束 (EOF)
        }

        // 从当前的底层网络流中读取一个字节
        int data = currentBlockStream.read();

        if (data == -1) {
            // 如果底层流返回-1，说明当前这个数据块已经读完了
            closeCurrentBlock(); // 关闭当前块的资源
            return read();       // 递归调用read()，它会自动打开下一个块并读取第一个字节
        }
        return data;
    }

    /**
     * 读取一个字节数组。这是一个常用的重载，以提高效率。
     */
    @Override
    public int read(byte[] b) throws IOException {
        return read(b, 0, b.length);
    }

    /**
     * 读取一个字节数组的一部分。这是 InputStream 中最核心的读取方法。
     */
    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        ensureOpen();
        // 参数校验
        if (b == null) {
            throw new NullPointerException();
        } else if (off < 0 || len < 0 || len > b.length - off) {
            throw new IndexOutOfBoundsException();
        } else if (len == 0) {
            return 0;
        }

        if (!ensureBlockStreamIsOpen()) {
            return -1; // 文件结束
        }

        // 从底层流中读取数据到用户提供的缓冲区
        int bytesRead = currentBlockStream.read(b, off, len);

        if (bytesRead == -1) {
            // 当前块读完
            closeCurrentBlock();
            // 递归调用。这可以处理一个大的read请求跨越多个数据块的情况。
            // 例如，用户请求读1MB，但当前块只剩1KB，这里会先读完1KB，
            // 然后递归调用以从下一个块继续读取剩下的999KB。
            return read(b, off, len);
        }
        return bytesRead;
    }

    /**
     * 内部核心方法：确保当前有一个打开的数据块输入流。
     * 这是一个惰性加载的逻辑：只有在真正需要读取数据时，才会发起网络请求去下载数据块。
     */
    private boolean ensureBlockStreamIsOpen() throws IOException {
        // 如果当前流有效，说明我们正在读取一个块的中间部分，直接返回 true
        if (currentBlockStream != null) {
            return true;
        }

        // 如果所有块的索引都已处理过，说明文件已读完
        if (currentBlockIdIndex >= orderedBlockIds.size()) {
            return false;
        }

        // 准备读取下一个块
        String currentBlockId = orderedBlockIds.get(currentBlockIdIndex);
        List<ReplicaData> locations = blockToReplicasMap.get(currentBlockId);

        if (locations == null || locations.isEmpty()) {
            throw new IOException("数据损坏：块 " + currentBlockId + " 的位置信息丢失。");
        }

        // 【故障转移逻辑】
        // 遍历这个块的所有副本位置，尝试从其中一个下载数据。
        Collections.shuffle(locations); // (可选) 随机化副本顺序以实现读负载均衡
        for (ReplicaData replica : locations) {
            String readUrl = String.format("http://%s/read?blockId=%s", replica.getDsNode(), replica.getId());
            log.info("【FSInputStream】正在尝试打开新块的流 -> 块ID: {}, 从: {}", currentBlockId, replica.getDsNode());

            // 调用 HttpClientUtil 的流式GET方法，不传递任何额外的header
            CloseableHttpResponse response = HttpClientUtil.doGetForStream(readUrl,createApiHeaders());

            if (response != null) {
                // 成功获取到响应流
                this.currentResponse = response; // 保存Response对象，以便后续关闭
                this.currentBlockStream = response.getEntity().getContent(); // 从响应中获取输入流
                log.info("【FSInputStream】成功打开块 {} 的输入流。", currentBlockId);
                return true; // 成功，退出循环并返回
            } else {
                // 如果 response 为 null，说明 HttpClientUtil 请求失败
                log.warn("【FSInputStream】从副本 {} 读取块 {} 失败，正在尝试下一个副本...", replica.getDsNode(), currentBlockId);
            }
        }

        // 如果循环结束都没能成功打开流，说明所有副本都不可达
        throw new IOException("读取失败：无法从任何副本位置读取数据块 " + currentBlockId + "。");
    }

    /**
     * 关闭当前数据块的输入流和底层的HTTP响应，并将索引指向下一个块。
     * 这是一个资源清理的关键步骤。
     */
    private void closeCurrentBlock() throws IOException {
        if (currentResponse != null) {
            try {
                // 关闭 CloseableHttpResponse 会自动关闭其关联的 InputStream，并优雅地将HTTP连接释放回连接池。
                currentResponse.close();
            } finally {
                // 重置状态变量，为读取下一个块做准备
                currentResponse = null;
                currentBlockStream = null;
                log.debug("【FSInputStream】块 {} 读取完毕，关闭其流。", orderedBlockIds.get(currentBlockIdIndex));
                currentBlockIdIndex++; // 将指针移到下一个块ID
            }
        }
    }

    /**
     * 关闭整个文件输入流。由用户调用（或通过 try-with-resources 自动调用）。
     */
    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        try {
            // 确保当前可能还打开的块流被彻底关闭
            closeCurrentBlock();
        } finally {
            closed = true;
            super.close();
            log.info("【FSInputStream】文件 '{}' 的输入流已关闭。", fileStat.getPath());
        }
    }

    /**
     * 内部辅助方法，确保在每次 read 操作前，流都是打开状态。
     */
    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("输入流已被关闭 (Stream closed)");
        }
    }

    /**
     * 返回文件的元数据信息。
     * @return StatInfo 对象
     */
    public StatInfo getStatInfo() {
        return this.fileStat;
    }
}