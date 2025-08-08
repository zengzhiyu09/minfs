package com.ksyun.campus.metaserver.config;

import org.apache.curator.RetryPolicy;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.CuratorFrameworkFactory;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class Zkconfig {

    private final String zkAddress="localhost:2181"; // 例如：127.0.0.1:2181

    @Bean
    public CuratorFramework curatorFramework() {
        // 重试策略：初始间隔1秒，最多重试3次
        RetryPolicy retryPolicy = new ExponentialBackoffRetry(1000, 3);
        CuratorFramework client = CuratorFrameworkFactory.builder()
                .connectString(zkAddress)
                .retryPolicy(retryPolicy)
                .sessionTimeoutMs(1000) // 会话超时
                .connectionTimeoutMs(30000) // 连接超时
                .build();
        client.start(); // 启动客户端
        return client;
    }
}