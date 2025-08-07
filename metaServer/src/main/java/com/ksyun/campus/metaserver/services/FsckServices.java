package com.ksyun.campus.metaserver.services;

import com.ksyun.campus.metaserver.domain.*;
import com.ksyun.campus.metaserver.util.HttpClientUtil; // 假设有一个通用的HttpClientUtil
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@EnableScheduling // 确保在主启动类或配置类上也添加了 @EnableScheduling
@Slf4j
public class FsckServices {

    @Autowired
    private MetaService metaService;

    // 扫描周期小于等于120s，这里设置为每2分钟执行一次
    @Scheduled(fixedRate = 120 * 1000)
    public void fsckTask() {
        // 1. 只有 Master 节点才执行 FSCK 任务
        if (!metaService.isMaster()) {
            return;
        }

        log.info("【FSCK】开始执行文件系统健康检查...");

        // 2. 从 MetaService 获取当前系统状态
        INode rootNode = metaService.getFileSystemRoot("default"); // 假设MetaService提供此方法
        List<DataServerMsg> liveDataServers = metaService.getLiveDataServers(); // 假设MetaService提供此方法

        if (rootNode == null) {
            log.warn("【FSCK】无法获取文件系统根节点，检查中止。");
            return;
        }

        // 将存活的DataServer列表转换为Set，便于快速查找
        final Set<String> liveDataServerAddresses = liveDataServers.stream()
                .map(ds -> ds.getHost() + ":" + ds.getPort())
                .collect(Collectors.toSet());

        // 3. 启动递归扫描
        traverseAndCheck(rootNode, liveDataServerAddresses);

        log.info("【FSCK】文件系统健康检查完成。");
    }

    /**
     * 递归遍历元数据树，检查所有文件。
     * @param node 当前节点
     * @param liveDataServerAddresses 存活的DataServer地址集合
     */
    private void traverseAndCheck(INode node, Set<String> liveDataServerAddresses) {
        if (node instanceof FileNode) {
            checkFileReplicas((FileNode) node, liveDataServerAddresses);
        } else if (node instanceof DirectoryNode) {
            for (INode child : ((DirectoryNode) node).getChildren().values()) {
                traverseAndCheck(child, liveDataServerAddresses);
            }
        }
    }

    /**
     * 检查单个文件的所有数据块的副本健康状况。
     * @param fileNode 要检查的文件节点
     * @param liveDataServerAddresses 存活的DataServer地址集合
     */
    private void checkFileReplicas(FileNode fileNode, Set<String> liveDataServerAddresses) {
        // 1. 对文件内所有副本按 blockId 进行分组
        Map<String, List<ReplicaData>> blockMap = fileNode.getReplicaData().stream()
                .collect(Collectors.groupingBy(replica -> replica.id));

        // 2. 遍历每一个逻辑块
        for (Map.Entry<String, List<ReplicaData>> entry : blockMap.entrySet()) {
            String blockId = entry.getKey();
            List<ReplicaData> replicas = entry.getValue();

            // 3. 计算当前存活的副本数
            List<ReplicaData> liveReplicas = replicas.stream()
                    .filter(replica -> liveDataServerAddresses.contains(replica.dsNode))
                    .collect(Collectors.toList());

            int expectedReplicas = 3; // 系统要求的副本数
            int liveReplicaCount = liveReplicas.size();

            // 4. 判断是否需要修复
            if (liveReplicaCount < expectedReplicas) {
                log.warn("【FSCK】发现副本不足！文件: {}, 块ID: {}, 预期副本数: {}, 存活副本数: {}",
                        fileNode.getPath(), blockId, expectedReplicas, liveReplicaCount);

                // 5. 触发修复流程
                initiateReplication(blockId, liveReplicas, liveDataServerAddresses, expectedReplicas - liveReplicaCount);
            }
        }
    }

    /**
     * 启动一个或多个复制任务来修复一个副本不足的数据块。
     * @param blockId 要修复的块ID
     * @param liveReplicas 当前存活的副本列表
     * @param liveDataServerAddresses 所有存活的DS地址
     * @param numReplicasNeeded 需要额外创建的副本数量
     */
    private void initiateReplication(String blockId, List<ReplicaData> liveReplicas, Set<String> liveDataServerAddresses, int numReplicasNeeded) {
        if (liveReplicas.isEmpty()) {
            log.error("【FSCK-修复】严重错误：块 {} 的所有副本都已丢失，无法修复！", blockId);
            return;
        }

        // a. 选择一个存活的副本作为复制源
        ReplicaData sourceReplica = liveReplicas.get(0);
        String sourceDsNode = sourceReplica.dsNode;

        // b. 找出所有“候选”的目标DataServer（即存活的、且当前没有这个块副本的DS）
        List<String> candidateTargetNodes = liveDataServerAddresses.stream()
                .filter(dsAddress -> liveReplicas.stream().noneMatch(r -> r.dsNode.equals(dsAddress)))
                .collect(Collectors.toList());

        if (candidateTargetNodes.size() < numReplicasNeeded) {
            log.warn("【FSCK-修复】没有足够的目标节点来修复块 {}。需要 {} 个，但只找到 {} 个。",
                    blockId, numReplicasNeeded, candidateTargetNodes.size());
            return;
        }

        // c. 为每个需要的副本选择一个目标并发送复制指令
        for (int i = 0; i < numReplicasNeeded; i++) {
            String targetDsNode = candidateTargetNodes.get(i);
            log.info("【FSCK-修复】正在为块 {} 启动复制任务：从 {} -> {}", blockId, sourceDsNode, targetDsNode);

            // d. 向源DataServer发送HTTP请求，命令它进行复制
            //    你需要和 DataServer 约定好这个接口
            String replicateUrl = String.format("http://%s/replicate?blockId=%s&targetDsNode=%s",
                    sourceDsNode, blockId, targetDsNode);

            // 这个调用可以是异步的，因为复制可能需要一些时间。
            // 生产系统会有更复杂的任务管理和状态跟踪。
            // 这里我们用一个简单的同步POST调用来模拟。
            String response = HttpClientUtil.doPost(replicateUrl, null, -1);
            if (response != null && response.contains("OK")) {
                log.info("【FSCK-修复】成功向 {} 发送复制指令。", sourceDsNode);
                // e. 成功后，需要更新元数据
                metaService.addReplicaToBlock(blockId, targetDsNode); // 假设MetaService提供此方法
            } else {
                log.error("【FSCK-修复】向 {} 发送复制指令失败。", sourceDsNode);
            }
        }
    }
}