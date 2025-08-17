package com.ksyun.campus.client.domain;

import lombok.Data;

import java.util.List;

/**
 * 封装了一个 MetaServer 节点的基本连接信息。
 */
@Data
public class MetaServerMsg{
    /**
     * MetaServer 的主机名或IP地址。
     */
    private String host;
    /**
     * MetaServer 对外提供服务的端口号。
     */
    private int port;

}
