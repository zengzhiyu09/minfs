

import com.ksyun.campus.client.EFileSystem;
import com.ksyun.campus.client.FSInputStream;
import com.ksyun.campus.client.FSOutputStream;
import com.ksyun.campus.client.domain.ClusterInfo;
import com.ksyun.campus.client.domain.StatInfo;

import java.nio.charset.StandardCharsets;
import java.util.List;


public class EFileSystemDemo {

    public static void main(String[] args) {
        System.out.println("--- EFileSystem 功能演示开始 ---");

        // 使用 try-with-resources 语法，确保 EFileSystem 在结束时能被自动关闭
        try (EFileSystem fs = new EFileSystem()) {
            // 定义我们将要操作的路径
            String dirPath = "/demo-dir";
            String filePath = dirPath + "/demo-file6.txt";
           // --- 1. 获取集群信息 ---
            System.out.println("\n[1. 获取集群信息]");
            ClusterInfo clusterInfo = fs.getClusterInfo();
            if (clusterInfo != null) {
                System.out.println("  成功获取集群信息: " + clusterInfo);
            } else {
                System.out.println("  获取集群信息失败！");
                return; // 如果连集群信息都获取不到，后续操作可能都无法进行
            }

        /*   // --- 2. 创建目录 ---
            System.out.println("\n[2. 创建目录: " + dirPath + "]");
            boolean mkdirSuccess = fs.mkdir(dirPath);
            System.out.println("  创建目录" + (mkdirSuccess ? "成功！" : "失败！"));*/
            // --- 3. 创建文件并写入内容 ---
         /*  System.out.println("\n[3. 创建文件并写入: " + filePath + "]");
            try (FSOutputStream out = fs.create(filePath)) {
                if (out != null) {
                    String content = "Hello, EFileSystem! This is a test content.";
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                    System.out.println("  成功创建文件并写入内容: \"" + content + "\"");
                } else {
                    System.out.println("  创建文件失败！");
                }
            } // FSOutputStream 会在这里被自动关闭，数据应该会被提交*/

       /*     // --- 4. 获取文件状态 ---
            System.out.println("\n[4. 获取文件状态: " + filePath + "]");
            StatInfo fileStat = fs.getFileStats(filePath);
            if (fileStat != null) {
                System.out.println("  成功获取文件状态: " + fileStat);
            } else {
                System.out.println("  获取文件状态失败！");
            }*/
         /*   // --- 5. 列出目录内容 ---
            System.out.println("\n[5. 列出目录内容: " + dirPath + "]");
            List<StatInfo> stats = fs.listFileStats(dirPath);
            if (stats != null && !stats.isEmpty()) {
                System.out.println("  成功列出目录内容 (" + stats.size() + " 个条目):");
                for (StatInfo stat : stats) {
                    System.out.println("    - " + stat);
                }
            } else {
                System.out.println("  目录为空或列出失败！");
            }
*/
            // --- 6. 打开文件并读取内容 ---
            System.out.println("\n[6. 打开文件并读取: " + filePath + "]");
            try (FSInputStream in = fs.open(filePath)) {
                if (in != null) {
                    byte[] buffer = new byte[1024];
                    int bytesRead = in.read(buffer);
                    if (bytesRead != -1) {
                        String readContent = new String(buffer, 0, bytesRead, StandardCharsets.UTF_8);
                        System.out.println("  成功读取文件内容: \"" + readContent + "\"");
                    } else {
                        System.out.println("  读取文件时未读到任何内容。");
                    }
                } else {
                    System.out.println("  打开文件失败！");
                }
            } // FSInputStream 会在这里被自动关闭

        /*    // --- 7. 删除文件 ---
            System.out.println("\n[7. 删除文件: " + filePath + "]");
            boolean deleteFileSuccess = fs.delete(filePath);
            System.out.println("  删除文件" + (deleteFileSuccess ? "成功！" : "失败！"));*/

        /*    // --- 8. 删除目录 ---
            System.out.println("\n[8. 删除目录: " + dirPath + "]");
            boolean deleteDirSuccess = fs.delete(dirPath);
            System.out.println("  删除目录" + (deleteDirSuccess ? "成功！" : "失败！"));*/

      /*      // --- 9. 验证删除结果 ---
            System.out.println("\n[9. 验证删除结果]");
            StatInfo deletedStat = fs.getFileStats(dirPath);
            System.out.println("  再次获取目录状态: " + (deletedStat == null ? "null (已删除)" : "未删除！"));*/


        } catch (Exception e) {
            System.err.println("\n在执行演示过程中发生严重错误！");
            e.printStackTrace();
        }

        System.out.println("\n--- EFileSystem 功能演示结束 ---");
    }
}