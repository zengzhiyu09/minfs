package com.ksyun.campus.metaserver.services;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.metaserver.domain.DataServerMsg;
import com.ksyun.campus.metaserver.domain.DirectoryNode;
import com.ksyun.campus.metaserver.domain.INode;
import lombok.extern.slf4j.Slf4j;
import org.apache.curator.framework.CuratorFramework;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import javax.annotation.PostConstruct;
import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Slf4j
@Service
public class MetaService {

    @Autowired
    private CuratorFramework client;
    // 注入数据存储根目录，用于计算初始容量
    @Value("${file.storage.root-path:/data/minfs/dataserver}")
    private String rootPath;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final String DATA_SERVER_REGISTRY_PATH = "/minfs/dataservers";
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
    public void init() throws Exception {
        // 尝试从 SQLite 数据库加载元数据以恢复状态
        INode loadedRoot = metadataService.loadFileSystem();

        if (loadedRoot != null) {
            fileSystemRoots.put("default", loadedRoot);//todo：命名空间隔离
            log.info("【MetaService】已从持久化存储中恢复元数据。");
        } else {
            // 如果加载失败或数据库为空，创建一个新的文件系统，并持久化根目录
            DirectoryNode root = new DirectoryNode("/");
            fileSystemRoots.put("default", root);
            log.info("【MetaService】已初始化新的空元数据。");
            metadataService.saveINode(root);
        }

        // 启动对DataServer节点的监听
        //watchDataServers();
    }
    //todo:文件操作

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
    public void mkdir(String fileSystemName,String path) throws Exception {

    }
    public void createFile(String fileSystemName, String filePath) throws Exception {

    }
    public void delete(String fileSystemName, String path) throws Exception {


    }



}
