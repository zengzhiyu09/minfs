package com.ksyun.campus.metaserver.services;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.metaserver.domain.*;
import com.ksyun.campus.metaserver.util.HttpClientUtil;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.curator.framework.CuratorFramework;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import javax.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Slf4j
@Service
public class MetaService {

    @Autowired
    private CuratorFramework client;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final String DATA_SERVER_REGISTRY_PATH = "/minfs/dataservers";
    private static final String META_SERVER_REGISTRY_PATH="/minfs/metaServers";
    private final RestTemplate restTemplate = new RestTemplate();
    // 优化：使用单例Random避免频繁创建实例
    private static final Random RANDOM = new Random();
    @Autowired
    private MetadataService metadataService;
    @Getter
    private final Map<String, INode> fileSystemRoots = new ConcurrentHashMap<>();
    /**
     * 服务初始化，由Spring在Bean创建后调用。
     */
    @PostConstruct
    public void init() {
        // 尝试从 SQLite 数据库加载元数据以恢复状态
        Map<String, INode> loadedRoot = metadataService.loadFileSystem();
        fileSystemRoots.putAll(loadedRoot);
        log.info("【MetaService】已从持久化存储中恢复元数据。");

    }

    /**
     * 按容量加权选择三个节点做副本存储
     * @return 选择的三个节点 格式ip:port
     * @throws Exception zk的异常或objectMapper解析异常
     */
    public List<String> pickThreeDataServers() throws Exception {
        List<DataServerMsg> allServers = new ArrayList<>();
        List<String> childNodes = client.getChildren().forPath(DATA_SERVER_REGISTRY_PATH);
        childNodes = client.getChildren().forPath(DATA_SERVER_REGISTRY_PATH);

        for (String childNode : childNodes) {
            String nodePath = DATA_SERVER_REGISTRY_PATH + "/" + childNode;
            byte[] data = client.getData().forPath(nodePath);
            Map<String, Object> dataMap = objectMapper.readValue(data, new TypeReference<Map<String, Object>>() {});

            DataServerMsg serverInfo = new DataServerMsg();
            serverInfo.setCapacity(((Number) dataMap.get("capacity")).longValue());
            serverInfo.setUseCapacity(((Number) dataMap.get("useCapacity")).longValue());
            serverInfo.setFileTotal(((Number) dataMap.get("fileTotal")).intValue());
            String[] hostAndPort = childNode.split(":");
            serverInfo.setHost(hostAndPort[0]);
            serverInfo.setPort(Integer.parseInt(hostAndPort[1]));

            allServers.add(serverInfo);
        }

        List<DataServerMsg> availableServers = allServers.stream()
                .filter(server -> (server.getCapacity() - server.getUseCapacity()) > 0)
                .collect(Collectors.toList());

        if (availableServers.size() < 3) {
            throw new IllegalStateException("可用的DataServer实例不足3个，当前可用: " + availableServers.size());
        }

        List<String> selected = new ArrayList<>(3);
        List<DataServerMsg> candidates = new ArrayList<>(availableServers);

        for (int i = 0; i < 3; i++) {
            long totalWeight = candidates.stream()
                    .mapToLong(server -> server.getCapacity() - server.getUseCapacity())
                    .sum();

            if (totalWeight <= 0) {
                throw new IllegalStateException("候选DataServer的总剩余容量为0，无法选择节点");
            }

            // 关键修复：Java 8中生成[0, totalWeight)范围的随机数
            long random;
            if (totalWeight <= Integer.MAX_VALUE) {
                // 当总权重较小时，使用int范围的随机数转换
                random = RANDOM.nextInt((int) totalWeight);
            } else {
                // 当总权重大于Integer.MAX_VALUE时，使用double缩放
                random = (long) (RANDOM.nextDouble() * totalWeight);
            }

            long cumulativeWeight = 0;
            DataServerMsg chosen = null;
            for (DataServerMsg server : candidates) {
                long remaining = server.getCapacity() - server.getUseCapacity();
                cumulativeWeight += remaining;
                if (cumulativeWeight > random) {
                    chosen = server;
                    break;
                }
            }

            String ipPort = chosen.getHost() + ":" + chosen.getPort();
            selected.add(ipPort);
            candidates.remove(chosen);

            log.info("第{}个选中的DataServer节点: {}，剩余容量: {}字节",
                    i + 1, ipPort, (chosen.getCapacity() - chosen.getUseCapacity()));
        }

        return selected;
    }
    private DirectoryNode getParentNode(String fileSystem, String path){
        String parentPath = path.substring(0, path.lastIndexOf('/'));
        if(parentPath.isEmpty()) parentPath = "/";
        INode parentNode = findNode(fileSystem, parentPath);
        if(parentNode instanceof DirectoryNode){
            return (DirectoryNode) parentNode;
        }
        log.warn("操作失败：路径 {} 的父目录 {} 不存在或不是目录。", path, parentPath);
        throw new IllegalArgumentException("操作失败：路径 " + path + " 的父目录不存在或不是目录。");
    }
    private String getChildName(String path){
        return path.substring(path.lastIndexOf('/') + 1);
    }
    private INode findNode(String fileSystemName, String path) {
        INode root = fileSystemRoots.get(fileSystemName);
        log.info("fileSystemName:{}, path:{}", fileSystemName, path);
        log.info("fileSystemRoots:{}", fileSystemRoots);
        log.info("root:{}", root.toString());
        if (root == null || path == null) return null;
        if (path.equals("/")) return root;
        String[] parts = path.split("/");
        INode current = root;
        for (String name : parts) {
            if (name.isEmpty()) continue;
            if (!(current instanceof DirectoryNode)) return null;
            current = ((DirectoryNode) current).getChildren().get(name);//父目录换到子目录
            if (current == null) return null;
        }
        return current;
    }
    /**
     * 确保命名空间存在，如果不存在则创建
     * @param fileSystemName 命名空间名称
     */
    private void ensureFileSystemExists(String fileSystemName) {
        // 检查内存中是否存在该命名空间
        if (!fileSystemRoots.containsKey(fileSystemName)) {
            // 检查数据库中是否存在该命名空间
            if (!metadataService.existsFileSystem(fileSystemName)) {
                // 创建新的命名空间
                if (!metadataService.createFileSystem(fileSystemName)) {
                    throw new RuntimeException("创建命名空间失败: " + fileSystemName);
                }
            }

            // 在内存中创建该命名空间的根目录
            DirectoryNode root = new DirectoryNode("/");
            fileSystemRoots.put(fileSystemName, root);
            log.info("已创建新的命名空间: {}", fileSystemName);
        }
    }

