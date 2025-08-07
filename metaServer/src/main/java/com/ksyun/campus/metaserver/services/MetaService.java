package com.ksyun.campus.metaserver.services;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.client.domain.*;
import com.ksyun.campus.metaserver.domain.*;
import com.ksyun.campus.metaserver.util.ZkUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.zookeeper.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * MetaServer的核心服务层。
 * 负责管理文件系统的元数据、监控DataServer状态，并执行所有文件操作的业务逻辑。
 * 这是一个单例的Spring Bean，并且只有在作为Master时才会执行写操作和监控。
 * 它通过 PersistenceService 将所有元数据变更持久化到 SQLite 数据库中。
 */
@Service
@Slf4j
public class MetaService implements Watcher {

    // 注入持久化服务，负责所有数据库操作
    @Autowired
    private PersistenceService persistenceService;
    // 注入ZooKeeper工具类，负责与ZK交互
    @Autowired
    private ZkUtil zkUtil;

    // 用于解析DataServer上报的状态数据
    private final ObjectMapper objectMapper = new ObjectMapper();

    // 内存中的元数据核心：Key为命名空间，Value为该空间的根目录节点。这是系统的“快照缓存”。
    private final Map<String, INode> fileSystemRoots = new ConcurrentHashMap<>();
    // ZK中DataServer注册的父路径
    private static final String DATA_SERVER_PATH = "/minfs/dataservers";
    // ZK中MetaServer选举的父路径
    private static final String META_SERVER_LEADER_PATH = "/minfs/metaservers";
    // 内存中维护的当前所有存活的DataServer列表 (线程安全)
    private final List<DataServerMsg> liveDataServers = Collections.synchronizedList(new ArrayList<>());
    // 标记当前实例是否为Master
    private final AtomicBoolean isMaster = new AtomicBoolean(false);

    /**
     * 服务初始化，由Spring在Bean创建后调用。
     */
    @PostConstruct
    public void init() throws Exception {
        // 尝试从 SQLite 数据库加载元数据以恢复状态
        INode loadedRoot = persistenceService.loadFileSystem();

        if (loadedRoot != null) {
            fileSystemRoots.put("default", loadedRoot);
            log.info("【MetaService】已从持久化存储中恢复元数据。");
        } else {
            // 如果加载失败或数据库为空，创建一个新的文件系统，并持久化根目录
            DirectoryNode root = new DirectoryNode("/");
            fileSystemRoots.put("default", root);
            log.info("【MetaService】已初始化新的空元数据。");
            persistenceService.persistNodeCreation(root);
        }

        // 启动对DataServer节点的监听
        watchDataServers();
    }

    /**
     * Watcher接口的实现，处理来自ZK的通知。
     * 它可以处理两种事件：子节点列表变化（DS上下线）和子节点数据变化（DS状态上报）。
     */
    @Override
    public void process(WatchedEvent event) {
        if (event.getType() == Event.EventType.NodeChildrenChanged) {
            log.info("【DataServer监控】监听到 {} 的子节点列表发生变化，将完全刷新...", event.getPath());
            try {
                updateAndWatchAllDataServers();
            } catch (Exception e) {
                log.error("【DataServer监控】刷新 DataServer 列表时出错", e);
            }
        } else if (event.getType() == Event.EventType.NodeDataChanged) {
            log.info("【DataServer监控】监听到节点 {} 的数据发生变化，将更新其状态...", event.getPath());
            try {
                updateSingleDataServerStatus(event.getPath());
            } catch (Exception e) {
                log.error("【DataServer监控】更新单个 DataServer 状态时出错", e);
            }
        }
    }

