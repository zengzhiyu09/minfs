package com.ksyun.campus.dataserver.domain;

/**
 * INode 接口，代表文件系统中的一个节点（索引节点）。
 * 在这个设计中，它是一个抽象的、通用的概念，可以是文件（FileNode）或目录（DirectoryNode）。
 * 它定义了所有节点都必须具备的共同行为。
 */
public interface INode {

    /**
     * 获取该节点的完整路径。
     * @return 路径字符串，例如 "/a/b/c.txt" 或 "/a/b"
     */
    String getPath();

}