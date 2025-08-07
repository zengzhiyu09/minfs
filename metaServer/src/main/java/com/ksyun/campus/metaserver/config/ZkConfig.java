package com.ksyun.campus.metaserver.config; // 建议放到一个专门的config包下

import com.ksyun.campus.metaserver.util.ZkUtil; // 引入你刚复制过来的ZkUtil
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ZooKeeper 配置类。
 * 这个类的作用是，使用Spring的方式来配置和管理一个框架无关的 ZkUtil 对象。
 * 它将 ZkUtil 的实例注册到 Spring 容器中，使其可以被其他服务（如RegistService）注入。
 */
@Configuration
public class ZkConfig {

    // 1. 使用 @Value 注解，让 Spring 从 application.yml/properties 中读取 ZK 地址。
    //    这是 Spring 环境下获取配置的最佳方式。
    @Value("${zookeeper.addr:127.0.0.1:2181}")
    private String zkAddress;

    /**
     * 定义一个 Spring Bean，类型为 ZkUtil。
     * Spring 容器在启动时会自动调用这个方法。
     * @return 一个初始化好的 ZkUtil 实例
     */
    @Bean(destroyMethod = "destroy") // 2. 关键点：指定销毁方法。
    // 当Spring容器关闭时，会自动调用 ZkUtil 实例的 "destroy" 方法。
    // 这就替代了 @PreDestroy 注解的功能。
    public ZkUtil zkUtil() {
        // 3. 手动创建我们框架无关的 ZkUtil 实例。
        ZkUtil zkUtil = new ZkUtil(zkAddress);

        // 4. 手动调用其初始化方法。
        //    这就替代了 @PostConstruct 注解的功能。
        zkUtil.init();

        // 5. 将创建并初始化好的实例返回给 Spring 容器。
        return zkUtil;
    }
}