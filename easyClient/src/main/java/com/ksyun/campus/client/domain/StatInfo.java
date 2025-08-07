package com.ksyun.campus.client.domain;

import java.util.List;

/**
 * StatInfo 类代表一个文件或目录的元数据信息。
 * "Stat" 是 "statistics"（统计）或 "status"（状态）的常用缩写，在文件系统中通常指代文件的属性信息。
 * 这个类的实例会在客户端（easyClient）和元数据服务器（metaServer）之间作为数据传输对象（DTO）进行传递。
 * 例如，当客户端请求获取文件属性时，metaServer 会构建一个 StatInfo 对象，将其序列化为 JSON 字符串，然后返回给客户端。
 * {
 *   "path": "/videos/holiday.mp4",
 *   "size": 15728640,
 *   "mtime": 1692158400000,
 *   "type": "File",
 *   "replicaData": [
 *     // --- 第1个数据块 (ID: blk-holiday-0000) 的3个副本 ---
 *     {
 *       "id": "blk-holiday-0000",
 *       "dsNode": "192.168.1.102:8001",
 *       "path": "/data/blk-holiday-0000"
 *     },
 *     {
 *       "id": "blk-holiday-0000",
 *       "dsNode": "192.168.1.103:8001",
 *       "path": "/data/blk-holiday-0000"
 *     },
 *     {
 *       "id": "blk-holiday-0000",
 *       "dsNode": "192.168.1.104:8001",
 *       "path": "/data/blk-holiday-0000"
 *     },
 *     // --- 第2个数据块 (ID: blk-holiday-0001) 的3个副本 ---
 *     {
 *       "id": "blk-holiday-0001",
 *       "dsNode": "192.168.1.101:8001",
 *       "path": "/data/blk-holiday-0001"
 *     },
 *     {
 *       "id": "blk-holiday-0001",
 *       "dsNode": "192.168.1.102:8001",
 *       "path": "/data/blk-holiday-0001"
 *     },
 *     {
 *       "id": "blk-holiday-0001",
 *       "dsNode": "192.168.1.104:8001",
 *       "path": "/data/blk-holiday-0001"
 *     }
 *   ]
 * }
 */
public class StatInfo
{

    /**
     * 文件或目录的完整路径。
     * 例如："/data/images/photo.jpg"
     */
    public String path;
    /**
     * 文件的大小，单位是字节（Byte）。
     * 如果这是一个目录，通常大小为 0。
     */
    public long size;
    /**
     * 最后修改时间（Modification Time）。
     * 这是一个长整型的时间戳，通常是自 1970年1月1日 00:00:00 UTC 以来的毫秒数。
     * 可以使用 System.currentTimeMillis() 来获取。
     */
    public long mtime;
    /**
     * 节点的类型，用于区分是文件还是目录。
     * 这是一个枚举类型（FileType），可能包含 FILE 和 DIRECTORY 两个值。
     */
    public FileType type;
    /**
     * 副本数据信息列表。
     * 这个字段仅对文件（FILE）类型有意义。
     * 它包含了一个文件被切分成的所有数据块（Block）的信息。
     * 每个 ReplicaData 对象代表一个数据块，里面包含了该数据块的ID和存储它的所有 dataServer 的位置信息。
     * 如果这是一个目录，此字段通常为 null 或者是一个空列表。
     */
    public List<ReplicaData> replicaData;
    public StatInfo() {}

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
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

    public FileType getType() {
        return type;
    }

    public void setType(FileType type) {
        this.type = type;
    }

    public List<ReplicaData> getReplicaData() {
        return replicaData;
    }

    public void setReplicaData(List<ReplicaData> replicaData) {
        this.replicaData = replicaData;
    }

    @Override
    public String toString() {
        return "StatInfo{" +
                "path='" + path + '\'' +
                ", size=" + size +
                ", mtime=" + mtime +
                ", type=" + type +
                ", replicaData=" + replicaData +
                '}';
    }
}
