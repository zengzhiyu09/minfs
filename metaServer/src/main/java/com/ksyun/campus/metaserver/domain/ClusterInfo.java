package com.ksyun.campus.metaserver.domain;

import lombok.Data;

import java.util.List;

/**
 * 代表整个文件系统集群的概览信息。
 * 通常由客户端调用 metaServer 的某个接口（如 /getclusterinfo）来获取，
 * 用于展示集群的整体健康状况和节点分布。
 */
@Data
public class ClusterInfo {
    /**
     * 当前集群中的主 MetaServer 节点信息。
     * 集群在任意时刻只有一个主节点。
     */
    private MetaServerMsg masterMetaServer;
    /**
     * 当前集群中的一个从 MetaServer 节点信息。
     * 注意：这个模型假设只有一个从节点，如果系统支持多个从节点，
     * 这里应该是一个 List<MetaServerMsg>。
     */
    private List<MetaServerMsg> slaveMetaServer;
    /**
     * 当前所有存活的 DataServer 节点的信息列表。
     */
    private List<DataServerMsg> dataServer;


}
