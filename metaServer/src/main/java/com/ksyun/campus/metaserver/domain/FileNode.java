package com.ksyun.campus.metaserver.domain;



import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 代表文件系统中的一个文件节点。
 * 它实现了 INode 接口，并包含了文件特有的属性。
 */
public class FileNode implements INode {

    /**
     * 文件的完整路径。
     */
    private final String path;

    /**
     * 文件的大小，单位为字节。
     * 这个值应该在文件写入完成时（例如客户端调用 close()）被精确设置。
     */
    private long size = 0;

    /**
     * 文件的最后修改时间戳。
     */
    private long mtime;

    private String fileUUID;

    /**
     * 存储该文件所有数据块的所有副本信息。
     * 这是一个扁平化的列表，根据客户端SDK的需要进行设计。
     * 使用 Collections.synchronizedList 保证列表操作的线程安全。
     */
    private final List<ReplicaData> replicaData = Collections.synchronizedList(new ArrayList<>());

    /**
     * 构造函数，在创建文件时调用。
     * @param path 文件的完整路径
     */
    public FileNode(String path) {
        this.path = path;
        this.mtime = System.currentTimeMillis(); // 初始化时设置当前时间为修改时间
    }

    /**
     * 将内部的 FileNode 对象转换为用于网络传输的 StatInfo DTO（数据传输对象）。
     * @return 包含该文件元数据的 StatInfo 对象
     */
    public StatInfo toStatInfo() {
        StatInfo statInfo = new StatInfo();
        statInfo.setPath(path);
        statInfo.setSize(size);
        statInfo.setMtime(mtime);
        statInfo.setType(FileType.File);
        // 返回列表的拷贝，防止外部调用者修改内部状态，保证线程安全
        statInfo.setReplicaData(new ArrayList<>(replicaData));
        return statInfo;
    }

    // --- 标准的 Getters 和 Setters ---

    @Override
    public String getPath() {
        return path;
    }

    public long getSize() {
        return size;
    }

    public void setSize(long size) {
        this.size = size;
    }

    public long getMtime() {
        return mtime;
    }

    public void setMtime(long mtime) {
        this.mtime = mtime;
    }

    public List<ReplicaData> getReplicaData() {
        return replicaData;
    }

    public String getFileUUID() {
        return fileUUID;
    }

    public void setFileUUID(String fileUUID) {
        this.fileUUID = fileUUID;
    }
}