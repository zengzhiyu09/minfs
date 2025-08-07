package com.ksyun.campus.metaserver.services;
import com.ksyun.campus.metaserver.domain.DirectoryNode;
import com.ksyun.campus.metaserver.domain.FileNode;
import com.ksyun.campus.metaserver.domain.INode;
import com.ksyun.campus.metaserver.domain.ReplicaData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.sql.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 持久化服务，负责将内存中的文件系统元数据与 SQLite 数据库进行同步。
 * 它封装了所有底层的 JDBC 和 SQL 操作，为 MetaService 提供事务性的持久化接口。
 */
@Service
@Slf4j
public class PersistenceService {

    // 数据库连接对象
    private Connection connection;

    // 从 application.yml 读取数据库文件的存储路径
    @Value("${metaserver.data.path:/data/minfs/metaserver.db}")
    private String dbPath;

    /**
     * 在服务启动时初始化 SQLite 数据库。
     * 包括加载驱动、建立连接、并创建所需的表结构。
     */
    @PostConstruct
    public void init() {
        try {
            // 加载 SQLite JDBC 驱动
            Class.forName("org.sqlite.JDBC");
            String url = "jdbc:sqlite:" + dbPath;
            // 建立连接
            connection = DriverManager.getConnection(url);
            // 关闭自动提交，改为手动管理事务，以保证操作的原子性
            connection.setAutoCommit(false);
            log.info("【持久化服务】SQLite 数据库连接已建立: {}", dbPath);
            // 检查并创建数据库表
            createTables();
        } catch (Exception e) {
            log.error("【持久化服务】初始化 SQLite 数据库失败！", e);
            throw new RuntimeException("Failed to initialize SQLite", e);
        }
    }

    /**
     * 创建 inodes 和 blocks 两张核心表（如果它们不存在的话）。
     */
    private void createTables() throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            // 创建索引节点表 (inodes)，用于存储文件和目录的元数据
            String createInodesTable = "CREATE TABLE IF NOT EXISTS inodes (" +
                    // "path" 作为主键，因为它在文件系统中是唯一的
                    "path TEXT PRIMARY KEY NOT NULL, " +
                    "type TEXT NOT NULL, " +          // 'FILE' 或 'DIRECTORY'
                    "size BIGINT, " +                 // 文件大小（字节）
                    "mtime BIGINT);";                 // 最后修改时间戳

            // 创建数据块副本表 (blocks)，用于存储文件的数据块信息
            String createBlocksTable = "CREATE TABLE IF NOT EXISTS blocks (" +
                    "block_id TEXT NOT NULL, " +     // 数据块的全局唯一ID
                    "file_path TEXT NOT NULL, " +    // 该块所属的文件的路径
                    "ds_node TEXT NOT NULL, " +      // 存储该副本的DataServer地址 ("ip:port")
                    // 使用联合主键确保一个块在一个DS上只有一个副本记录
                    "PRIMARY KEY (block_id, ds_node));";

