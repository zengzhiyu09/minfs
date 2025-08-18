package com.ksyun.campus.metaserver.services;

import com.ksyun.campus.metaserver.domain.*;
import com.ksyun.campus.metaserver.entity.Block;
import com.ksyun.campus.metaserver.entity.Inode;
import com.ksyun.campus.metaserver.mapper.BlockMapper;
import com.ksyun.campus.metaserver.mapper.FileSystemMapper;
import com.ksyun.campus.metaserver.mapper.InodeMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 元数据存储
 */
@Service
@Slf4j
public class MetadataService {
    @Autowired
    private InodeMapper inodeMapper;

    @Autowired
    private BlockMapper blockMapper;

    @Autowired
    private FileSystemMapper fileSystemMapper;
    private final String DEFAULT_FILE_SYSTEM = "default";

    /**
     * 在 MetaService 启动时，从 SQLite 加载整个文件系统元数据到内存中。
     * 假设数据库中存有 /dir1 /dir1/dir2
     * 那么在map中的根节点“/" 的children列表存有dir1，dir1的children列表存有dir2
     * @return 恢复的根目录节点列表：命名空间-对应的根目录
     */
    public synchronized Map<String,INode> loadFileSystem() {
        List<String> list = fileSystemMapper.findAll();
        log.info(list.toString());
        Map<String, INode> res = new HashMap<>();
        if(list.isEmpty()){
            // 文件系统为空，创建一个新的文件系统，并持久化根目录
            DirectoryNode root = new DirectoryNode("/");
            res.put(DEFAULT_FILE_SYSTEM, root);
            fileSystemMapper.insert(DEFAULT_FILE_SYSTEM);

            Inode rootInode = new Inode();
            rootInode.setFileSystem(DEFAULT_FILE_SYSTEM);
            rootInode.setPath(root.getPath());
            rootInode.setType(FileType.Directory);
            rootInode.setSize(0L);
            rootInode.setMtime(System.currentTimeMillis());
            inodeMapper.insert(rootInode);
            log.info("【MetaService】已初始化新的空元数据。");
            return res;
        }
        for (String fileSystemName: list) {
            Map<String, INode> pathMap = new HashMap<>(); //用于存储路径和对应目录节点的哈希表
            DirectoryNode root = new DirectoryNode("/");
            pathMap.put("/", root);
            try {
                // 1. 先从 inodes 表加载所有文件和目录节点 放入pathMap
                List<Inode> inodes = inodeMapper.findAllOrderedByPathLength(fileSystemName);
                if(inodes.isEmpty()){//命名空间暂无文件 创建根目录
                    res.put(fileSystemName, root);
                    continue;
                }
                // 按路径长度排序，可以确保在遍历子节点时，其父节点一定已经被遍历过
                for (Inode inode : inodes) {
                    String path = inode.getPath();
                    if (path.equals("/")) continue;

                    String parentPath = path.substring(0, path.lastIndexOf('/'));
                    if (parentPath.isEmpty()) parentPath = "/";
                    String childName = path.substring(path.lastIndexOf('/') + 1);

                    DirectoryNode parentNode = (DirectoryNode) pathMap.get(parentPath);
                    if (parentNode == null) {
                        log.error("【持久化-加载】数据不一致：找不到路径 {} 的父节点 {}", path, parentPath);
                        continue;
                    }

                    INode childNode;
                    if (FileType.File == FileType.get(inode.getType())) {
                        FileNode fileNode = new FileNode(path);
                        fileNode.setSize(inode.getSize() != null ? inode.getSize() : 0L);
                        fileNode.setMtime(inode.getMtime() != null ? inode.getMtime() : 0L);
                        fileNode.setFileUUID(inode.getFileUUID());
                        childNode = fileNode;
                    } else {
                        childNode = new DirectoryNode(path);
                    }

                    parentNode.getChildren().put(childName, childNode);
                    pathMap.put(path, childNode);
                }

                // 2. 再从 blocks 表加载所有数据块副本信息
                List<Block> blocks = blockMapper.findAll(fileSystemName);
                log.info(blocks.toString());
                for (Block block : blocks) {
                    String filePath = block.getFilePath();
                    FileNode fileNode = (FileNode) pathMap.get(filePath);
                    if (fileNode != null) {
                        ReplicaData replica = new ReplicaData();
                        replica.id = block.getBlockId();
                        replica.dsNode = block.getDsNode();
                        replica.path = filePath;
                        fileNode.getReplicaData().add(replica);
                    }
                }

                log.info("【持久化服务】从 SQLite 数据库恢复文件系统元数据完成。");
                res.put(fileSystemName, root);
                log.info(res.toString());
            } catch (Exception e) {
                e.printStackTrace();
                log.error("【持久化-加载】从数据库加载数据失败", e);
                return null;
            }
        }
        return res;
    }

