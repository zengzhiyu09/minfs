package com.ksyun.campus.metaserver.domain;
/**
 * 封装了一个 MetaServer 节点的基本连接信息。
 */
public class MetaServerMsg {
    /**
     * MetaServer 的主机名或IP地址。
     */
    private String host;
    /**
     * MetaServer 对外提供服务的端口号。
     */
    private int port;

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    @Override
    public String toString() {
        return "MetaServerMsg{" +
                "host='" + host + '\'' +
                ", port=" + port +
                '}';
    }
}
