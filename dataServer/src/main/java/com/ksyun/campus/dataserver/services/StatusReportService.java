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
import java.net.UnknownHostException;
import java.util.Objects;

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
     * 此方法已修改，可以正确地统计所有命名空间下的文件（块）总数。
     *
     * @return 包含状态信息的 ServerStatus 对象
     */
    private ServerStatus getCurrentStatus() throws UnknownHostException {
        String host = InetAddress.getLocalHost().getHostAddress();
        String port = environment.getProperty("server.port", "8001");
        String nodeName = (host + ":" + port).replace(":", "-");
        File storageDir = new File(rootPath+"/"+nodeName);
        long totalSpace = storageDir.getTotalSpace();
        long freeSpace = storageDir.getFreeSpace();
        long usedSpace = totalSpace - freeSpace;

        // --- 这是修改后的核心逻辑 ---
        int totalBlockCount = 0;
        // 确保根目录存在且是一个目录
        if (storageDir.exists() && storageDir.isDirectory()) {
            // 1. 列出所有的命名空间目录 (e.g., [my-fs-1, my-fs-2])
            File[] namespaceDirs = storageDir.listFiles();
            if (namespaceDirs != null) {
                // 2. 遍历每一个命名空间目录
                for (File namespaceDir : namespaceDirs) {
                    // 3. 确保它是一个目录，而不是一个意外放错的文件
                    if (namespaceDir.isDirectory()) {
                        // 4. 计算该命名空间下的文件数量，并累加到总数中
                        // Objects.requireNonNull 来避免 listFiles() 返回 null 时出现 NullPointerException
                        totalBlockCount += Objects.requireNonNull(namespaceDir.listFiles()).length;
                    }
                }
            }
        }
        log.debug("【状态上报】统计到当前节点总块数为: {}", totalBlockCount);

        String rack = environment.getProperty("dataserver.rack", "rack-1");
        String zone = environment.getProperty("dataserver.zone", "zone-a");

        // 使用更新后的 totalBlockCount
        return new ServerStatus(totalSpace, usedSpace, totalBlockCount, rack, zone);
    }

    @Data
    private static class ServerStatus {
        private final long capacity;
        private final long useCapacity;
        private final int fileTotal; // 这个字段现在代表的是“块”总数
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