package com.ksyun.campus.client.util;

import org.apache.curator.RetryPolicy;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.CuratorFrameworkFactory;
import org.apache.curator.retry.ExponentialBackoffRetry;

public class ZkUtil {

    private static final String zkAddress = "172.16.0.23:2181";//远程
    //private static final String zkAddress = "localhost:2181";//本地
    // 节点路径常量，方便统一维护
    private static final String MASTER_NODE_PATH = "/minfs/master";
    // 单例客户端，避免频繁创建连接
    private static CuratorFramework client;

    // 初始化客户端（单例模式）
    private static CuratorFramework getClient() {
        if (client == null) {
            RetryPolicy retryPolicy = new ExponentialBackoffRetry(1000, 3);
            client = CuratorFrameworkFactory.builder()
                    .connectString(zkAddress)
                    .retryPolicy(retryPolicy)
                    .sessionTimeoutMs(5000) // 延长会话超时（1秒可能过短）
                    .connectionTimeoutMs(30000)
                    .build();
            client.start();
        }
        return client;
    }

    public static String getMaster() throws Exception {
        CuratorFramework client = getClient();

        return new String(client.getChildren().forPath(MASTER_NODE_PATH).get(0));
    }


}
