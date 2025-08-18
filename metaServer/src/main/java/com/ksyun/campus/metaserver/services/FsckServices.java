package com.ksyun.campus.metaserver.services;

import com.ksyun.campus.metaserver.domain.*;
import com.ksyun.campus.metaserver.util.HttpClientUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@Slf4j
public class FsckServices {

    @Autowired
    private MetaService metaService;

    @Autowired
    private RegistService registService;
    private static final int DEFAULT_REPLICA_COUNT = 3; // 系统默认的副本数量

    /**
     * 定时执行的FSCK（文件系统检查）和恢复任务。
     * initialDelay: 应用启动后延迟2分钟开始，给系统足够的时间初始化和收集心跳。
     * fixedDelay: 每次任务结束后，延迟120秒再开始下一次。
     */
    @Scheduled(initialDelay = 120 * 1000, fixedDelay = 120 * 1000)
    public void fsckTask() {
        if (!registService.isLeader()) {
            log.trace("当前节点不是 Leader，跳过本次 Fsck 任务。");
            return;
        }

        log.info("--- [Fsck任务启动] --- Leader 节点开始执行全量文件系统健康检查...");

        try {

            // a. 获取逻辑视图 (fileSystemRoots) 的引用
            Map<String, INode> logicalViewRoots = metaService.getFileSystemRoots();
            //   从逻辑视图中提取出 Block -> Locations 的映射
            Map<String, Set<String>> logicalBlockView = metaService.buildLogicalBlockView(logicalViewRoots);

            // b. 获取物理视图
            Map<String, List<String>> physicalBlockView = metaService.getCopiesInfo();

            Set<String> allLogicalBlocks = logicalBlockView.keySet();
            Set<String> allPhysicalBlocks = physicalBlockView.keySet();

            log.info("Fsck 检查开始. 逻辑视图中块数量: {}, 物理视图中块数量: {}", allLogicalBlocks.size(), allPhysicalBlocks.size());

            //  以逻辑视图为准，检查副本数是否一致
            for (String blockId : allLogicalBlocks) {
                Set<String> expectedLocations = logicalBlockView.getOrDefault(blockId, Collections.emptySet());
                List<String> actualLiveLocations = physicalBlockView.getOrDefault(blockId, Collections.emptyList());

                if (actualLiveLocations.size() < DEFAULT_REPLICA_COUNT) {
                    log.warn("[Fsck] 发现副本不足的块: {}. 期望位置: {}, 实际存活位置: {}", blockId, expectedLocations, actualLiveLocations);
                    recoverUnderReplicatedBlock(blockId, actualLiveLocations, expectedLocations, logicalViewRoots);
                } else if (actualLiveLocations.size() > DEFAULT_REPLICA_COUNT) {
                    log.warn("[Fsck] 发现副本过多的块: {}. 期望位置: {}, 实际存活位置: {}", blockId, expectedLocations, actualLiveLocations);
                    recoverOverReplicatedBlock(blockId, actualLiveLocations, logicalViewRoots);
                }else{  // 数量正确，检查并清理幽灵副本记录
                    Set<String> actualSet = new HashSet<>(actualLiveLocations);
                    Set<String> ghostReplicas = new HashSet<>(expectedLocations);
                    ghostReplicas.removeAll(actualSet);
                    if (!ghostReplicas.isEmpty()) {
                        FileNodeContext fileNodeContext = metaService.findFileNodeForBlock(blockId);
                        log.warn("[Fsck] 发现块 {} (副本数正常) 的幽灵副本记录: {}。将进行清理。", blockId, ghostReplicas);
                        for (String ghostLocation : ghostReplicas) {
                            // 从元数据中移除这个无效的位置
                            metaService.removeBlockReplicaLocation(fileNodeContext.getFileNode(), fileNodeContext.getFileSystemName(), blockId, ghostLocation);
                        }
                    }
                }
            }
            //   以物理视图为准，检查孤儿块
            for (String blockId : allPhysicalBlocks) {
                if (!allLogicalBlocks.contains(blockId)) {
                    List<String> locations = physicalBlockView.get(blockId);
                    log.warn("[Fsck] 发现孤儿块: {}. 它物理上存在于: {}", blockId, locations);
                    deleteOrphanBlock(blockId, locations,logicalViewRoots);
                }
            }

            log.info("--- [Fsck任务完成] ---");

        } catch (Exception e) {
            log.error("执行 Fsck 任务时发生未知异常", e);
        }
    }

    // --- 内部辅助方法 ---



