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
 * 数据的源头: 远程的分布式文件系统（具体来说是 dataServer 上的数据块）。
 * 数据的流动: 数据从远程的 dataServer，通过网络，流入到 FSInputStream 对象中。
 * 数据的目的地: 你的应用程序（用户代码）。
 */
@Slf4j
public class FSInputStream extends InputStream {

    private final StatInfo fileStat;
    private final String fileSystemName; // 保存文件系统名称（命名空间）
    private final Map<String, List<ReplicaData>> blockToReplicasMap;
    private final List<String> orderedBlockIds;

    private int currentBlockIdIndex = 0;
    private InputStream currentBlockStream = null;
    private CloseableHttpResponse currentResponse = null;
    private boolean closed = false;

    /**
     * 构造函数，由 EFileSystem.open() 方法调用。
     * @param statInfo 包含文件所有元数据（特别是扁平化的副本列表）的对象
     * @param fileSystemName 文件系统名称（命名空间），用于和 DataServer 通信
     */
    public FSInputStream(StatInfo statInfo, String fileSystemName) {
        if (statInfo == null || fileSystemName == null || fileSystemName.isEmpty()) {
            throw new IllegalArgumentException("文件元数据和文件系统名称不能为空。");
        }
        this.fileStat = statInfo;
        this.fileSystemName = fileSystemName; // 保存 fileSystemName

        List<ReplicaData> flatReplicaList = statInfo.replicaData;
        if (flatReplicaList == null || flatReplicaList.isEmpty()) {
            // 如果文件是空的或没有数据块，初始化为空集合
            this.blockToReplicasMap = Collections.emptyMap();
            this.orderedBlockIds = Collections.emptyList();
        } else {
            // 核心预处理逻辑：
            // 1. 使用 Java Stream API 的 groupingBy 对扁平列表进行分组
            this.blockToReplicasMap = flatReplicaList.stream()
                    .collect(Collectors.groupingBy(replica -> replica.id));

            // 2. 提取所有唯一的块ID
            this.orderedBlockIds = new ArrayList<>(this.blockToReplicasMap.keySet());
            // 3. 对块ID进行排序，以保证文件内容按正确的顺序被读取。
            Collections.sort(this.orderedBlockIds);
        }
        log.info("【FSInputStream】已为文件 '{}' (命名空间: {}) 创建输入流，共 {} 个唯一数据块。",
                statInfo.path, this.fileSystemName, this.orderedBlockIds.size());
    }

    @Override
    public int read() throws IOException {
        ensureOpen();
        if (!ensureBlockStreamIsOpen()) {
            return -1;
        }
        int data = currentBlockStream.read();
        if (data == -1) {
            closeCurrentBlock();
            return read();
        }
        return data;
    }

    @Override
    public int read(byte[] b) throws IOException {
        return read(b, 0, b.length);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        ensureOpen();
        if ((off < 0) || (off > b.length) || (len < 0) || ((off + len) > b.length) || ((off + len) < 0)) {
            throw new IndexOutOfBoundsException();
        } else if (len == 0) {
            return 0;
        }
        if (!ensureBlockStreamIsOpen()) {
            return -1;
        }
        int bytesRead = currentBlockStream.read(b, off, len);
        if (bytesRead == -1) {
            closeCurrentBlock();
            return read(b, off, len);
        }
        return bytesRead;
    }

    private boolean ensureBlockStreamIsOpen() throws IOException {
        if (currentBlockStream != null) {
            return true;
        }
        if (currentBlockIdIndex >= orderedBlockIds.size()) {
            return false;
        }

        String currentBlockId = orderedBlockIds.get(currentBlockIdIndex);//从文件所有blockId获取当前blockId
        List<ReplicaData> locations = blockToReplicasMap.get(currentBlockId); //当前blockId的所有副本

        if (locations == null || locations.isEmpty()) {
            throw new IOException("数据损坏：块 " + currentBlockId + " 的位置信息丢失。");
        }
        for (ReplicaData replica : locations) {
            String readUrl = String.format("http://%s/read?blockId=%s", replica.dsNode, replica.id);
            log.info("【FSInputStream】正在尝试打开新块的流 -> 块ID: {}, 从: {}, 命名空间: {}",
                    currentBlockId, replica.dsNode, this.fileSystemName);

            // --- 关键修改：准备并传递 Header ---
            Map<String, String> headers = new HashMap<>();
            headers.put("X-FileSystem-Name", this.fileSystemName);

            // HttpClientUtil 已有支持 Header 的 doGetForStream 方法
            CloseableHttpResponse response = HttpClientUtil.doGetForStream(readUrl, headers);

            if (response != null) {
                this.currentResponse = response;
                this.currentBlockStream = response.getEntity().getContent();
                log.info("【FSInputStream】成功打开块 {} 的输入流。", currentBlockId);
                return true;
            } else {
                log.warn("【FSInputStream】从副本 {} 读取块 {} 失败，正在尝试下一个副本...", replica.dsNode, currentBlockId);
            }
        }
        throw new IOException("读取失败：无法从任何副本位置读取数据块 " + currentBlockId + "。");
    }

    private void closeCurrentBlock() throws IOException {
        if (currentResponse != null) {
            try {
                currentResponse.close();
            } finally {
                currentResponse = null;
                currentBlockStream = null;
                log.debug("【FSInputStream】块 {} 读取完毕，关闭其流。", orderedBlockIds.get(currentBlockIdIndex));
                currentBlockIdIndex++;
            }
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        try {
            closeCurrentBlock();
        } finally {
            closed = true;
            super.close();
            log.info("【FSInputStream】文件 '{}' 的输入流已关闭。", fileStat.path);
        }
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("输入流已被关闭 (Stream closed)");
        }
    }
}