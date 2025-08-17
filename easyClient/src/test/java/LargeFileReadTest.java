import com.ksyun.campus.client.EFileSystem;
import com.ksyun.campus.client.FSInputStream;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 主测试类，用于演示和测试大文件读取（下载）功能，并与本地文件进行内容校验。
 */
public class LargeFileReadTest {

    public static void main(String[] args) {
        // --- 请确保这两个路径与您的写入测试保持一致 ---
        final String LOCAL_FILE_PATH = "C:/Users/shc/Desktop/project/t.txt"; // 本地的、原始的参照文件
        final String REMOTE_FILE_PATH = "/demo-dir/t.txt"; // 在DFS中已存在的文件
        // -------------------------------------------------------------------------------

        System.out.println("\n[Test Case: 从分布式文件系统下载一个大文件并校验]");
        System.out.println("  远程源文件: " + REMOTE_FILE_PATH);
        System.out.println("  本地参照文件: " + LOCAL_FILE_PATH);

        EFileSystem fs = new EFileSystem("mk");
        String localFileHash = "";
        String remoteFileHash = "";
        boolean success = false;

        try {
            // --- 步骤 1: 计算本地文件的哈希值 (MD5或SHA-256) ---
            System.out.println("\n  正在计算本地文件的哈希值...");
            long startTimeLocalHash = System.currentTimeMillis();
            localFileHash = calculateFileHash(LOCAL_FILE_PATH);
            long endTimeLocalHash = System.currentTimeMillis();
            System.out.println("  本地文件哈希 (" + HASH_ALGORITHM + "): " + localFileHash);
            System.out.println("  计算耗时: " + (endTimeLocalHash - startTimeLocalHash) + " ms");

            // --- 步骤 2: 从 EFileSystem 打开远程文件的输入流 ---
            System.out.println("\n  正在打开远程文件输入流...");
            // 使用 try-with-resources 确保 FSInputStream 被自动关闭
            try (FSInputStream remoteIn = fs.open(REMOTE_FILE_PATH)) {
                if (remoteIn == null) {
                    System.err.println("  错误：无法打开远程文件流，请检查文件是否存在或MetaServer是否正常。");
                    return;
                }

                // --- 步骤 3: 边读取远程流，边计算其内容的哈希值 ---
                System.out.println("  开始下载并计算远程文件哈希值...");
                long startTimeRemoteHash = System.currentTimeMillis();
                remoteFileHash = calculateStreamHash(remoteIn);
                long endTimeRemoteHash = System.currentTimeMillis();
                System.out.println("  远程文件哈希 (" + HASH_ALGORITHM + "): " + remoteFileHash);
                System.out.println("  下载和计算耗时: " + (endTimeRemoteHash - startTimeRemoteHash) + " ms");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }

            // --- 步骤 4: 比较两个哈希值 ---
            System.out.println("\n  开始校验...");
            success = localFileHash.equals(remoteFileHash);
            if (success) {
                System.out.println("  [成功] ✅ 文件内容校验一致！");
            } else {
                System.err.println("  [失败] ❌ 文件内容不匹配！");
                System.err.println("    本地哈希: " + localFileHash);
                System.err.println("    远程哈希: " + remoteFileHash);
            }

        } catch (IOException e) {
            System.err.println("\n[错误] 读写文件时发生 IO 错误: " + e.getMessage());
            e.printStackTrace();
        } catch (NoSuchAlgorithmException e) {
            System.err.println("\n[错误] 系统不支持所需的哈希算法: " + HASH_ALGORITHM);
            e.printStackTrace();
        } finally {
            try {
                fs.close();
            } catch (Exception e) {
                // ignore
            }
        }
        System.out.println("\n[Test Case: 大文件读取和校验测试完成]");
    }

    // --- 辅助方法 ---

    private static final String HASH_ALGORITHM = "MD5"; // 可以换成 "SHA-256" 更安全

    /**
     * 计算指定路径的本地文件的哈希值。
     */
    private static String calculateFileHash(String filePath) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance(HASH_ALGORITHM);
        // 使用 BufferedInputStream 提高本地文件读取效率
        try (InputStream is = new BufferedInputStream(new FileInputStream(filePath))) {
            byte[] buffer = new byte[8192]; // 8 KB 缓冲区
            int bytesRead;
            while ((bytesRead = is.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
        }
        return bytesToHex(digest.digest());
    }

    /**
     * 从任意输入流中读取所有数据，并计算其哈希值。
     */
    private static String calculateStreamHash(InputStream is) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance(HASH_ALGORITHM);
        byte[] buffer = new byte[8192]; // 8 KB 缓冲区
        int bytesRead;
        while ((bytesRead = is.read(buffer)) != -1) {
            digest.update(buffer, 0, bytesRead);
        }
        return bytesToHex(digest.digest());
    }

    /**
     * 将字节数组转换为十六进制字符串。
     */
    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}