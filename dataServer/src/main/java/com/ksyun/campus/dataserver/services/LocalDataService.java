package com.ksyun.campus.dataserver.services;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * DataService 的本地文件系统实现类。
 * 这个服务是 DataServer 的“肌肉”，专门负责将网络上传来的数据块
 * 真实地写入到服务器的物理磁盘上，以及从磁盘上读取和删除数据块。
 * 它封装了所有底层的 java.nio 文件操作，并且支持基于命名空间（fileSystemName）
 * 的多租户数据隔离。
 */
@Service
@Slf4j
public class LocalDataService implements DataService {

    /**
     * 数据存储的根目录路径。
     * 从 application.properties (或.yml) 文件中注入 'file.storage.root-path' 的值。
     * 如果未配置，则使用默认值 '/data/minfs/dataserver'。
     */
    @Value("${file.storage.root-path:/data/minfs/dataserver}")
    private String rootPath;
    @Autowired
    private Environment environment;
    // 例如：/data/minfs/dataserver/192.168.1.101-9001
    private Path instanceRootPath;
    /**
     * 服务初始化方法，由 Spring 在 Bean 创建并注入所有依赖后自动调用。
     * 核心作用是检查并创建数据存储的根目录，确保后续的写操作有地方可存。
     * 这是确保服务能够正常启动的关键前置条件。
     */
    @PostConstruct
    public void init() {
        try {
            String host = InetAddress.getLocalHost().getHostAddress();
            String port = environment.getProperty("server.port", "8001");

            // 将 "ip:port" 格式转换为 "ip-port" 以兼容所有操作系统
            String nodeName = (host + ":" + port).replace(":", "-");

            // 构建并保存实例专属的根路径
            this.instanceRootPath = Paths.get(rootPath, nodeName);

            // 检查并创建这个实例专属的目录
            if (!Files.exists(this.instanceRootPath)) {
                Files.createDirectories(this.instanceRootPath);
                log.info("【DataService】成功创建实例专属数据目录: {}", this.instanceRootPath);
            } else {
                log.info("【DataService】实例专属数据目录已存在: {}", this.instanceRootPath);
            }
        } catch (UnknownHostException e) {
            log.error("【DataService】致命错误：无法获取本机IP地址！", e);
            throw new RuntimeException("无法获取本机IP地址，服务无法启动。", e);
        } catch (IOException e) {
            log.error("【DataService】致命错误：创建实例专属数据目录失败！路径: {}", this.instanceRootPath, e);
            throw new RuntimeException("无法创建实例专属数据目录，服务无法启动。", e);
        }
    }

    /**
     * 将一个输入流中的所有数据写入到本地磁盘上的一个文件中。
     * 文件会被存储在 '{rootPath}/{fileSystemName}/{blockId}' 路径下。
     *
     * @param fileSystemName 文件系统名称（命名空间），用于创建隔离的子目录
     * @param blockId        数据块的唯一ID，将作为文件名
     * @param inputStream    包含数据块内容的输入流
     * @param length         数据的长度 (在此实现中未使用，因为Files.copy直接处理流，但接口中保留以备将来使用)
     * @return 写入成功返回 true，否则返回 false
     */
    @Override
    public boolean writeBlock(String fileSystemName, String blockId, InputStream inputStream, long length) {
        if (fileSystemName == null || fileSystemName.isEmpty() || blockId == null || inputStream == null) {
            log.warn("【DataService】写入请求被拒绝，因为 fileSystemName, blockId 或 inputStream 为 null。");
            return false;
        }
            log.info("写入开始");
        try {
            // 1. 构建命名空间目录的路径 (e.g., /data/minfs/dataserver/my-fs)
            Path namespaceDir = this.instanceRootPath.resolve(fileSystemName);
            // 2. (关键步骤) 确保这个命名空间的目录存在。如果不存在，则原子性地创建它。
            // 这是实现多租户隔离的核心。
            Files.createDirectories(namespaceDir);

            // 3. 构建最终的完整文件路径 (e.g., /data/minfs/dataserver/my-fs/blk-123)
            Path filePath = namespaceDir.resolve(blockId);
            log.info("开始写入{}", inputStream.available());
            // 4. 使用 java.nio.file.Files.copy() 方法，这是一个高效且现代的文件操作方式。
            //    它能很好地处理大文件，因为它在内部使用了缓冲区。
            //    StandardCopyOption.REPLACE_EXISTING 选项表示如果同名文件已存在，则直接覆盖它。
            //    这在副本修复或重传场景下非常有用。
            Files.copy(inputStream, filePath, StandardCopyOption.REPLACE_EXISTING);

            // 5. 更新日志，包含命名空间信息以方便追踪
            log.info("【DataService】成功将数据块 '{}' 写入命名空间 '{}'，路径: {}", blockId, fileSystemName, filePath);
            return true;
        } catch (IOException e) {
            log.error("【DataService】写入数据块 '{}' 到命名空间 '{}' 时发生IO异常", blockId, fileSystemName, e);
            return false;
        }
    }