    //---核心功能 对应controller的操作
    public StatInfo getStatus(String fileSystemName, String path) {
        INode node = findNode(fileSystemName, path);
        if (node != null) {
            log.info("nodeInfo{}", ((FileNode) node).toStatInfo());
        }
        if (node instanceof FileNode) return ((FileNode) node).toStatInfo();
        if (node instanceof DirectoryNode) return ((DirectoryNode) node).toStatInfo();
        return null;
    }
    public synchronized void createFile(String fileSystemName, String path) {
        // 检查命名空间是否存在，不存在则创建
        ensureFileSystemExists(fileSystemName);
        FileNode newNode = new FileNode(path);

        DirectoryNode parent = getParentNode(fileSystemName, path);
        String childName = getChildName(path);
        if (parent.getChildren().containsKey(childName)){
            throw new IllegalArgumentException("操作失败：路径 "+path+" 的父目录 "+parent.getPath()+" 已存在同名文件。");
        }
        // 先持久化，成功后再更新内存，保证一致性
        if (!metadataService.saveINode(fileSystemName,newNode)) throw new RuntimeException("操作失败：持久化文件失败。");
        parent.getChildren().put(childName, newNode);
        log.info("成功创建文件并持久化: {}", path);
    }

    //创建文件夹（和createFile实现基本一样）
    public synchronized void mkdir(String fileSystemName, String path) {
        // 检查命名空间是否存在，不存在则创建
        ensureFileSystemExists(fileSystemName);
        DirectoryNode newNode = new DirectoryNode(path);
        DirectoryNode parent = getParentNode(fileSystemName, path);
        String childName = getChildName(path);
        if (parent.getChildren().containsKey(childName)){
            throw new IllegalArgumentException("操作失败：路径 "+path+" 的父目录 "+parent.getPath()+" 已存在同名文件。");
        }
        if (!metadataService.saveINode(fileSystemName,newNode)) throw new RuntimeException("操作失败：持久化目录失败。");
        parent.getChildren().put(childName, newNode);
        log.info("成功创建目录并持久化: {}", path);
    }
    public synchronized void delete(String fileSystemName, String path) {
        //删除文件
        DirectoryNode parent = getParentNode(fileSystemName, path);
        String childName = getChildName(path);
        INode nodeToRemove = parent.getChildren().get(childName);
        log.info("开始删除文件: {},{}",fileSystemName, path);
        if (nodeToRemove == null) {
            throw new IllegalArgumentException("删除失败：路径 " + path + " 不存在");
        }
        // 如果是文件节点，需要先删除DataServer上的数据块
        if (nodeToRemove instanceof FileNode) {
            FileNode fileNode = (FileNode) nodeToRemove;
            deleteDataBlocks(fileSystemName, fileNode);
        }

        //删除文件夹 递归调用
        if (nodeToRemove instanceof DirectoryNode) {
            dfsDelete(fileSystemName,(DirectoryNode)nodeToRemove);
        }
        //元数据实现批量删除inode信息和block信息
        if (!metadataService.deleteNode(fileSystemName,path)) throw new RuntimeException("数据库删除文件失败");
        parent.getChildren().remove(childName);

        log.info("成功删除路径并持久化: {}", path);
    }