            stmt.execute(createInodesTable);
            stmt.execute(createBlocksTable);
            // 提交事务，完成建表
            connection.commit();
            log.info("【持久化服务】数据库表结构已确认或创建。");
        } catch (SQLException e) {
            // 如果发生错误，回滚事务
            connection.rollback();
            throw e;
        }
    }

    /**
     * 在 MetaService 启动时，从 SQLite 加载整个文件系统元数据到内存中。
     * @return 恢复的根目录节点；如果数据库为空或加载失败，则返回 null。
     */
    public synchronized INode loadFileSystem() {
        DirectoryNode root = new DirectoryNode("/");
        // 使用一个 Map 来快速通过路径找到已创建的内存节点，用于构建父子关系
        Map<String, INode> pathMap = new HashMap<>();
        pathMap.put("/", root);

        // 1. 先从 inodes 表加载所有文件和目录节点
        // 按路径长度排序，可以确保在创建子节点时，其父节点一定已经被创建
        String selectInodes = "SELECT path, type, size, mtime FROM inodes ORDER BY LENGTH(path);";
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(selectInodes)) {

            while (rs.next()) {
                String path = rs.getString("path");
                if (path.equals("/")) continue; // 根节点已手动创建，跳过

                String parentPath = path.substring(0, path.lastIndexOf('/'));
                if (parentPath.isEmpty()) parentPath = "/";
                String childName = path.substring(path.lastIndexOf('/') + 1);

                DirectoryNode parentNode = (DirectoryNode) pathMap.get(parentPath);
                if (parentNode == null) {
                    log.error("【持久化-加载】数据不一致：找不到路径 {} 的父节点 {}", path, parentPath);
                    continue;
                }

                String type = rs.getString("type");
                INode childNode;
                if ("FILE".equals(type)) {
                    FileNode fileNode = new FileNode(path);
                    fileNode.setSize(rs.getLong("size"));
                    fileNode.setMtime(rs.getLong("mtime"));
                    childNode = fileNode;
                } else {
                    childNode = new DirectoryNode(path);
                }
                // 在内存中建立父子关系
                parentNode.getChildren().put(childName, childNode);
                // 将新创建的节点也放入 pathMap，供其子节点查找
                pathMap.put(path, childNode);
            }
        } catch (SQLException e) {
            log.error("【持久化-加载】从 inodes 表加载数据失败", e);
            return null;
        }

        // 2. 再从 blocks 表加载所有数据块副本信息，并填充到对应的 FileNode 中
        String selectBlocks = "SELECT block_id, file_path, ds_node FROM blocks;";
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(selectBlocks)) {
            while (rs.next()) {
                String filePath = rs.getString("file_path");
                // 从 pathMap 中快速找到对应的文件节点
                FileNode fileNode = (FileNode) pathMap.get(filePath);
                if (fileNode != null) {
                    ReplicaData replica = new ReplicaData();
                    replica.id = rs.getString("block_id");
                    replica.dsNode = rs.getString("ds_node");
                    fileNode.getReplicaData().add(replica);
                }
            }
        } catch (SQLException e) {
            log.error("【持久化-加载】从 blocks 表加载数据失败", e);
            return null;
        }

        log.info("【持久化服务】从 SQLite 数据库恢复文件系统元数据完成。");
        return root;
    }

    // --- 增删改的持久化方法 ---

    /**
     * 将一个新创建的节点（文件或目录）信息持久化到数据库。
     * @param node 要持久化的节点对象
     * @return 持久化成功返回 true，否则返回 false
     */
    public synchronized boolean persistNodeCreation(INode node) {
        String sql = "INSERT INTO inodes (path, type, size, mtime) VALUES (?, ?, ?, ?);";
        String path = node.getPath();

        try (PreparedStatement pstmt = connection.prepareStatement(sql)) {
            pstmt.setString(1, path);
            if (node instanceof FileNode) {
                FileNode f = (FileNode) node;
                pstmt.setString(2, "FILE");
                pstmt.setLong(3, f.getSize());
                pstmt.setLong(4, f.getMtime());
            } else {
                pstmt.setString(2, "DIRECTORY");
                pstmt.setLong(3, 0);
                pstmt.setLong(4, System.currentTimeMillis());
            }
            pstmt.executeUpdate();
            connection.commit();
            return true;
        } catch (SQLException e) {
            log.error("【持久化-创建】持久化节点 {} 失败", path, e);
            try { connection.rollback(); } catch (SQLException ex) { log.error("Rollback failed", ex); }
            return false;
        }
    }

    /**
     * 从数据库中删除一个节点及其所有关联的数据块信息。
     * @param path 要删除的节点的路径
     * @return 操作成功返回 true，否则返回 false
     */
    public synchronized boolean persistNodeDeletion(String path) {
        String sqlInodes = "DELETE FROM inodes WHERE path = ? OR path LIKE ?;"; // 支持递归删除
        String sqlBlocks = "DELETE FROM blocks WHERE file_path = ? OR file_path LIKE ?;";

        try (PreparedStatement pstmtInodes = connection.prepareStatement(sqlInodes);
             PreparedStatement pstmtBlocks = connection.prepareStatement(sqlBlocks)) {

            // 删除该路径及其所有子路径的块信息
            pstmtBlocks.setString(1, path);
            pstmtBlocks.setString(2, path + "/%");
            pstmtBlocks.executeUpdate();

            // 删除该路径及其所有子路径的inode信息
            pstmtInodes.setString(1, path);
            pstmtInodes.setString(2, path + "/%");
            pstmtInodes.executeUpdate();

            connection.commit();
            return true;
        } catch (SQLException e) {
            log.error("【持久化-删除】持久化删除 {} 失败", path, e);
            try { connection.rollback(); } catch (SQLException ex) { log.error("Rollback failed", ex); }
            return false;
        }
    }

    /**
     * 将一个新数据块的所有副本信息批量持久化到数据库。
     * @param filePath 该块所属的文件的路径
     * @param replicas 新块的所有副本信息列表
     * @return 操作成功返回 true，否则返回 false
     */
    public synchronized boolean persistBlockAddition(String filePath, List<ReplicaData> replicas) {
        String sql = "INSERT INTO blocks (block_id, file_path, ds_node) VALUES (?, ?, ?);";
        try (PreparedStatement pstmt = connection.prepareStatement(sql)) {
            // 使用 JDBC 的批量处理功能以提高性能
            for (ReplicaData replica : replicas) {
                pstmt.setString(1, replica.id);
                pstmt.setString(2, filePath);
                pstmt.setString(3, replica.dsNode);
                pstmt.addBatch();
            }
            pstmt.executeBatch();
            connection.commit();
            return true;
        } catch (SQLException e) {
            log.error("【持久化-加块】持久化块信息 for file {} 失败", filePath, e);
            try { connection.rollback(); } catch (SQLException ex) { log.error("Rollback failed", ex); }
            return false;
        }
    }
    /**
     * 更新一个已存在的 inode 节点的元数据（如 size 和 mtime）。
     * @param node 包含最新元数据的 FileNode 对象
     * @return 操作成功返回 true，否则返回 false
     */
    public synchronized boolean updateNode(FileNode node) {
        String sql = "UPDATE inodes SET size = ?, mtime = ? WHERE path = ?;";

        try (PreparedStatement pstmt = connection.prepareStatement(sql)) {
            pstmt.setLong(1, node.getSize());
            pstmt.setLong(2, node.getMtime());
            pstmt.setString(3, node.getPath());

            int affectedRows = pstmt.executeUpdate();
            connection.commit();

            if (affectedRows > 0) {
                log.debug("【持久化-更新】成功更新节点 {} 的元数据。", node.getPath());
                return true;
            } else {
                log.warn("【持久化-更新】更新节点 {} 时未找到匹配行。", node.getPath());
                return false;
            }
        } catch (SQLException e) {
            log.error("【持久化-更新】更新节点 {} 失败", node.getPath(), e);
            try { connection.rollback(); } catch (SQLException ex) { log.error("Rollback failed", ex); }
            return false;
        }
    }

    /**
     * 在应用关闭时，优雅地关闭数据库连接。
     */
    @PreDestroy
    public void close() {
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
                log.info("【持久化服务】SQLite 数据库连接已关闭。");
            }
        } catch (SQLException e) {
            log.error("【持久化服务】关闭 SQLite 连接时出错", e);
        }
    }
}