    /**
     * 从本地磁盘指定命名空间下读取一个数据块的内容。
     *
     * @param fileSystemName 要在哪个文件系统（命名空间）下查找
     * @param blockId        要读取的数据块的ID
     * @return 一个指向文件内容的 InputStream；如果文件不存在或读取失败，则返回 null。
     *         注意：调用者有责任在使用完毕后关闭这个返回的 InputStream (通常通过 try-with-resources)。
     */
    @Override
    public InputStream readBlock(String fileSystemName, String blockId) {
        if (fileSystemName == null || fileSystemName.isEmpty() || blockId == null) {
            return null;
        }

        // 构建包含命名空间的完整文件路径
        Path filePath = this.instanceRootPath.resolve(fileSystemName).resolve(blockId);

        if (Files.exists(filePath) && Files.isReadable(filePath)) {
            try {
                log.info("【DataService】正在从命名空间 '{}' 读取数据块 '{}'", fileSystemName, blockId);
                // Files.newInputStream() 会打开一个文件并返回其输入流，这是获取流的标准方式。
                return Files.newInputStream(filePath);
            } catch (IOException e) {
                log.error("【DataService】读取数据块 '{}' 从命名空间 '{}' 时发生IO异常", blockId, fileSystemName, e);
                return null;
            }
        } else {
            log.warn("【DataService】尝试读取一个不存在或不可读的数据块: 命名空间='{}', 块ID='{}'", fileSystemName, blockId);
            return null;
        }
    }

    /**
     * 从本地磁盘指定命名空间下删除一个数据块文件。
     *
     * @param fileSystemName 要在哪个文件系统（命名空间）下操作
     * @param blockId        要删除的数据块的ID
     * @return 删除成功（或文件本就不存在）时返回 true，发生IO异常则返回 false
     */
    @Override
    public boolean deleteBlock(String fileSystemName, String blockId) {
        if (fileSystemName == null || fileSystemName.isEmpty() || blockId == null) {
            return false;
        }

        // 构建包含命名空间的完整文件路径
        Path filePath = this.instanceRootPath.resolve(fileSystemName).resolve(blockId);

        try {
            // 使用 Files.deleteIfExists()，这个方法的好处是如果文件不存在，它不会抛出异常，而是会静默地返回 false。
            // 这对于清理操作来说非常方便，因为我们不关心文件是否真的存在，只关心操作后文件不存在。
            boolean deleted = Files.deleteIfExists(filePath);
            if (deleted) {
                log.info("【DataService】成功从命名空间 '{}' 删除本地数据块 '{}'", fileSystemName, blockId);
            }

            // 对于删除操作，只要没有发生IO异常，我们都认为操作是成功的。
            return true;
        } catch (IOException e) {
            // 只有在删除过程中发生如权限问题等IO错误时，才记录错误并返回 false。
            log.error("【DataService】从命名空间 '{}' 删除数据块 '{}' 时发生IO异常", fileSystemName, blockId, e);
            return false;
        }
    }
    /**
     * 批量删除本地磁盘指定命名空间下的多个数据块文件。
     *
     * @param fileSystemName 要在哪个文件系统（命名空间）下操作
     * @param blockIds       要删除的数据块ID列表
     * @return 批量删除结果统计信息
     */
    public BatchDeleteResult deleteBlocks(String fileSystemName, List<String> blockIds) {
        if (fileSystemName == null || fileSystemName.isEmpty() || blockIds == null || blockIds.isEmpty()) {
            return new BatchDeleteResult(0, 0, 0, 0);
        }
        //批量删除 记录成功个数和失败个数
        int successCount = 0;
        int notFoundCount = 0;
        int errorCount = 0;
        int invalidParamCount = 0;

        for (String blockId : blockIds) {
            if (blockId == null || blockId.trim().isEmpty()) {
                invalidParamCount++;
                continue;
            }

            String trimmedBlockId = blockId.trim();
            try {
                Path filePath = this.instanceRootPath.resolve(fileSystemName).resolve(trimmedBlockId);
                boolean deleted = Files.deleteIfExists(filePath);
                if (deleted) {
                    successCount++;
                    log.info("【DataService】成功从命名空间 '{}' 删除本地数据块 '{}'", fileSystemName, trimmedBlockId);
                } else {
                    notFoundCount++;
                }
            } catch (IOException e) {
                errorCount++;
                log.error("【DataService】从命名空间 '{}' 删除数据块 '{}' 时发生IO异常", fileSystemName, trimmedBlockId, e);
            }
        }

        return new BatchDeleteResult(successCount, notFoundCount, errorCount, invalidParamCount);
    }

    /**
     * 批量删除操作的结果统计信息
     */
    @Getter
    public static class BatchDeleteResult {
        // Getters
        private final int successCount;
        private final int notFoundCount;
        private final int errorCount;
        private final int invalidParamCount;

        public BatchDeleteResult(int successCount, int notFoundCount, int errorCount, int invalidParamCount) {
            this.successCount = successCount;
            this.notFoundCount = notFoundCount;
            this.errorCount = errorCount;
            this.invalidParamCount = invalidParamCount;
        }

        public int getTotalCount() { return successCount + notFoundCount + errorCount + invalidParamCount; }

        @Override
        public String toString() {
            return String.format("BatchDeleteResult{success=%d, notFound=%d, error=%d, invalid=%d}",
                               successCount, notFoundCount, errorCount, invalidParamCount);
        }
    }

}