    private void recoverUnderReplicatedBlock(String blockId, List<String> liveLocations, Set<String> expectedLocations, Map<String, INode> roots) throws Exception {
        if (liveLocations.isEmpty()) {
            log.error("[恢复流程] 无法恢复块 {}，因为没有存活的副本作为复制源。", blockId);
            return;
        }

        FileNodeContext context = metaService.findFileNodeForBlock(blockId); //根据blockId寻找FileNodeContext
        if (context == null) {
            log.error("块 {} 在元数据中已无对应文件，可能已被删除。现将其视为孤儿块处理。跳过恢复操作.", blockId);
            return;
        }

        int replicasToCreate = DEFAULT_REPLICA_COUNT - liveLocations.size();
        if (replicasToCreate <= 0) {
            return;
        }

        String sourceDataServer = liveLocations.get(0);

        List<String> targetDataServers = metaService.selectTargetDataServers(replicasToCreate, new ArrayList<>(expectedLocations));

        if (targetDataServers.isEmpty()) {
            log.warn("[恢复流程] 没有足够的目标DataServer来恢复块 {}。需要 {}, 可用 0。", blockId, replicasToCreate);
            return;
        }
        for (String target : targetDataServers) {
            log.info("[恢复流程] 下达指令：从 {} 复制块 {} 到 {}", sourceDataServer, blockId, target);
            String replicateUrl = String.format("http://%s/replicate?blockId=%s&targetDsNode=%s", sourceDataServer, blockId, target);
            Map<String, String> headers = new HashMap<>();
            headers.put("fileSystemName", context.getFileSystemName());
            String response = HttpClientUtil.doPost(replicateUrl, headers);

            if (response != null && response.contains("OK")) {
                log.info("[恢复流程] 成功将块 {} 复制到 {}", blockId, target);
                // 驱动视图统一：更新逻辑视图（内存和数据库）
                FileNode fileNode = context.getFileNode();
                String fsName = context.getFileSystemName();
                metaService.updateLogicalViewForNewReplica(fileNode, fsName,blockId, target);
            } else {
                log.error("[恢复流程] 复制块 {} 到 {} 失败! 响应: {}", blockId, target, response);
            }
        }
    }

    private void recoverOverReplicatedBlock(String blockId, List<String> liveLocations, Map<String, INode> roots) {
        FileNodeContext fileNodeContext = metaService.findFileNodeForBlock(blockId);
        if (fileNodeContext == null) {
            log.error("[恢复流程] 副本过多的块 {} 在元数据中没有对应文件。现将其视为孤儿块处理。", blockId);
            deleteOrphanBlock(blockId, liveLocations,roots);
            return;
        }

        int replicasToRemove = liveLocations.size() - DEFAULT_REPLICA_COUNT;
        log.info("[恢复流程] 开始为块 {} 清理 {} 个多余副本...", blockId, replicasToRemove);

        // 简单地随机选择要删除的副本
        Collections.shuffle(liveLocations);
        List<String> targetsToRemove = liveLocations.subList(0, replicasToRemove);

        for (String targetDs : targetsToRemove) {
            if (deleteBlockOnDataServer(blockId, targetDs,fileNodeContext.getFileSystemName())) {
                // 驱动视图统一：更新逻辑视图（内存和数据库）
                metaService.updateLogicalViewForRemovedReplica(fileNodeContext.getFileNode(), fileNodeContext.getFileSystemName(),blockId, targetDs);
            }
        }
    }

    private void deleteOrphanBlock(String blockId, List<String> locations, Map<String, INode> roots) {
        Set<String> allFileSystemNames = roots.keySet();
        if (allFileSystemNames.isEmpty()) {
            allFileSystemNames.add("default");
        }
        for (String dsNode : locations) {
            boolean deletedOnDs = false;
            for (String fsName : allFileSystemNames) {
                deleteBlockOnDataServer(blockId, dsNode, fsName);
            }
            if (!deletedOnDs) {
                log.warn("在节点 {} 上未能从任何已知文件系统中删除孤儿块 {}", dsNode, blockId);
            }
        }
    }

    private boolean deleteBlockOnDataServer(String blockId,  String dsNode, String fsName) {
        log.info("[恢复流程] 下达指令：从 {} 删除块 {}", dsNode, blockId);
        try {
            // DataServer需要一个能删除单个块的接口
            String deleteUrl = String.format("http://%s/delete?blockId=%s", dsNode, blockId);
            Map<String, String> headers = new HashMap<>();
            headers.put("fileSystemName", fsName);
            String response = HttpClientUtil.doDelete(deleteUrl, headers);
            if (response != null && "OK".equalsIgnoreCase(response.trim())) {
                log.info("[恢复流程] 成功在 {} 上删除了块 {}", dsNode, blockId);
                return true;
            } else {
                log.error("[恢复流程] 从 {} 删除块 {} 失败。响应: {}", dsNode, blockId, response);
                return false;
            }
        } catch (Exception e) {
            log.error("[恢复流程] 从 {} 删除块 {} 时发生异常", dsNode, blockId, e);
            return false;
        }
    }



}