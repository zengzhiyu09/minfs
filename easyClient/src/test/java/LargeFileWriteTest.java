import com.ksyun.campus.client.EFileSystem;
import com.ksyun.campus.client.FSOutputStream;

import java.io.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

/**
 * 主测试类，用于演示和测试大文件写入功能。
 */
public class LargeFileWriteTest {

    public static void main(String[] args) {
        final String LOCAL_FILE_PATH = "D:/node/node.exe"; // 例如: "C:/Users/YourUser/Downloads/some_video.mp4" 或 "/home/user/large_file.data"
        // -------------------------------------------------------------------------------

        // 目标文件在分布式文件系统中的路径
        String remoteFilePath = "/demo-dir1/my-uploaded-filr20.svg";

        System.out.println("\n[Test Case: 从本地上传一个大文件]");
        System.out.println("  本地源文件: " + LOCAL_FILE_PATH);
        System.out.println("  远程目标文件: " + remoteFilePath);

        // 1. 初始化模拟的文件系统
        EFileSystem fs = new EFileSystem("temp");

        // 2. 使用 try-with-resources 同时管理本地输入流和远程输出流
        // 这样可以确保无论成功还是失败，两个流都会被自动关闭
        try (
                FileInputStream localIn = new FileInputStream(LOCAL_FILE_PATH);
                FSOutputStream remoteOut = fs.create(remoteFilePath)
        ) {
            if (remoteOut != null) {
                System.out.println("\n  开始上传文件...");
                System.out.println("  FSOutputStream 块大小: 8 MB");
                long startTime = System.currentTimeMillis();

                // 3. 创建一个缓冲区进行数据中转
                byte[] buffer = new byte[64 * 1024]; // 64 KB 缓冲区是一个常见的、高效的大小
                int bytesRead;
                long totalBytesTransferred = 0;

                // 4. 这是标准的 Java IO 复制文件的循环
                while ((bytesRead = localIn.read(buffer)) != -1) {
                    // 将从本地文件读到的数据（`bytesRead` 个字节）写入远程输出流
                    System.out.println(">>> 客户端诊断: 从本地读取了 " + bytesRead + " 字节");
                    remoteOut.write(buffer, 0, bytesRead);
                    totalBytesTransferred += bytesRead;
                }

                long endTime = System.currentTimeMillis();
                double timeTaken = (endTime - startTime) / 1000.0;

                System.out.println("\n  文件传输循环完成。");
                System.out.println("  成功上传总大小: " + String.format("%.2f", totalBytesTransferred / 1024.0 / 1024.0) + " MB");

                // 避免因文件过小导致耗时为0而除以零
                if (timeTaken > 0.001) {
                    double speed = (totalBytesTransferred / 1024.0 / 1024.0) / timeTaken;
                    System.out.printf("  耗时: %.3f 秒，平均上传速度: %.2f MB/s\n", timeTaken, speed);
                } else {
                    System.out.println("  耗时: < 0.001 秒 (文件太小或系统速度太快)");
                }

            } else {
                System.out.println("  创建远程文件失败！");
            }
            // 5. try-with-resources 会自动调用 localIn.close() 和 remoteOut.close()
            //    关闭 remoteOut 会触发最后一个数据块的上传和对 MetaServer 的 /close 请求
        } catch (FileNotFoundException e) {
            System.err.println("\n[错误] 本地大文件未找到，请检查路径是否正确: " + LOCAL_FILE_PATH);
        } catch (Exception e) {
            System.err.println("\n[错误] 上传文件时发生 IO 错误: " + e.getMessage());
            e.printStackTrace();
        }
        System.out.println("\n[Test Case: 本地文件上传测试完成]");
    }
}

