package com.ksyun.campus.dataserver.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.dataserver.util.ZkUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.zookeeper.CreateMode;
import org.apache.zookeeper.KeeperException;
import org.apache.zookeeper.ZooDefs;
import org.apache.zookeeper.ZooKeeper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DataServer 的注册服务。
 * 实现了 ApplicationRunner 接口，因此会在 Spring Boot 应用启动完成后自动执行 run 方法。
 * 核心职责是将本 DataServer 实例的信息作为一个临时节点注册到 ZooKeeper 中，
 * 以便 MetaServer 能够发现和监控。
 */
@Component
@Slf4j
public class RegistService implements ApplicationRunner {

    @Autowired
    private ZkUtil zkUtil; // 注入由 ZkConfig 创建的 ZkUtil Bean

    @Autowired
    private Environment environment; // 注入 Spring 环境对象，用于获取配置属性

    // 注入数据存储根目录，用于计算初始容量
    @Value("${file.storage.root-path:/data/minfs/dataserver}")
    private String rootPath;

    // ZK 中用于 DataServer 注册的父路径
    private static final String DATA_SERVER_REGISTRY_PATH = "/minfs/dataservers";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private static long totalSize = 0;
    private static int fileCount = 0;
    private static List<String>blocks;
    private static  final long capacity =  1024 * 1024 * 1024L;
    /**
     * Spring Boot 应用启动后会自动调用此方法。
     * @param args 应用程序启动参数
     */
    @Override
    public void run(ApplicationArguments args) throws Exception {
        registToCenter();
    }

    /**
     * 执行向 ZooKeeper 中心的注册逻辑。
     */
    public void registToCenter() {
        try {
            // 从 ZkUtil 获取一个已连接的 ZooKeeper 客户端实例
            ZooKeeper zk = zkUtil.getZooKeeper();

            // 步骤 1: 确保 ZooKeeper 中的父路径存在，如果不存在则创建。
            // 这是健壮性保证，防止因父路径缺失导致注册失败。
            ensureParentPathExists(zk);

            // 步骤 2: 准备本实例的节点信息，包括节点路径和节点数据。
            String nodePath = buildNodePath();
            byte[] nodeData = buildInitialNodeData();

            // 步骤 3: 在 ZK 中创建临时节点（Ephemeral Node）。
            // 这是实现服务注册、心跳和自动故障检测的核心。
            // 只要本服务进程存活，此节点就存在；进程退出，节点会自动被 ZK 删除。
            String createdPath = zk.create(nodePath,
                    nodeData,
                    ZooDefs.Ids.OPEN_ACL_UNSAFE, // 使用开放的ACL，允许任何客户端读写
                    CreateMode.EPHEMERAL);      // 关键：创建为临时节点

            log.info("【DS注册】DataServer 实例成功注册到 ZooKeeper！路径: {}, 初始数据: {}", createdPath, new String(nodeData));

        } catch (KeeperException.NodeExistsException e) {
            log.warn("【DS注册】尝试注册时 ZK 节点已存在: {}。这可能发生在服务快速重启时，通常是安全的。", e.getPath());
        } catch (Exception e) {
            log.error("【DS注册】DataServer 注册到 ZooKeeper 失败！应用将无法被 MetaServer 发现。", e);
            // 抛出运行时异常，可以让 Spring Boot 应用启动失败，这是一种快速失败的策略
            throw new RuntimeException("DataServer registration to ZooKeeper failed", e);
        }
    }

    /**
     * 内部辅助方法：构建本实例在 ZK 中应该注册的完整路径。
     * @return 节点路径字符串，例如 "/minfs/dataservers/192.168.1.10:8001"
     */
    private String buildNodePath() throws Exception {
        String host = InetAddress.getLocalHost().getHostAddress();
        String port = environment.getProperty("server.port", "8001");
        String nodeName = host + ":" + port;
        return DATA_SERVER_REGISTRY_PATH + "/" + nodeName;
    }

    /**
     * 内部辅助方法：构建本实例初次注册时要写入 ZK 节点的数据。
     * @return 序列化为 byte[] 的 JSON 数据
     */
    private byte[] buildInitialNodeData() throws Exception {
        String host = InetAddress.getLocalHost().getHostAddress();
        String port = environment.getProperty("server.port", "8001");
        String nodeName = host + "-" + port;
        File storageDir = new File(rootPath+"/"+nodeName);
        calculateDirectorySize(storageDir);
        String rack = environment.getProperty("dataserver.rack", "rack-default");
        String zone = environment.getProperty("dataserver.zone", "zone-default");

        Map<String, Object> statusMap = new HashMap<>();
        statusMap.put("capacity", capacity);
        statusMap.put("useCapacity", totalSize);
        statusMap.put("fileTotal", fileCount); // 初始时文件/块数为0
        statusMap.put("rack", rack);
        statusMap.put("zone", zone);
        statusMap.put("blocks", blocks);
        return objectMapper.writeValueAsBytes(statusMap);
    }

    /**
     * 递归计算目录大小和文件数量
     * @param file 要计算的文件或目录
     */
    private  void calculateDirectorySize(File file) {
        if (file.isDirectory()) {
            // 如果是目录，获取所有子文件和子目录
            File[] files = file.listFiles();
            if (files != null) {
                for (File childFile : files) {
                    // 递归处理每个子文件/目录
                    calculateDirectorySize(childFile);
                }
            }
        } else {
            // 如果是文件，累加大小和数量
            totalSize += file.length();
            fileCount++;
        }
    }


    /**
     * 内部辅助方法：确保 ZK 上的父路径存在。
     */
    private void ensureParentPathExists(ZooKeeper zk) throws KeeperException, InterruptedException {
        if (zk.exists(DATA_SERVER_REGISTRY_PATH, false) == null) {
            try {
                if (zk.exists("/minfs", false) == null) {
                    zk.create("/minfs", new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
                }
                zk.create(DATA_SERVER_REGISTRY_PATH, new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
                log.info("【DS注册】成功创建DataServer注册父路径: {}", DATA_SERVER_REGISTRY_PATH);
            } catch (KeeperException.NodeExistsException ignore) {
                // 在并发环境下，其他实例可能已经创建了路径，这是正常现象，直接忽略。
            }
        }
    }

    /**
     * 这个方法在 DataServer 端没有实际意义，因为 DataServer 作为工作节点，
     * 通常不需要关心其他兄弟节点的存在。获取集群中所有 DataServer 列表是 MetaServer 的职责。
     * 这里我们返回 null 并打印一条警告日志，以明确其不被支持。
     * @return null
     */
    public List<Map<String, Integer>> getDslist() {
        log.warn("getDslist() 方法在 DataServer 端不被支持。请通过 MetaServer 的 API 查询集群信息。");
        return null;
    }
}