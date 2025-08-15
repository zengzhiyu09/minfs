package com.ksyun.campus.metaserver.domain;

import lombok.Data;

import java.util.List;

/**
 * 封装了一个 DataServer 节点的详细信息。
 * 这个对象既用于在 ClusterInfo 中展示节点状态，
 * 也可能用于在返回数据块位置时指定具体的服务器。
 */
@Data
public class DataServerMsg {
    private List<String> blocks;
    private String zone;
    private String rack;
    /**
     * DataServer 的主机名或IP地址。
     */
    private String host;
    /**
     * DataServer 对外提供服务的端口号。
     */
    private int port;
    /**
     * 该 DataServer 上存储的文件（或块）总数。
     * 用于监控和负载均衡。
     */
    private int fileTotal;
    /**
     * 该 DataServer 的总存储容量（例如，单位可以是 MB 或 GB）。
     */
    private long capacity;
    /**
     * 已使用的存储容量。
     */
    private long useCapacity;


}
