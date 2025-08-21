package com.ksyun.campus.metaserver.services;

import com.ksyun.campus.metaserver.domain.DirectoryNode;
import com.ksyun.campus.metaserver.domain.FileNode;
import com.ksyun.campus.metaserver.domain.INode;
import com.ksyun.campus.metaserver.domain.ReplicaData;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 测试方法 引入web环境
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SQLiteTest {
    @Autowired
    private MetadataService metadataService;
    @Test
    void testSaveNode(){//只写入数据库不写入map
        String fileSystemName = "default";
        boolean b = metadataService.saveINode(fileSystemName,new FileNode("/test"));
        assertTrue(b);
        boolean b2 = metadataService.saveINode(fileSystemName,new DirectoryNode("/dir"));
        boolean b1 = metadataService.saveINode(fileSystemName,new DirectoryNode("/dir/subdir1"));
        metadataService.saveINode(fileSystemName,new FileNode("/dir/subdir1/test.txt"));
        assertTrue(b2&&b1);

    }
    @Test
    void testLoadNode(){//把数据库的数据加载到map中
        Map<String, INode> mp = metadataService.loadFileSystem();
        DirectoryNode directoryNode = (DirectoryNode) mp.get("default");
        assertNotNull(directoryNode);//返回的一直是根节点"/"
        System.out.println(directoryNode.toStatInfo().toString());
    }

    /**
     * 模拟写入数据更新inode
     */
    @Test
    void testUpdateNode(){
        Map<String, INode> mp = metadataService.loadFileSystem();
        DirectoryNode directoryNode = (DirectoryNode) mp.get("default");
        DirectoryNode dir1 = (DirectoryNode) directoryNode.getChildren().get("dir");//childname不带斜杠
        DirectoryNode dir2 = (DirectoryNode) dir1.getChildren().get("subdir1");
        FileNode file = (FileNode) dir2.getChildren().get("test.txt");
        file.setSize(100L);
        file.setMtime(System.currentTimeMillis());//是否应该放在update中？
        file.setFileUUID("1234567890");
        boolean b = metadataService.updateNode("default",file);
        assertTrue(b);
    }
    @Test
    void testAddBlocks(){
        List<ReplicaData> list = new ArrayList<>();
        list.add(new ReplicaData("0","10.0.0.1:8080","/dir/subdir1/test.txt"));//ds-node是ip+端口号吧
        list.add(new ReplicaData("1","10.0.0.2:8081","/dir/subdir1/test.txt"));
        list.add(new ReplicaData("2","10.0.0.3:8082","/dir/subdir1/test.txt"));
        boolean b = metadataService.saveBlocks("default","/dir/subdir1/test.txt", list);
        assertTrue(b);
    }

    @Test
    void testDeleteNode(){
        boolean b = metadataService.deleteNode("default","/dir");
        assertTrue(b);
    }

}