    /**
     * 监听ZK中 /minfs/dataservers 路径的入口方法。
     */
    private void watchDataServers() throws Exception {
        ZooKeeper zk = zkUtil.getZooKeeper();
        if (zk.exists(DATA_SERVER_PATH, false) == null) {
            try {
                zk.create(DATA_SERVER_PATH, new byte[0], ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
            } catch (KeeperException.NodeExistsException ignore) {}
        }
        // 首次启动时，获取全量列表并为所有节点设置监听
        updateAndWatchAllDataServers();
    }

    /**
     * 核心监控逻辑：完全刷新DataServer列表，并为每个节点都设置数据变化的监听。
     */
    private void updateAndWatchAllDataServers() throws KeeperException, InterruptedException {
        if (!isMaster.get()) return;

        ZooKeeper zk = zkUtil.getZooKeeper();
        // 1. 获取最新的子节点列表，并重新监听列表本身的变化
        List<String> serverNodeNames = zk.getChildren(DATA_SERVER_PATH, this);

        List<DataServerMsg> currentServers = new ArrayList<>();
        for (String nodeName : serverNodeNames) {
            String nodePath = DATA_SERVER_PATH + "/" + nodeName;
            try {
                // 2. 获取每个节点的数据，并为其单独设置数据内容变化的监听
                byte[] data = zk.getData(nodePath, this, null);
                DataServerMsg dsMsg = parseDataServerMsg(nodeName, data);
                if (dsMsg != null) {
                    currentServers.add(dsMsg);
                }
            } catch (KeeperException.NoNodeException e) {
                log.warn("【DataServer监控】节点 {} 在尝试获取数据时已消失。", nodePath);
            }
        }

        // 3. 原子地更新内存中的列表
        synchronized (liveDataServers) {
            liveDataServers.clear();
            liveDataServers.addAll(currentServers);
        }
        log.info("【DataServer监控】存活的 DataServer 列表已完全刷新并设置监听: {}", liveDataServers);
    }

    /**
     * 当收到某个DataServer节点数据更新的通知时，只更新该节点的信息。
     */
    private void updateSingleDataServerStatus(String nodePath) throws Exception {
        if (!isMaster.get()) return;

        ZooKeeper zk = zkUtil.getZooKeeper();
        // 1. 重新获取该节点的数据，并重新设置数据变化监听
        byte[] data = zk.getData(nodePath, this, null);
        String nodeName = nodePath.substring(DATA_SERVER_PATH.length() + 1);
        DataServerMsg updatedDsMsg = parseDataServerMsg(nodeName, data);
        if (updatedDsMsg == null) return;

        // 2. 在内存列表中手动查找并替换对应的对象
        synchronized(liveDataServers) {
            boolean found = false;
            for (int i = 0; i < liveDataServers.size(); i++) {
                DataServerMsg current = liveDataServers.get(i);
                if (current.getHost().equals(updatedDsMsg.getHost()) && current.getPort() == updatedDsMsg.getPort()) {
                    liveDataServers.set(i, updatedDsMsg);
                    found = true;
                    break;
                }
            }
            if (!found) { // 如果没找到，说明是新加入的节点，直接添加
                liveDataServers.add(updatedDsMsg);
            }
        }
        log.info("【DataServer监控】成功更新了节点 {} 的状态。", nodeName);
    }

    /**
     * 辅助方法，将ZK节点名和数据解析成DataServerMsg对象。
     */
    private DataServerMsg parseDataServerMsg(String nodeName, byte[] data) {
        String[] parts = nodeName.split(":");
        if (parts.length != 2) return null;

        try {
            Map<String, Object> status = objectMapper.readValue(data, new TypeReference<Map<String, Object>>() {});
            DataServerMsg dsMsg = new DataServerMsg();
            dsMsg.setHost(parts[0]);
            dsMsg.setPort(Integer.parseInt(parts[1]));

            long capacityBytes = ((Number) status.getOrDefault("capacity", 0)).longValue();
            long useCapacityBytes = ((Number) status.getOrDefault("useCapacity", 0)).longValue();
            dsMsg.setCapacity((int) (capacityBytes / (1024 * 1024)));
            dsMsg.setUseCapacity((int) (useCapacityBytes / (1024 * 1024)));

            dsMsg.setFileTotal((Integer) status.getOrDefault("fileTotal", 0));
            return dsMsg;
        } catch (Exception e) {
            log.error("解析 DataServer 节点 {} 的数据失败", nodeName, e);
            return null;
        }
    }

    /**
     * 由 RegistService 调用，用于设置当前实例的角色。
     */
    public void setRole(boolean isMasterRole) {
        isMaster.set(isMasterRole);
        if (isMasterRole) {
            log.info("【MetaService】角色变更为：主节点 (Master)");
            try {
                updateAndWatchAllDataServers();
            } catch (Exception e) {
                log.error("成为Master后首次更新DataServer列表失败", e);
            }
        } else {
            log.info("【MetaService】角色变更为：从节点 (Slave)");
            liveDataServers.clear();
        }
    }

    /**
     * 检查当前实例是否为Master。
     */
    public boolean isMaster() {
        return isMaster.get();
    }

    // --- 核心API实现 (已集成持久化) ---

    public boolean createFile(String fileSystem, String path) {
        if (!isMaster.get()) return false;
        FileNode newNode = new FileNode(path);
        boolean success = (boolean) operateOnPath(fileSystem, path, (parent, childName) -> {
            if (parent.getChildren().containsKey(childName)) return false;
            // 先持久化，成功后再更新内存，保证一致性
            if (!persistenceService.persistNodeCreation(newNode)) return false;
            parent.getChildren().put(childName, newNode);
            return true;
        });
        if (success) log.info("成功创建文件并持久化: {}", path);
        else log.warn("创建文件失败: {}", path);
        return success;
    }

    public boolean mkdir(String fileSystem, String path) {
        if (!isMaster.get()) return false;
        DirectoryNode newNode = new DirectoryNode(path);
        boolean success = (boolean) operateOnPath(fileSystem, path, (parent, childName) -> {
            if (parent.getChildren().containsKey(childName)) return false;
            if (!persistenceService.persistNodeCreation(newNode)) return false;
            parent.getChildren().put(childName, newNode);
            return true;
        });
        if (success) log.info("成功创建目录并持久化: {}", path);
        else log.warn("创建目录失败: {}", path);
        return success;
    }

    public boolean delete(String fileSystem, String path) {
        if (!isMaster.get()) return false;
        if ("/".equals(path)) return false;
        boolean success = (boolean) operateOnPath(fileSystem, path, (parent, childName) -> {
            INode nodeToRemove = parent.getChildren().get(childName);
            if (nodeToRemove == null) return false;
            if (nodeToRemove instanceof DirectoryNode && !((DirectoryNode) nodeToRemove).getChildren().isEmpty()) {
                log.warn("删除目录失败：目录 {} 不为空。", path);
                return false;
            }
            if (!persistenceService.persistNodeDeletion(path)) return false;
            parent.getChildren().remove(childName);
            return true;
        });
        if (success) log.info("成功删除路径并持久化: {}", path);
        return success;
    }

    public List<ReplicaData> addBlock(String fileSystem, String path) {
        if (!isMaster.get()) return null;
        INode node = findNode(fileSystem, path);
        if (!(node instanceof FileNode)) {
            log.error("addBlock失败：路径 {} 不是一个文件。", path);
            return null;
        }
        FileNode fileNode = (FileNode) node;
        List<DataServerMsg> selectedDS = pickDataServersForWrite(3);
        if (selectedDS == null) return null;
        String blockId = UUID.randomUUID().toString();
        List<ReplicaData> newReplicas = new ArrayList<>();
        for (DataServerMsg ds : selectedDS) {
            ReplicaData replica = new ReplicaData();
            replica.id = blockId;
            replica.dsNode = ds.getHost() + ":" + ds.getPort();
            replica.path = "/data/" + blockId;
            newReplicas.add(replica);
        }
        if (!persistenceService.persistBlockAddition(path, newReplicas)) {
            log.error("为文件 {} 分配新块时，持久化失败！", path);
            return null;
        }
        fileNode.getReplicaData().addAll(newReplicas);
        fileNode.setMtime(System.currentTimeMillis());

        // 持久化文件mtime的更新
        if (!persistenceService.updateNode(fileNode)) {
            log.error("持久化文件 {} 的 mtime 更新失败！元数据可能不一致。", path);
        }

        log.info("为文件 {} 分配了新块 {} 并已持久化，副本位置: {}", path, blockId, selectedDS);
        return newReplicas;
    }

    /**
     * 当客户端关闭文件输出流时调用此方法。
     * 负责最终确定并持久化文件的最终大小和修改时间。
     */
    public boolean closeFile(String fileSystem, String path, long size) {
        if (!isMaster.get()) return false;
        INode node = findNode(fileSystem, path);
        if (!(node instanceof FileNode)) {
            log.error("closeFile 失败：路径 {} 不是一个文件。", path);
            return false;
        }
        FileNode fileNode = (FileNode) node;
        fileNode.setSize(size);
        fileNode.setMtime(System.currentTimeMillis());

        if (persistenceService.updateNode(fileNode)) {
            log.info("成功关闭文件 {} 并持久化最终大小: {}", path, size);
            return true;
        } else {
            log.error("持久化文件 {} 的最终大小和 mtime 失败！", path);
            return false;
        }
    }

    public StatInfo getStatus(String fileSystem, String path) {
        if (!isMaster.get()) return null;
        INode node = findNode(fileSystem, path);
        if (node instanceof FileNode) return ((FileNode) node).toStatInfo();
        if (node instanceof DirectoryNode) return ((DirectoryNode) node).toStatInfo();
        return null;
    }

    public List<StatInfo> listdir(String fileSystem, String path) {
        if (!isMaster.get()) return Collections.emptyList();
        INode node = findNode(fileSystem, path);
        if (node instanceof DirectoryNode) {
            return ((DirectoryNode) node).getChildren().values().stream()
                    .map(child -> child instanceof FileNode ? ((FileNode) child).toStatInfo() : ((DirectoryNode) child).toStatInfo())
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }

    public ClusterInfo getClusterInfo() {
        if (!isMaster.get()) return null;
        ClusterInfo info = new ClusterInfo();
        info.setDataServer(new ArrayList<>(liveDataServers));

        // 从 ZooKeeper 获取 Master 和 Slave 信息
        try {
            ZooKeeper zk = zkUtil.getZooKeeper();
            List<String> metaNodes = zk.getChildren(META_SERVER_LEADER_PATH, false);
            Collections.sort(metaNodes);
            if (!metaNodes.isEmpty()) {
                String masterNodePath = META_SERVER_LEADER_PATH + "/" + metaNodes.get(0);
                byte[] data = zk.getData(masterNodePath, false, null);
                String[] parts = new String(data).split(":");
                MetaServerMsg masterMsg = new MetaServerMsg();
                masterMsg.setHost(parts[0]);
                masterMsg.setPort(Integer.parseInt(parts[1]));
                info.setMasterMetaServer(masterMsg);
            }
            if (metaNodes.size() > 1) {
                String slaveNodePath = META_SERVER_LEADER_PATH + "/" + metaNodes.get(1);
                byte[] data = zk.getData(slaveNodePath, false, null);
                String[] parts = new String(data).split(":");
                MetaServerMsg slaveMsg = new MetaServerMsg();
                slaveMsg.setHost(parts[0]);
                slaveMsg.setPort(Integer.parseInt(parts[1]));
                info.setSlaveMetaServer(slaveMsg);
            }
        } catch (Exception e) {
            log.error("获取 Master/Slave MetaServer 信息失败", e);
        }

        return info;
    }

    // --- 内部辅助方法 ---

    private INode findNode(String fileSystem, String path) {
        INode root = fileSystemRoots.get(fileSystem);
        if (root == null || path == null) return null;
        if (path.equals("/")) return root;
        String[] parts = path.split("/");
        INode current = root;
        for (int i = 1; i < parts.length; i++) {
            String name = parts[i];
            if (name.isEmpty()) continue;
            if (!(current instanceof DirectoryNode)) return null;
            current = ((DirectoryNode) current).getChildren().get(name);
            if (current == null) return null;
        }
        return current;
    }

    private Object operateOnPath(String fileSystem, String path, PathOperation operation) {
        if (path == null || path.equals("/") || !path.startsWith("/")) return false;
        String parentPath = path.substring(0, path.lastIndexOf('/'));
        String childName = path.substring(path.lastIndexOf('/') + 1);
        if (parentPath.isEmpty()) parentPath = "/";
        INode parentNode = findNode(fileSystem, parentPath);
        if (parentNode instanceof DirectoryNode) {
            return operation.apply((DirectoryNode) parentNode, childName);
        }
        log.warn("操作失败：路径 {} 的父目录 {} 不存在或不是目录。", path, parentPath);
        return false;
    }

    private List<DataServerMsg> pickDataServersForWrite(int numReplicas) {
        synchronized (liveDataServers) {
            if (liveDataServers.size() < numReplicas) {
                log.error("可用DataServer数量 {} 不足，无法满足 {} 副本写入！", liveDataServers.size(), numReplicas);
                return null;
            }
            List<DataServerMsg> candidates = new ArrayList<>(liveDataServers);
            // 智能调度策略：优先选择剩余空间大的节点
            candidates.sort(Comparator.comparingInt((DataServerMsg ds) -> ds.getCapacity() - ds.getUseCapacity()).reversed());
            return candidates.subList(0, numReplicas);
        }
    }

    @FunctionalInterface private interface PathOperation { Object apply(DirectoryNode parent, String childName); }

    // --- 为 FSCK 服务提供的辅助方法 ---

    public INode getFileSystemRoot(String fileSystem) { return fileSystemRoots.get(fileSystem); }
    public List<DataServerMsg> getLiveDataServers() { synchronized(liveDataServers) { return new ArrayList<>(liveDataServers); } }

    public void addReplicaToBlock(String blockId, String newDsNode) {
        if (!isMaster.get()) return;
        INode root = getFileSystemRoot("default");
        String modifiedFilePath = addReplicaRecursive(root, blockId, newDsNode);
        if (modifiedFilePath != null) {
            FileNode fileNode = (FileNode) findNode("default", modifiedFilePath);
            if (fileNode != null) {
                List<ReplicaData> replicasToPersist = new ArrayList<>();
                for(ReplicaData rd : fileNode.getReplicaData()){
                    if(rd.id.equals(blockId) && rd.dsNode.equals(newDsNode)){
                        replicasToPersist.add(rd);
                        break;
                    }
                }
                if(!replicasToPersist.isEmpty()){
                    persistenceService.persistBlockAddition(modifiedFilePath, replicasToPersist);
                }
            }
        }
    }

    private String addReplicaRecursive(INode node, String blockId, String newDsNode) {
        if (node instanceof FileNode) {
            FileNode fileNode = (FileNode) node;
            if (fileNode.getReplicaData().stream().anyMatch(r -> r.id.equals(blockId))) {
                if (fileNode.getReplicaData().stream().noneMatch(r -> r.dsNode.equals(newDsNode) && r.id.equals(blockId))) {
                    ReplicaData newReplica = new ReplicaData();
                    newReplica.id = blockId;
                    newReplica.dsNode = newDsNode;
                    newReplica.path = "/data/" + blockId;
                    fileNode.getReplicaData().add(newReplica);
                    log.info("【元数据更新-FSCK】成功为块 {} 添加新副本位置: {}", blockId, newDsNode);
                    return fileNode.getPath();
                }
            }
        } else if (node instanceof DirectoryNode) {
            for (INode child : ((DirectoryNode) node).getChildren().values()) {
                String result = addReplicaRecursive(child, blockId, newDsNode);
                if (result != null) return result;
            }
        }
        return null;
    }
}