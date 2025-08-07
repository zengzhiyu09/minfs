package com.ksyun.campus.dataserver.domain;



import com.ksyun.campus.metaserver.domain.StatInfo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 代表文件系统中的一个目录节点。
 * 它实现了 INode 接口，并包含一个用于存储子节点的 Map。
 */
public class DirectoryNode implements INode {

    /**
     * 目录的完整路径。
     */
    private final String path;

    /**
     * 存储该目录下的所有子节点（文件或子目录）。
     * Key 是子节点的名称（不带路径），Value 是子节点的 INode 对象。
     * 使用 ConcurrentHashMap 来保证对目录内容的增删改操作是线程安全的。
     */
    private final Map<String, INode> children = new ConcurrentHashMap<>();

    /**
     * 构造函数，在创建目录时调用。
     * @param path 目录的完整路径
     */
    public DirectoryNode(String path) {
        this.path = path;
    }

    /**
     * 将内部的 DirectoryNode 对象转换为用于网络传输的 StatInfo DTO。
     * @return 包含该目录元数据的 StatInfo 对象
     */
    public StatInfo toStatInfo() {
        StatInfo statInfo = new StatInfo();
        statInfo.setPath(path);
        statInfo.setSize(0); // 目录的大小通常认为是0
        statInfo.setMtime(0); // 目录的修改时间可以单独维护，这里简化为0
        statInfo.setType(FileType.Directory);
        statInfo.setReplicaData(null); // 目录没有副本信息
        return statInfo;
    }

    // --- 标准的 Getters ---

    @Override
    public String getPath() {
        return path;
    }

    public Map<String, INode> getChildren() {
        return children;
    }
}