package com.ksyun.campus.metaserver.services;

import com.ksyun.campus.metaserver.domain.*;
import com.ksyun.campus.metaserver.util.HttpClientUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
public class FsckServices {

    @Autowired
    private MetaService metaService;

    @Autowired
    private RegistService registService;

    @Autowired
    private MetadataService metadataService;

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
            Map<String, Set<String>> logicalBlockView = buildLogicalBlockView(logicalViewRoots);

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
                    recoverUnderReplicatedBlock(blockId, actualLiveLocations, logicalViewRoots);
                } else if (actualLiveLocations.size() > DEFAULT_REPLICA_COUNT) {
                    log.warn("[Fsck] 发现副本过多的块: {}. 期望位置: {}, 实际存活位置: {}", blockId, expectedLocations, actualLiveLocations);
                    recoverOverReplicatedBlock(blockId, actualLiveLocations, logicalViewRoots);
                }
            }

            //  步骤 3: 以物理视图为准，检查孤儿块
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

    /**
     * 从 fileSystemRoots (逻辑视图) 构建出 Block -> Locations 的映射
     */
    private Map<String, Set<String>> buildLogicalBlockView(Map<String, INode> roots) {
        Map<String, Set<String>> blockView = new HashMap<>();
        List<FileNode> allFiles = new ArrayList<>();
        // 递归遍历所有文件节点
        for (INode rootNode : roots.values()) {
            collectFilesRecursively(rootNode, allFiles);
        }
        // 从文件节点中提取块信息
        for (FileNode file : allFiles) {
            for (ReplicaData replica : file.getReplicaData()) {
                blockView.computeIfAbsent(replica.id, k -> new HashSet<>()).add(replica.dsNode);
            }
        }
        return blockView;
    }

    private void collectFilesRecursively(INode node, List<FileNode> fileList) {
        if (node instanceof FileNode) {
            fileList.add((FileNode) node);
        } else if (node instanceof DirectoryNode) {
            for (INode child : ((DirectoryNode) node).getChildren().values()) {
                collectFilesRecursively(child, fileList);
            }
        }
    }

    /**
     * 根据块ID，在逻辑视图中反向查找它所属的文件节点
     */
    private FileNodeContext findFileNodeForBlock(String blockId, Map<String, INode> roots) {
        // 为了效率，我们可以先构建一个所有文件的列表
        List<FileNode> allFiles = new ArrayList<>();
        for (INode rootNode : roots.values()) {
            collectFilesRecursively(rootNode, allFiles);
        }

        for (FileNode file : allFiles) {
            for (ReplicaData replica : file.getReplicaData()) {
                if (replica.id.equals(blockId)) {
                    String fsName = getFileSystemNameForNode(file, roots);
                    return new FileNodeContext(file, fsName);
                }
            }
        }
        return null;
    }

    private String getFileSystemNameForNode(INode targetNode, Map<String, INode> roots) {
        for (Map.Entry<String, INode> entry : roots.entrySet()) {
            if (isDescendant(entry.getValue(), targetNode)) {
                return entry.getKey();
            }
        }
        return "default"; // 备用名称
    }

    private boolean isDescendant(INode parent, INode potentialChild) {
        if (parent == potentialChild) return true;
        if (parent instanceof DirectoryNode) {
            for (INode child : ((DirectoryNode) parent).getChildren().values()) {
                if (isDescendant(child, potentialChild)) return true;
            }
        }
        return false;
    }

    private void recoverUnderReplicatedBlock(String blockId, List<String> liveLocations, Map<String, INode> roots) throws Exception {
        if (liveLocations.isEmpty()) {
            log.error("[恢复流程] 无法恢复块 {}，因为没有存活的副本作为复制源。", blockId);
            return;
        }

        FileNodeContext context = findFileNodeForBlock(blockId, roots); //根据blockId寻找FileNodeContext
        if (context == null) {
            log.error("块 {} 在元数据中已无对应文件，可能已被删除。现将其视为孤儿块处理。跳过恢复操作.", blockId);
            return;
        }

        int replicasToCreate = DEFAULT_REPLICA_COUNT - liveLocations.size();
        String sourceDataServer = liveLocations.get(0); // 选择第一个存活节点作为复制源

        List<String> targetDataServers = metaService.selectTargetDataServers(replicasToCreate, liveLocations);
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
                updateLogicalViewForNewReplica(fileNode, fsName,blockId, target);
            } else {
                log.error("[恢复流程] 复制块 {} 到 {} 失败! 响应: {}", blockId, target, response);
            }
        }
    }

    private void recoverOverReplicatedBlock(String blockId, List<String> liveLocations, Map<String, INode> roots) {
        FileNodeContext fileNodeContext = findFileNodeForBlock(blockId, roots);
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
                updateLogicalViewForRemovedReplica(fileNodeContext.getFileNode(), fileNodeContext.getFileSystemName(),blockId, targetDs);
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

    // --- 用于更新逻辑视图（内存 + 持久化）的方法 ---

    private void updateLogicalViewForNewReplica(FileNode fileNode,String fsName,String blockId, String newLocation) {
        ReplicaData newReplica = new ReplicaData();
        newReplica.id = blockId;
        newReplica.dsNode = newLocation;

        // 1. 持久化到数据库
        if (!metadataService.saveBlocks(fsName, fileNode.getPath(), Collections.singletonList(newReplica))) {
            log.error("严重错误：持久化新副本位置 {} (块 {}) 失败！逻辑视图与物理视图可能暂时不一致。", newLocation, blockId);
            return;
        }
        // 2. 更新内存视图
        fileNode.getReplicaData().add(newReplica);
        log.info("逻辑视图已更新：为块 {} 添加了新副本位置 {}", blockId, newLocation);
    }

    private void updateLogicalViewForRemovedReplica(FileNode fileNode,String fsName ,String blockId, String locationToRemove) {
        // 1. 持久化到数据库
        if (!metadataService.deleteSingleBlockReplica( fsName,blockId,locationToRemove)) {
            log.error("严重错误：从数据库删除副本位置 {} (块 {}) 失败！逻辑视图与物理视图可能暂时不一致。", locationToRemove, blockId);
            return;
        }
        // 2. 更新内存视图
        fileNode.getReplicaData().removeIf(r -> r.id.equals(blockId) && r.dsNode.equals(locationToRemove));
        log.info("逻辑视图已更新：为块 {} 删除了副本位置 {}", blockId, locationToRemove);
    }
}