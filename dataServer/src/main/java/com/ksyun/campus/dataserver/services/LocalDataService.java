package com.ksyun.campus.dataserver.services;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * DataService 的本地文件系统实现类。
 * 这个服务是 DataServer 的“肌肉”，专门负责将网络上传来的数据块
 * 真实地写入到服务器的物理磁盘上，以及从磁盘上读取和删除数据块。
 * 它封装了所有底层的 java.nio 文件操作。
 */
@Service
@Slf4j
public class LocalDataService implements DataService { // 假设它实现了 DataService 接口

    @Value("${file.storage.root-path:/data/minfs/dataserver}")
    private String rootPath;

    /**
     * 服务初始化方法，由 Spring 在 Bean 创建并注入所有依赖后自动调用。
     * 核心作用是检查并创建数据存储的根目录，确保后续的写操作有地方可存。
     */
    @PostConstruct
    public void init() {
        try {
            // 使用 Paths.get() 创建一个平台无关的路径对象
            Path storageDir = Paths.get(rootPath);
            // 检查目录是否存在
            if (!Files.exists(storageDir)) {
                // 如果不存在，则创建目录，包括所有必需的父目录
                Files.createDirectories(storageDir);
                log.info("【DataService】成功创建数据存储根目录: {}", rootPath);
            } else {
                log.info("【DataService】数据存储根目录已存在: {}", rootPath);
            }
        } catch (IOException e) {
            log.error("【DataService】创建数据存储根目录失败！路径: {}", rootPath, e);
            // 这是一个致命错误，因为没有存储目录，服务就无法工作。
            // 抛出运行时异常会让 Spring Boot 应用启动失败，这是一种“快速失败”的好策略。
            throw new RuntimeException("无法创建数据存储目录", e);
        }
    }

    /**
     * 将一个输入流中的所有数据写入到本地磁盘上的一个文件中。
     * 文件名就是数据块的ID (blockId)。
     * @param blockId      数据块的唯一ID，将作为文件名
     * @param inputStream  包含数据块内容的输入流
     * @param length       数据的长度 (在此实现中未使用，但接口中保留以备将来使用)
     * @return 写入成功返回 true，否则返回 false
     */
    @Override
    public boolean writeBlock(String blockId, InputStream inputStream, long length) {
        if (blockId == null || inputStream == null) {
            log.warn("【DataService】写入请求被拒绝，因为 blockId 或 inputStream 为 null。");
            return false;
        }
        // 构建完整的文件路径
        Path filePath = Paths.get(rootPath, blockId);
        try {
            // 使用 java.nio.file.Files.copy() 方法，这是一个高效且现代的文件操作方式。
            // 它能很好地处理大文件，因为它在内部使用了缓冲区。
            // StandardCopyOption.REPLACE_EXISTING 选项表示如果同名文件已存在，则直接覆盖它。
            // 这在副本修复或重传场景下非常有用。
            Files.copy(inputStream, filePath, StandardCopyOption.REPLACE_EXISTING);
            log.info("【DataService】成功将数据块 '{}' 写入本地磁盘，路径: {}", blockId, filePath);
            return true;
        } catch (IOException e) {
            log.error("【DataService】写入数据块 '{}' 到本地磁盘时发生IO异常", blockId, e);
            return false;
        }
    }

    /**
     * 从本地磁盘读取一个数据块的内容。
     * @param blockId 要读取的数据块的ID
     * @return 一个指向文件内容的 InputStream；如果文件不存在或读取失败，则返回 null。
     *         注意：调用者有责任在使用完毕后关闭这个返回的 InputStream。
     */
    @Override
    public InputStream readBlock(String blockId) {
        if (blockId == null) {
            return null;
        }
        Path filePath = Paths.get(rootPath, blockId);
        // 在尝试读取前，先检查文件是否存在且可读，这是一种健壮的编程习惯
        if (Files.exists(filePath) && Files.isReadable(filePath)) {
            try {
                log.info("【DataService】正在从本地磁盘读取数据块 '{}'", blockId);
                // Files.newInputStream() 会打开一个文件并返回其输入流
                return Files.newInputStream(filePath);

            } catch (IOException e) {
                log.error("【DataService】读取数据块 '{}' 时发生IO异常", blockId, e);
                return null;
            }
        } else {
            log.warn("【DataService】尝试读取一个不存在或不可读的数据块 '{}'", blockId);
            return null;
        }
    }

    /**
     * 从本地磁盘删除一个数据块文件。
     * @param blockId 要删除的数据块的ID
     * @return 删除成功（或文件本就不存在）时返回 true，发生IO异常则返回 false
     */
    @Override
    public boolean deleteBlock(String blockId) {
        if (blockId == null) {
            return false;
        }
        Path filePath = Paths.get(rootPath, blockId);
        try {
            // 使用 Files.deleteIfExists()，这个方法的好处是如果文件不存在，它不会抛出异常，而是会静默地返回 false。
            boolean deleted = Files.deleteIfExists(filePath);
            if (deleted) {
                log.info("【DataService】成功删除本地数据块 '{}'", blockId);
            }
            // 对于删除操作，无论文件之前是否存在，最终的结果都是“文件不存在”。
            // 所以，只要没有发生IO异常，我们都可以认为这个操作是成功的。
            return true;
        } catch (IOException e) {
            log.error("【DataService】删除数据块 '{}' 时发生IO异常", blockId, e);
            return false;
        }
    }
}