    /**
     * 将一个新创建的节点（文件或目录）信息持久化到数据库。
     * @param node 要持久化的节点对象
     * @return 持久化成功返回 true，否则返回 false
     */
    @Transactional
    public synchronized boolean saveINode(String fileSystemName,INode node) {
        try {
            Inode inode = new Inode();
            inode.setPath(node.getPath());

            if (node instanceof FileNode) {
                FileNode fileNode = (FileNode) node;
                inode.setType(FileType.File);
                inode.setSize(fileNode.getSize());
                inode.setMtime(fileNode.getMtime());
                inode.setFileSystem(fileSystemName);
            } else {
                inode.setType(FileType.Directory);
                inode.setSize(0L);
                inode.setMtime(System.currentTimeMillis());
                inode.setFileSystem(fileSystemName);
            }

            int result = inodeMapper.insert(inode);
            return result > 0;
        } catch (Exception e) {
            log.error("【持久化-创建】持久化节点 {} 失败", node.getPath(), e);
            return false;
        }
    }
    /**
     * 将一个新数据块的所有副本信息批量持久化到数据库。
     * @param filePath 该块所属的文件的路径
     * @param replicas 新块的所有副本信息列表
     * @return 操作成功返回 true，否则返回 false
     */
    @Transactional
    public synchronized boolean saveBlocks(String fileSystemName,String filePath, List<ReplicaData> replicas) {
        try {
            List<Block> blocks = new ArrayList<>();
            for (ReplicaData replica : replicas) {
                Block block = new Block();
                block.setBlockId(replica.id);
                block.setFilePath(filePath);
                block.setDsNode(replica.dsNode);
                block.setFileSystem(fileSystemName);
                blocks.add(block);
            }

            int result = blockMapper.batchInsert(blocks);
            return result > 0;
        } catch (Exception e) {
            log.error("【持久化-加块】持久化块信息 for file {} 失败", filePath, e);
            return false;
        }
    }
    /**
     * 从数据库中删除一个节点及其所有关联的数据块信息。
     * @param path 要删除的节点的路径
     * @return 操作成功返回 true，否则返回 false
     */
    @Transactional
    public synchronized boolean deleteNode(String fileSystemName,String path) {
        try {
            String pathPattern = path + "/%";

            // 删除块信息
            blockMapper.deleteByFilePath(path, pathPattern,fileSystemName);

            // 删除 inode 信息
            inodeMapper.deleteByPath(path, pathPattern,fileSystemName);

            return true;
        } catch (Exception e) {
            log.error("【持久化-删除】持久化删除 {} 失败", path, e);
            return false;
        }
    }
    /**
     * 更新一个已存在的 inode 节点的元数据（ size 和 mtime）。
     * @param node 包含最新元数据的 FileNode 对象
     * @return 操作成功返回 true，否则返回 false
     */
    @Transactional
    public synchronized boolean updateNode(String fileSystemName,FileNode node) {
        try {
            Inode inode = new Inode();
            inode.setPath(node.getPath());
            inode.setSize(node.getSize());
            inode.setMtime(node.getMtime());//修改时间
            inode.setFileUUID(node.getFileUUID());
            inode.setFileSystem(fileSystemName);
            int result = inodeMapper.update(inode);

            if (result > 0) {
                log.debug("【持久化-更新】成功更新节点 {} 的元数据。", node.getPath());
                return true;
            } else {
                log.warn("【持久化-更新】更新节点 {} 时未找到匹配行。", node.getPath());
                return false;
            }
        } catch (Exception e) {
            log.error("【持久化-更新】更新节点 {} 失败", node.getPath(), e);
            return false;
        }
    }

    /**
     * 从持久化存储中删除一个数据块的单个副本记录。
     * @param fsName 副本所属的文件系统名称
     * @param blockId 块的ID
     * @param locationToRemove 要删除的副本所在的DataServer地址 ("host:port")
     * @return 如果删除成功或记录本就不存在，返回 true
     */
    public synchronized boolean deleteSingleBlockReplica(String fsName, String blockId, String locationToRemove) {
        try {
            int rowsAffected = blockMapper.deleteSingle(fsName, blockId, locationToRemove);
            if (rowsAffected > 0) {
                log.info("【持久化-删副本】成功从数据库中删除了副本记录: fsName={}, blockId={}, dsNode={}",
                        fsName, blockId, locationToRemove);
            } else {
                log.warn("【持久化-删副本】尝试删除副本记录时未找到匹配项: fsName={}, blockId={}, dsNode={}",
                        fsName, blockId, locationToRemove);
            }
            return true;
        } catch (Exception e) {
            log.error("【持久化-删副本】从数据库删除副本记录失败: fsName={}, blockId={}, dsNode={}",
                    fsName, blockId, locationToRemove, e);
            throw new RuntimeException("删除单个副本记录失败", e);
        }
    }
    public boolean existsFileSystem(String fileSystemName) {
        try {
            return fileSystemMapper.exists(fileSystemName) > 0;
        } catch (Exception e) {
            log.error("检查命名空间 {} 是否存在时出错", fileSystemName, e);
            return false;
        }
    }
    public boolean createFileSystem(String fileSystemName) {
        try {
            int result = fileSystemMapper.insert(fileSystemName);
            return result > 0;
        } catch (Exception e) {
            log.error("创建命名空间 {} 失败", fileSystemName, e);
            return false;
        }
    }
}
