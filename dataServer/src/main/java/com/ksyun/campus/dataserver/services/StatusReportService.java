package com.ksyun.campus.dataserver.services;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.dataserver.util.ZkUtil;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.apache.zookeeper.ZooKeeper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.File;
import java.net.InetAddress;

/**
 * 负责定期向 ZooKeeper 上报本 DataServer 实例的状态信息。
 */
@Service
@EnableScheduling // 启用 Spring 的计划任务功能
@Slf4j
public class StatusReportService {

    @Autowired
    private ZkUtil zkUtil;

    @Autowired
    private Environment environment;

    // 注入数据存储根目录，以便查询磁盘空间
    @Value("${file.storage.root-path:/data/minfs/dataserver}")
    private String rootPath;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private String myNodePath; // 缓存本实例在ZK中的节点路径

    /**
     * 定时任务，每分钟执行一次。
     * fixedRate = 60000 毫秒 = 1 分钟
     */
    @Scheduled(fixedRate = 60000)
    public void reportStatus() {
        try {
            // 如果节点路径还未初始化，先进行初始化
            // 这确保了此任务会在 RegistService 成功注册后才真正工作
            if (myNodePath == null) {
                initializeNodePath();
            }

            // 如果节点路径仍然无效，则跳过本次上报
            if (myNodePath == null) {
                log.warn("【状态上报】无法确定ZK节点路径，跳过本次状态上报。");
                return;
            }

            // 1. 获取当前状态信息
            ServerStatus status = getCurrentStatus();
            byte[] statusData = objectMapper.writeValueAsBytes(status);

            // 2. 更新 ZooKeeper 节点上的数据
            ZooKeeper zk = zkUtil.getZooKeeper();
            // 使用 setData 更新节点，-1 表示不关心版本号
            zk.setData(myNodePath, statusData, -1);

            log.info("【状态上报】成功向 ZK 节点 {} 上报最新状态: {}", myNodePath, new String(statusData));

        } catch (Exception e) {
            log.error("【状态上报】定期上报状态至 ZooKeeper 失败！", e);
        }
    }

    /**
     * 初始化本实例在 ZK 中的节点路径。
     * 这个方法会在第一次上报时被调用。
     */
    private void initializeNodePath() throws Exception {
        String host = InetAddress.getLocalHost().getHostAddress();
        String port = environment.getProperty("server.port", "8001");
        String nodeName = host + ":" + port;
        this.myNodePath = "/minfs/dataservers/" + nodeName;
    }

    /**
     * 获取当前服务器的各项状态指标。
     * @return 包含状态信息的 ServerStatus 对象
     */
    private ServerStatus getCurrentStatus() {
        File storageDir = new File(rootPath);
        long totalSpace = storageDir.getTotalSpace(); // 总空间 (bytes)
        long freeSpace = storageDir.getFreeSpace();   // 剩余空间 (bytes)
        long usedSpace = totalSpace - freeSpace;      // 已用空间 (bytes)

        // TODO: 获取更精确的文件/块数量
        int fileTotal = 0;
        File[] files = storageDir.listFiles();
        if (files != null) {
            fileTotal = files.length;
        }

        // 从配置文件读取 rack 和 zone 信息
        String rack = environment.getProperty("dataserver.rack", "rack-1");
        String zone = environment.getProperty("dataserver.zone", "zone-a");

        return new ServerStatus(totalSpace, usedSpace, fileTotal, rack, zone);
    }

    /**
     * 用于序列化为JSON的状态数据内部类。
     */
    @Data
    private static class ServerStatus {
        private final long capacity; // 总容量 (bytes)
        private final long useCapacity; // 已用容量 (bytes)
        private final int fileTotal; // 文件/块总数
        private final String rack;
        private final String zone;

        public ServerStatus(long capacity, long useCapacity, int fileTotal, String rack, String zone) {
            this.capacity = capacity;
            this.useCapacity = useCapacity;
            this.fileTotal = fileTotal;
            this.rack = rack;
            this.zone = zone;
        }
    }
}