package com.ksyun.campus.metaserver.services;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.metaserver.domain.*;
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


        //todo： 启动对DataServer节点的监听
        //watchDataServers();
    }

    /**
     * 按容量加权选择三个节点做副本存储
     * @return 选择的三个节点 格式ip:port
     * @throws Exception zk的异常或objectMapper解析异常
     */
    public List<String> pickThreeDataServers() throws Exception {
        List<DataServerMsg> allServers = new ArrayList<>();
        List<String> childNodes = client.getChildren().forPath(DATA_SERVER_REGISTRY_PATH);
       for(String childNode : childNodes){
           String url = "http://" + childNode + "/update";
           restTemplate.getForObject(url, String.class);
     }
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
        if (root == null || path == null) return null;
        if (path.equals("/")) return root;
        String[] parts = path.split("/");
        INode current = root;
        for (int i = 1; i < parts.length; i++) {
            String name = parts[i];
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
        if (node instanceof FileNode) return ((FileNode) node).toStatInfo();
        if (node instanceof DirectoryNode) return ((DirectoryNode) node).toStatInfo();
        return null;
    }
    public void createFile(String fileSystemName, String path) {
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
    //todo: 写入文件递归更改大小

    //创建文件夹（和createFile实现基本一样）
    public void mkdir(String fileSystemName, String path) {
       // if (!isMaster.get()) return false;
        // 检查命名空间是否存在，不存在则创建
        ensureFileSystemExists(fileSystemName);
        DirectoryNode newNode = new DirectoryNode(path);
        DirectoryNode parent = getParentNode(fileSystemName, path);
        String childName = getChildName(path);
        if (parent.getChildren().containsKey(childName)){
            throw new IllegalArgumentException("操作失败：路径 "+path+" 的父目录 "+parent.getPath()+" 已存在同名文件。");
        }
        if (!metadataService.saveINode(fileSystemName,newNode)) throw new RuntimeException("操作失败：持久化文件失败。");
        parent.getChildren().put(childName, newNode);
        log.info("成功创建目录并持久化: {}", path);
    }
    public void delete(String fileSystemName, String path) {
        //删除文件
        DirectoryNode parent = getParentNode(fileSystemName, path);
        String childName = getChildName(path);
        INode nodeToRemove = parent.getChildren().get(childName);
        if (nodeToRemove == null) {
            log.warn("删除失败：路径 {} 不存在。", path);
            throw new IllegalArgumentException("删除失败：路径 " + path + " 不存在");
        }

        //删除文件夹 递归调用
        while (nodeToRemove instanceof DirectoryNode && !((DirectoryNode) nodeToRemove).getChildren().isEmpty()) {
            for(String child : ((DirectoryNode) nodeToRemove).getChildren().keySet()){
                dfsDelete(fileSystemName, path , child);
            }
        }
        //元数据实现批量删除inode信息和block信息？
        if (!metadataService.deleteNode(fileSystemName,path)) throw new RuntimeException("数据库删除文件失败");
        parent.getChildren().remove(childName);

        log.info("成功删除路径并持久化: {}", path);
    }

    private void dfsDelete(String fileSystemName, String parentDir,String childName) {
        DirectoryNode parent = (DirectoryNode) findNode(fileSystemName, parentDir);
        if(parent == null) throw new IllegalArgumentException("删除失败：路径 " + parentDir + " 不存在");
        INode nodeToRemove = parent.getChildren().get(childName);
        if (nodeToRemove == null) {
            log.warn("删除失败：路径 {} 不存在。", parentDir+"/"+childName);
            throw new IllegalArgumentException("删除失败：路径 " + parentDir+"/"+childName + " 不存在");
        }
        if(nodeToRemove instanceof DirectoryNode){
            Map<String, INode> children = ((DirectoryNode) nodeToRemove).getChildren();
            if(!children.isEmpty()) {
                for (String child : children.keySet()){
                    dfsDelete(fileSystemName, parentDir + "/" + childName, child);
                }
            }
        }
        parent.getChildren().remove(childName);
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
    List<String>masterMetaServer=client.getChildren().forPath(META_SERVER_REGISTRY_PATH+"/master");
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
    public List<ReplicaData> addBlock(String fileSystem, String path) throws Exception {
        INode node = findNode(fileSystem, path);
        if (!(node instanceof FileNode)) {
            log.error("addBlock失败：路径 {} 不是一个文件。", path);
            throw new IllegalArgumentException("addBlock失败：路径 " + path + " 不是一个文件。");
        }
        FileNode fileNode = (FileNode) node;
        List<String> selectedDS = pickThreeDataServers();
        if (selectedDS == null) {
            log.error("addBlock失败：没有可用的dataServer");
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
            replica.path = "/data/" + blockId;//？好像没什么用
            newReplicas.add(replica);
        }
        if (!metadataService.saveBlocks(fileSystem, path, newReplicas)) {
            log.error("addBlock失败：为文件 {} 分配新块时，持久化失败！", path);
            throw new RuntimeException("addBlock失败：为文件分配新块时，持久化失败！");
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
            log.error("commitWrite 失败：路径 {} 不是一个文件。", path);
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
}
