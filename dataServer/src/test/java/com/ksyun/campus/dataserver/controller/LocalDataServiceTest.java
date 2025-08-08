package com.ksyun.campus.dataserver.services;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.FileCopyUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LocalDataService 的单元测试类。
 * 这个测试类不使用Spring上下文，是一个纯粹的POJO单元测试，
 * 专注于验证其与文件系统的交互逻辑。
 * 已确保所有文件操作API与 Java 8 兼容。
 */
@DisplayName("LocalDataService 文件操作测试 (Java 8 兼容)")
class LocalDataServiceTest {

    @TempDir
    Path tempDir;

    private LocalDataService dataService;

    @BeforeEach
    void setUp() {
        dataService = new LocalDataService();
        try {
            java.lang.reflect.Field rootPathField = LocalDataService.class.getDeclaredField("rootPath");
            rootPathField.setAccessible(true);
            rootPathField.set(dataService, tempDir.toString());
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new RuntimeException("无法为测试设置 rootPath", e);
        }
        dataService.init();
    }

    @AfterEach
    void tearDown() {
        // @TempDir 会自动清理
    }

    @Test
    @DisplayName("writeBlock 应该能成功在指定命名空间下创建文件")
    void writeBlock_ShouldCreateFileInNamespace() throws IOException {
        // --- 1. 准备 (Given) ---
        String fileSystemName = "test-fs";
        String blockId = "block-001";
        String content = "这是要写入的内容";
        InputStream inputStream = new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));

        // --- 2. 执行 (When) ---
        boolean result = dataService.writeBlock(fileSystemName, blockId, inputStream, content.length());

        // --- 3. 断言 (Then) ---
        assertThat(result).isTrue();

        Path expectedFilePath = tempDir.resolve(fileSystemName).resolve(blockId);
        assertThat(expectedFilePath).exists();

        // --- Java 8 兼容性修复 ---
        // 使用 Files.readAllBytes 替代 Files.readString
        byte[] fileBytes = Files.readAllBytes(expectedFilePath);
        String fileContent = new String(fileBytes, StandardCharsets.UTF_8);
        assertThat(fileContent).isEqualTo(content);
    }

    @Test
    @DisplayName("readBlock 应该能读取已存在的文件内容")
    void readBlock_ShouldReadExistingFile() throws IOException {
        // --- 1. 准备 (Given) ---
        String fileSystemName = "read-fs";
        String blockId = "block-002";
        String content = "预先存在的数据";
        Path namespaceDir = tempDir.resolve(fileSystemName);
        Files.createDirectories(namespaceDir);
        Path testFile = namespaceDir.resolve(blockId);

        // --- Java 8 兼容性修复 ---
        // 使用 Files.write 替代 Files.writeString
        Files.write(testFile, content.getBytes(StandardCharsets.UTF_8));

        // --- 2. 执行 (When) ---
        try (InputStream resultStream = dataService.readBlock(fileSystemName, blockId)) {
            // --- 3. 断言 (Then) ---
            assertThat(resultStream).isNotNull();

            byte[] bytes = FileCopyUtils.copyToByteArray(resultStream);
            String readContent = new String(bytes, StandardCharsets.UTF_8);
            assertThat(readContent).isEqualTo(content);
        }
    }

    @Test
    @DisplayName("readBlock 读取不存在的文件时应该返回null")
    void readBlock_WhenFileNotExists_ShouldReturnNull() {
        String fileSystemName = "empty-fs";
        String blockId = "non-existent-block";

        InputStream resultStream = dataService.readBlock(fileSystemName, blockId);

        assertThat(resultStream).isNull();
    }

    @Test
    @DisplayName("deleteBlock 应该能删除已存在的文件")
    void deleteBlock_ShouldDeleteExistingFile() throws IOException {
        // --- 1. 准备 (Given) ---
        String fileSystemName = "delete-fs";
        String blockId = "block-to-delete";
        Path testFile = tempDir.resolve(fileSystemName).resolve(blockId);
        Files.createDirectories(testFile.getParent());
        Files.createFile(testFile);
        assertThat(testFile).exists();

        // --- 2. 执行 (When) ---
        boolean result = dataService.deleteBlock(fileSystemName, blockId);

        // --- 3. 断言 (Then) ---
        assertThat(result).isTrue();
        assertThat(testFile).doesNotExist();
    }
}