    private synchronized void dfsDelete(String fileSystemName, DirectoryNode dirNode) {
        // 创建子节点名称列表副本，避免在遍历时修改集合
        List<String> childNames = new ArrayList<>(dirNode.getChildren().keySet());

        // 先递归删除所有子节点
        for (String childName : childNames) {
            INode childNode = dirNode.getChildren().get(childName);

            if (childNode instanceof DirectoryNode) {
                // 递归删除子目录
                dfsDelete(fileSystemName,(DirectoryNode) childNode);
            }
            // 如果是文件节点，需要先删除DataServer上的数据块
            if (childNode instanceof FileNode) {
                FileNode fileNode = (FileNode) childNode;
                deleteDataBlocks(fileSystemName, fileNode);
            }
            // 从当前目录的子节点映射中移除该子节点
            dirNode.getChildren().remove(childName);
        }
    }
    /**
     * 删除文件在各个DataServer上的数据块
     * @param fileSystemName 文件系统名称
     * @param fileNode 文件节点
     */
    private synchronized void deleteDataBlocks(String fileSystemName, FileNode fileNode) {
        List<ReplicaData> replicas = fileNode.getReplicaData();
        if (replicas == null || replicas.isEmpty()) {
            log.info("文件 {} 没有数据块需要删除", fileNode.getPath());
            return;
        }

        // 按dsNode分组，将发送到同一DataServer的所有blockId收集在一起
        Map<String, List<String>> dsNodeToBlockIds = replicas.stream()
                .collect(Collectors.groupingBy(
                        replica -> replica.dsNode,
                        Collectors.mapping(replica -> replica.id, Collectors.toList())
                ));

        log.info("文件代码块"+dsNodeToBlockIds.toString());
        // 向每个DataServer发送批量删除请求
        for (Map.Entry<String, List<String>> entry : dsNodeToBlockIds.entrySet()) {
            String dsNode = entry.getKey();
            List<String> blockIds = entry.getValue();

            try {
                // 构造批量删除URL
                String deleteUrl = String.format("http://%s/deleteBatch", dsNode);


                // 序列化blockIds为JSON
                String jsonBody = objectMapper.writeValueAsString(blockIds);

                Map<String, String> headers = new HashMap<>();
                headers.put("fileSystemName", fileSystemName);
                log.info("开始删除");
                // 发送GET请求执行批量删除操作
                String response = HttpClientUtil.doPostWithJson(deleteUrl,headers,jsonBody);

                if (response != null) {
                    log.info("成功在DataServer {} 上批量删除 {} 个块", dsNode, blockIds.size());
                } else {
                    log.warn("在DataServer {} 上批量删除 {} 个块失败", dsNode, blockIds.size());
                }
            } catch (Exception e) {
                log.error("在DataServer {} 上批量删除 {} 个块时发生异常", dsNode, blockIds.size(), e);
                // 不抛出异常，继续处理其他DataServer
            }
        }
    }
    public List<StatInfo> listdir(String fileSystemName, String path) {
        INode node = findNode(fileSystemName, path);
        if (node instanceof DirectoryNode) {
            return ((DirectoryNode) node).getChildren().values().stream()
                    .map(child -> child instanceof FileNode ? ((FileNode) child).toStatInfo() : ((DirectoryNode) child).toStatInfo())
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }

    public ClusterInfo getClusterInfo() throws Exception {
    List<String>dataServers = client.getChildren().forPath(DATA_SERVER_REGISTRY_PATH);
    List<DataServerMsg>dataServerMsgList=new ArrayList<>();
    for(String dataServer:dataServers){

        byte[] bytes=client.getData().forPath(DATA_SERVER_REGISTRY_PATH+"/"+dataServer);
        DataServerMsg dataServerMsg=objectMapper.readValue(bytes,DataServerMsg.class);
        String []ip=dataServer.split(":");
        dataServerMsg.setHost(ip[0]);
        dataServerMsg.setPort(Integer.parseInt(ip[1]));
        dataServerMsgList.add(dataServerMsg);
    }
    List<String>slaveServers = client.getChildren().forPath(META_SERVER_REGISTRY_PATH);
    List<String>masterMetaServer=client.getChildren().forPath("/minfs/master");
    String master=masterMetaServer.get(0);
    String masterAddress[]=master.split(":");
    MetaServerMsg masterMetaServerMsg = new MetaServerMsg();
    masterMetaServerMsg.setHost(masterAddress[0]);
    masterMetaServerMsg.setPort(Integer.parseInt(masterAddress[1]));
    List<MetaServerMsg>metaServerMsgList=slaveServers.stream().filter(server -> !server.equals(master)).
            filter(server -> !server.equals("master")).map(s -> {
                MetaServerMsg metaServerMsg = new MetaServerMsg();
                String ip[]=s.split(":");
                metaServerMsg.setHost(ip[0]);
                metaServerMsg.setPort(Integer.parseInt(ip[1]));
                return metaServerMsg;
            }).collect(Collectors.toList());

    ClusterInfo clusterInfo = new ClusterInfo();
    clusterInfo.setDataServer(dataServerMsgList);
    clusterInfo.setSlaveMetaServer(metaServerMsgList);
    clusterInfo.setMasterMetaServer(masterMetaServerMsg);
    return clusterInfo;
    }
    public synchronized List<ReplicaData> addBlock(String fileSystem, String path) throws Exception {
        INode node = findNode(fileSystem, path);
        if (!(node instanceof FileNode)) {
            throw new IllegalArgumentException("addBlock失败：路径 " + path + " 不是一个文件。");
        }
        FileNode fileNode = (FileNode) node;
        List<String> selectedDS = pickThreeDataServers();
        if (selectedDS == null) {
            throw new RuntimeException("addBlock失败：没有可用的dataServer");
        }

        // 生成基于文件UUID和序列号的blockId 对于同一个文件UUID相同
        String fileUUID = getFileUUID(fileSystem, path);
        //获取当前文件以及拥有的副本总数，每个块有3个副本（除以3）,序号从1开始（加1）
        int blockSequence = fileNode.getReplicaData().size() / 3 + 1; // 每个块有3个副本
        String blockId = String.format("%s-%05d", fileUUID, blockSequence);//格式：f47ac10b-58cc-4372-a567-0e02b2c3d479-00001

        //添加3个副本节点的信息
        List<ReplicaData> newReplicas = new ArrayList<>();
        for (String dsAddress : selectedDS) {
            ReplicaData replica = new ReplicaData();
            replica.id = blockId;
            replica.dsNode = dsAddress;
            replica.path = path;//？好像没什么用
            newReplicas.add(replica);
        }
        if (!metadataService.saveBlocks(fileSystem, path, newReplicas)) {
            throw new RuntimeException("addBlock失败：为文件"+path+"分配新块时，持久化失败！");
        }
        fileNode.getReplicaData().addAll(newReplicas);
        fileNode.setMtime(System.currentTimeMillis());
        fileNode.setFileUUID(fileUUID);

        // 持久化文件mtime的更新
        if (!metadataService.updateNode(fileSystem,fileNode)) {
            log.error("持久化文件 {} 更新失败！元数据可能不一致。", path);
        }

        log.info("为文件 {} 分配了新块 {} 并已持久化，副本位置: {}", path, blockId, selectedDS);
        return newReplicas;
    }

    // 辅助方法：获取文件的唯一UUID，如果不存在则创建
    private String getFileUUID(String fileSystem, String path) {
        INode node = findNode(fileSystem, path);
        if (!(node instanceof FileNode)) {
            throw new IllegalArgumentException("路径不是文件: " + path);
        }

        FileNode fileNode = (FileNode) node;
        if (fileNode.getFileUUID() == null || fileNode.getFileUUID().isEmpty()) {
            // 为文件生成唯一UUID
            String fileUUID = UUID.randomUUID().toString();
            fileNode.setFileUUID(fileUUID);
        }
        return fileNode.getFileUUID();
    }

    public void commitWrite(String fileSystem, String path, long size) {
        INode node = findNode(fileSystem, path);
        if (!(node instanceof FileNode)) {
            throw new IllegalArgumentException("commitWrite 失败：路径 " + path + " 不是一个文件。");
        }
        FileNode fileNode = (FileNode) node;
        fileNode.setSize(size);
        fileNode.setMtime(System.currentTimeMillis());

        if (metadataService.updateNode(fileSystem,fileNode)) {
            log.info("成功关闭文件 {} 并持久化最终大小: {}", path, size);
        } else {
            log.error("commitWrite：持久化文件 {} 失败！", path);
            throw new RuntimeException("commitWrite：持久化文件 " + path + "失败！");
        }
    }
    public Map<String, List<String>> getCopiesInfo() throws Exception {
        List<DataServerMsg>dataServerMsgList=getClusterInfo().getDataServer();
        Map<String, List<String>>map=new HashMap<>();
        for (DataServerMsg dataServerMsg:dataServerMsgList) {
            String ip=dataServerMsg.getHost()+":"+dataServerMsg.getPort();
            for(String block:dataServerMsg.getBlocks()){
                List<String>list=map.getOrDefault(block,new ArrayList<>());
                if(!list.contains(ip)){
                    list.add(ip);
                }
                map.put(block,list);
            }
        }
        return map;
    }

    /**
     * 从 fileSystemRoots (逻辑视图) 构建出 Block -> Locations 的映射
     */
    public Map<String, Set<String>> buildLogicalBlockView(Map<String, INode> roots) {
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

    public void collectFilesRecursively(INode node, List<FileNode> fileList) {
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
    public FileNodeContext findFileNodeForBlock(String blockId) {
        // 为了效率，我们可以先构建一个所有文件的列表
        List<FileNode> allFiles = new ArrayList<>();
        for (INode rootNode : this.fileSystemRoots.values()) {
            collectFilesRecursively(rootNode, allFiles);
        }

        for (FileNode file : allFiles) {
            for (ReplicaData replica : file.getReplicaData()) {
                if (replica.id.equals(blockId)) {
                    String fsName = getFileSystemNameForNode(file);
                    return new FileNodeContext(file, fsName);
                }
            }
        }
        return null;
    }

    public String getFileSystemNameForNode(INode targetNode) {
        for (Map.Entry<String, INode> entry : this.fileSystemRoots.entrySet()) {
            if (isDescendant(entry.getValue(), targetNode)) {
                return entry.getKey();
            }
        }
        return "default"; // 备用名称
    }

    public boolean isDescendant(INode parent, INode potentialChild) {
        if (parent == potentialChild) return true;
        if (parent instanceof DirectoryNode) {
            for (INode child : ((DirectoryNode) parent).getChildren().values()) {
                if (isDescendant(child, potentialChild)) return true;
            }
        }
        return false;
    }

    /**
     * [Fsck专用] 选择指定数量的目标DataServer用于副本恢复。
     * 同样采用基于剩余容量的【加权随机选择】策略，并增加了排除已有节点的功能。
     * @param replicasToCreate  需要选择的目标节点数量。
     * @param existingLocations 已有副本的数据节点地址列表，这些节点将被排除在候选之外。
     * @return 选出的目标数据节点地址列表，格式为 "ip:port"。返回的列表大小可能小于 replicasToCreate。
     * @throws Exception 如果从ZooKeeper获取信息失败或发生解析错误。
     */
    public List<String> selectTargetDataServers(int replicasToCreate, List<String> existingLocations) throws Exception {
        if (replicasToCreate <= 0) {
            return Collections.emptyList();
        }
        List<DataServerMsg> allServers = new ArrayList<>();
        List<String> childNodes = client.getChildren().forPath(DATA_SERVER_REGISTRY_PATH);
        for (String childNode : childNodes) {
            String nodePath = DATA_SERVER_REGISTRY_PATH + "/" + childNode;
            byte[] data = client.getData().forPath(nodePath);
            Map<String, Object> dataMap = objectMapper.readValue(data, new TypeReference<Map<String, Object>>() {});
            DataServerMsg serverInfo = new DataServerMsg();
            serverInfo.setCapacity(((Number) dataMap.get("capacity")).longValue());
            serverInfo.setUseCapacity(((Number) dataMap.get("useCapacity")).longValue());
            serverInfo.setFileTotal(((Number) dataMap.get("fileTotal")).intValue());
            String[] hostAndPort = childNode.split(":");
            serverInfo.setHost(hostAndPort[0]);
            serverInfo.setPort(Integer.parseInt(hostAndPort[1]));
            allServers.add(serverInfo);
        }
        Set<String> excludeSet = new HashSet<>(existingLocations);
        List<DataServerMsg> candidates = allServers.stream()
                .filter(server -> (server.getCapacity() - server.getUseCapacity()) > 0)
                .filter(server -> !excludeSet.contains(server.getHost() + ":" + server.getPort()))
                .collect(Collectors.toList());
        if (candidates.size() < replicasToCreate) {
            log.warn("可用的新DataServer实例不足{}个，当前可用: {}。将返回所有可用的节点。", replicasToCreate, candidates.size());
            return candidates.stream()
                    .map(s -> s.getHost() + ":" + s.getPort())
                    .collect(Collectors.toList());
        }
        List<String> selected = new ArrayList<>(replicasToCreate);
        // 创建一个可修改的副本进行选择
        List<DataServerMsg> selectionPool = new ArrayList<>(candidates);
        for (int i = 0; i < replicasToCreate; i++) {
            // 检查选择池是否为空，防止在选择过程中池子被耗尽
            if (selectionPool.isEmpty()) {
                log.warn("候选池已耗尽，无法选满 {} 个节点。", replicasToCreate);
                break;
            }

            long totalWeight = selectionPool.stream()
                    .mapToLong(server -> server.getCapacity() - server.getUseCapacity())
                    .sum();
            if (totalWeight <= 0) {
                log.warn("候选池的总剩余容量为0，无法继续选择。");
                break;
            }

            // (与 pickThreeDataServers 完全相同的随机数生成逻辑)
            long random;
            if (totalWeight <= Integer.MAX_VALUE) {
                random = RANDOM.nextInt((int) totalWeight);
            } else {
                random = (long) (RANDOM.nextDouble() * totalWeight);
            }
            long cumulativeWeight = 0;
            DataServerMsg chosen = null;
            for (DataServerMsg server : selectionPool) {
                long remaining = server.getCapacity() - server.getUseCapacity();
                cumulativeWeight += remaining;
                if (cumulativeWeight > random) {
                    chosen = server;
                    break;
                }
            }
            // 兜底逻辑：在 pickThreeDataServers 中，如果 chosen 为 null 会抛出 NullPointerException
            // 这里我们做得更健壮一些
            if (chosen == null && !selectionPool.isEmpty()) {
                chosen = selectionPool.get(selectionPool.size() - 1);
            }

            if (chosen != null) {
                String ipPort = chosen.getHost() + ":" + chosen.getPort();
                selected.add(ipPort);
                selectionPool.remove(chosen); // 从选择池中移除，确保不会被重复选中

                log.info("为副本恢复选中的DataServer节点: {}，剩余容量: {}字节",
                        ipPort, (chosen.getCapacity() - chosen.getUseCapacity()));
            }
        }

        return selected;
    }


    public void updateLogicalViewForNewReplica(FileNode fileNode,String fsName,String blockId, String newLocation) {
        ReplicaData newReplica = new ReplicaData();
        newReplica.id = blockId;
        newReplica.dsNode = newLocation;
        newReplica.path = fileNode.getPath();
        // 1. 持久化到数据库
        if (!metadataService.saveBlocks(fsName, fileNode.getPath(), Collections.singletonList(newReplica))) {
            log.error("严重错误：持久化新副本位置 {} (块 {}) 失败！逻辑视图与物理视图可能暂时不一致。", newLocation, blockId);
            return;
        }
        // 2. 更新内存视图
        fileNode.getReplicaData().add(newReplica);
        log.info("新副本数据：{}", newReplica);
        log.info("逻辑视图已更新：为块 {} 添加了新副本位置 {}", blockId, newLocation);
    }

    public void updateLogicalViewForRemovedReplica(FileNode fileNode,String fsName ,String blockId, String locationToRemove) {
        // 1. 持久化到数据库
        if (!metadataService.deleteSingleBlockReplica( fsName,blockId,locationToRemove)) {
            log.error("严重错误：从数据库删除副本位置 {} (块 {}) 失败！逻辑视图与物理视图可能暂时不一致。", locationToRemove, blockId);
            return;
        }
        // 2. 更新内存视图
        fileNode.getReplicaData().removeIf(r -> r.id.equals(blockId) && r.dsNode.equals(locationToRemove));
        log.info("逻辑视图已更新：为块 {} 删除了副本位置 {}", blockId, locationToRemove);
    }


    /**
     * 从元数据中移除一个副本位置。
     * 它现在直接接收 FileNode 对象和 fsName，职责更纯粹：执行更新。
     *
     * @param fileNode         要修改的内存中的文件节点对象引用
     * @param fsName           该文件所属的文件系统名
     * @param blockId          块ID
     * @param locationToRemove 要移除的副本位置 "ip:port"
     */
    public synchronized void removeBlockReplicaLocation(FileNode fileNode, String fsName, String blockId, String locationToRemove) {
        if (fileNode == null || fsName == null) {
            log.error("removeBlockReplicaLocation 调用参数错误，fileNode 或 fsName 为 null。");
            return;
        }

        // 步骤 1: 检查副本是否真的存在于内存中，以实现幂等性。
        boolean wasPresentInMemory = fileNode.getReplicaData().stream()
                .anyMatch(r -> r.id.equals(blockId) && r.dsNode.equals(locationToRemove));

        if (!wasPresentInMemory) {
            log.trace("副本 {}@{} 在内存元数据中本就不存在，无需移除。", blockId, locationToRemove);
            return;
        }

        // 步骤 2: 【持久化优先】先更新数据库。
        if (!metadataService.deleteSingleBlockReplica(fsName, blockId, locationToRemove)) {
            log.error("严重错误：从数据库删除副本位置 {} (块 {}) 失败！", locationToRemove, blockId);
            return;
        }

        // 步骤 3: 【更新内存】持久化成功后，再安全地更新内存视图。
        boolean removedFromMemory = fileNode.getReplicaData().removeIf(r -> r.id.equals(blockId) && r.dsNode.equals(locationToRemove));
        if (removedFromMemory) {
            log.info("逻辑视图（内存和数据库）已更新：为块 {} 删除了副本位置 {}", blockId, locationToRemove);
        }

    }
}
