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
import java.util.ArrayList;
import java.util.List;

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
   private static long fileSize;
   private static int fileCount;
    private static  final long capacity =  1024 * 1024 * 1024L;
    private static List<String> blocks;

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
            fileSize += file.length();
            fileCount++;
            blocks.add(file.getName());
        }
    }

    /**
     * 定时任务，每分钟执行一次。
     * fixedRate = 30000 毫秒 = 30s
     */
    @Scheduled(fixedRate = 30000)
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
        fileSize=0;
        fileCount=0;
        blocks=new ArrayList<>();
        String host = InetAddress.getLocalHost().getHostAddress();
        String port = environment.getProperty("server.port", "8001");
        String nodeName = (host + ":" + port).replace(":", "-");
        File storageDir = new File(rootPath+"/"+nodeName);
        calculateDirectorySize(storageDir);


        String rack = environment.getProperty("dataserver.rack", "rack-1");
        String zone = environment.getProperty("dataserver.zone", "zone-a");

        // 使用更新后的 totalBlockCount
        return new ServerStatus(capacity, fileSize, fileCount, rack, zone, blocks);
    }

    @Data
    public static class ServerStatus {
        private final long capacity;
        private final long useCapacity;
        private final int fileTotal; // 这个字段现在代表的是“块”总数
        private final String rack;
        private final String zone;
        private final List<String> blocks;

        public ServerStatus(long capacity, long useCapacity, int fileTotal, String rack, String zone, List<String> blocks) {
            this.capacity = capacity;
            this.useCapacity = useCapacity;
            this.fileTotal = fileTotal;
            this.rack = rack;
            this.zone = zone;
            this.blocks = blocks;
        }
    }

    /**
     * 核心的状态扫描与上报逻辑。
     * 这个方法现在是 public 的，可以被 Controller 调用以实现实时刷新。
     * @return 返回本次上报的状态对象，方便调用者获取信息；如果失败则返回 null。
     */
    public ServerStatus triggerReport() {
        try {
            if (myNodePath == null) {
                initializeNodePath();
            }
            if (myNodePath == null) {
                log.warn("【状态上报】无法确定ZK节点路径，跳过本次状态上报。");
                return null;
            }

            // 1. 获取当前状态信息
            ServerStatus status = getCurrentStatus();
            if (status == null) {
                log.error("【状态上报】获取当前服务器状态失败。");
                return null;
            }
            byte[] statusData = objectMapper.writeValueAsBytes(status);

            // 2. 更新 ZooKeeper 节点上的数据
            ZooKeeper zk = zkUtil.getZooKeeper();
            zk.setData(myNodePath, statusData, -1);

            log.info("【状态上报】成功向 ZK 节点 {} 上报最新状态，共 {} 个块。", myNodePath, status.getBlocks().size());
            return status; // 返回成功的状态对象

        } catch (Exception e) {
            log.error("【状态上报】执行状态上报至 ZooKeeper 失败！", e);
            return null; // 发生异常时返回 null
        }
    }

}