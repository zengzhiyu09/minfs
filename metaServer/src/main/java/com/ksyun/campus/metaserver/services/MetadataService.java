package com.ksyun.campus.metaserver.services;

import com.ksyun.campus.metaserver.domain.*;
import com.ksyun.campus.metaserver.entity.Block;
import com.ksyun.campus.metaserver.entity.Inode;
import com.ksyun.campus.metaserver.mapper.BlockMapper;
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

    /**
     * 在 MetaService 启动时，从 SQLite 加载整个文件系统元数据到内存中。
     * 假设数据库中存有 /dir1 /dir1/dir2
     * 那么在map中的根节点“/" 的children列表存有dir1，dir1的children列表存有dir2
     * @return 恢复的根目录节点；数据库为空或加载失败返回 null
     */
    public synchronized INode loadFileSystem() {
        DirectoryNode root = new DirectoryNode("/");
        Map<String, INode> pathMap = new HashMap<>(); //用于存储路径和对应目录节点的哈希表
        pathMap.put("/", root);

        try {
            // 1. 先从 inodes 表加载所有文件和目录节点 放入pathMap
            List<Inode> inodes = inodeMapper.findAllOrderedByPathLength();
            if(inodes.isEmpty()){//数据库为空 返回null
                return null;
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
                    childNode = fileNode;
                } else {
                    childNode = new DirectoryNode(path);
                }

                parentNode.getChildren().put(childName, childNode);
                pathMap.put(path, childNode);
            }

            // 2. 再从 blocks 表加载所有数据块副本信息
            List<Block> blocks = blockMapper.findAll();
            for (Block block : blocks) {
                String filePath = block.getFilePath();
                FileNode fileNode = (FileNode) pathMap.get(filePath);
                if (fileNode != null) {
                    ReplicaData replica = new ReplicaData();
                    replica.id = block.getBlockId();
                    replica.dsNode = block.getDsNode();
                    fileNode.getReplicaData().add(replica);
                }
            }

            log.info("【持久化服务】从 SQLite 数据库恢复文件系统元数据完成。");
            return root;
        } catch (Exception e) {
            e.printStackTrace();
            log.error("【持久化-加载】从数据库加载数据失败", e);
            return null;
        }
    }

    /**
     * 将一个新创建的节点（文件或目录）信息持久化到数据库。
     * @param node 要持久化的节点对象
     * @return 持久化成功返回 true，否则返回 false
     */
    @Transactional
    public synchronized boolean saveINode(INode node) {
        try {
            Inode inode = new Inode();
            inode.setPath(node.getPath());

            if (node instanceof FileNode) {
                FileNode fileNode = (FileNode) node;
                inode.setType(FileType.File);
                inode.setSize(fileNode.getSize());
                inode.setMtime(fileNode.getMtime());
            } else {
                inode.setType(FileType.Directory);
                inode.setSize(0L);
                inode.setMtime(System.currentTimeMillis());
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
    public synchronized boolean saveBlocks(String filePath, List<ReplicaData> replicas) {
        try {
            List<Block> blocks = new ArrayList<>();
            for (ReplicaData replica : replicas) {
                Block block = new Block();
                block.setBlockId(replica.id);
                block.setFilePath(filePath);
                block.setDsNode(replica.dsNode);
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
    public synchronized boolean deleteNode(String path) {
        try {
            String pathPattern = path + "/%";
            //todo：递归删除文件

            // 删除块信息
            blockMapper.deleteByFilePath(path, pathPattern);

            // 删除 inode 信息
            inodeMapper.deleteByPath(path, pathPattern);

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
    public synchronized boolean updateNode(FileNode node) {
        try {
            Inode inode = new Inode();
            inode.setPath(node.getPath());
            inode.setSize(node.getSize());
            inode.setMtime(System.currentTimeMillis());//修改时间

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
}
