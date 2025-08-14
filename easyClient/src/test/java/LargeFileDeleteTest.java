import com.ksyun.campus.client.EFileSystem;
import com.ksyun.campus.client.domain.StatInfo;
import com.ksyun.campus.client.util.ZkUtil;
import org.apache.zookeeper.ZooKeeper;
import org.apache.zookeeper.data.Stat;

import java.util.List;

/**
 * 主测试类，用于演示和测试大文件删除功能。
 * 它会验证删除操作后，逻辑元数据和物理数据块是否都已被清理。
 */
public class LargeFileDeleteTest {

    public static void main(String[] args) {
        // --- 目标文件和其父目录 ---
        final String REMOTE_FILE_PATH = "/demo-dir/my-uploaded-filr16.svg"; // 确保这个文件是之前写入测试创建的
        final String PARENT_DIR_PATH = "/demo-dir";
        // -------------------------------------------------------------------------------

        System.out.println("\n[Test Case: 从分布式文件系统删除一个大文件]");
        System.out.println("  目标文件: " + REMOTE_FILE_PATH);

        EFileSystem fs = null;
        StatInfo initialStatInfo = null;

        try {
            fs = new EFileSystem();

            // --- 步骤 1: 删除前的状态检查 ---
            System.out.println("\n  [1. 删除前检查]");
            initialStatInfo = fs.getFileStats(REMOTE_FILE_PATH);

            if (initialStatInfo == null) {
                System.err.println("  错误：文件 " + REMOTE_FILE_PATH + " 不存在，无法进行删除测试。请先运行写入测试。");
                return;
            }

            System.out.println("  文件存在，状态信息: ");
            System.out.println("    路径: " + initialStatInfo.getPath());
            System.out.println("    大小: " + initialStatInfo.getSize() + " 字节");
            System.out.println("    副本数量: " + initialStatInfo.getReplicaData().size());
            System.out.println("    第一个块ID: " + (initialStatInfo.getReplicaData().isEmpty() ? "N/A" : initialStatInfo.getReplicaData().get(0).id));

            // 记下第一个数据块的信息，以便后续验证物理删除
            String firstBlockId = initialStatInfo.getReplicaData().isEmpty() ? null : initialStatInfo.getReplicaData().get(0).id;
            String firstReplicaDs = initialStatInfo.getReplicaData().isEmpty() ? null : initialStatInfo.getReplicaData().get(0).dsNode;


            // --- 步骤 2: 执行删除操作 ---
            System.out.println("\n  [2. 执行删除操作]");
            long startTime = System.currentTimeMillis();
            boolean deleteSuccess = fs.delete(REMOTE_FILE_PATH);
            long endTime = System.currentTimeMillis();

            if (deleteSuccess) {
                System.out.println("  客户端API返回删除成功。耗时: " + (endTime - startTime) + " ms");
            } else {
                System.err.println("  错误：客户端API返回删除失败！测试中止。");
                return;
            }

            // --- 步骤 3: 删除后的逻辑验证 ---
            System.out.println("\n  [3. 删除后验证]");

            // a. 验证文件在逻辑上是否已消失
            System.out.println("  a) 验证逻辑删除 (getFileStats)...");
            StatInfo finalStatInfo = fs.getFileStats(REMOTE_FILE_PATH);
            if (finalStatInfo == null) {
                System.out.println("    [成功] ✅ getFileStats 返回 null，文件在逻辑上已删除。");
            } else {
                System.err.println("    [失败] ❌ getFileStats 仍能获取到文件信息！");
            }

            // b. 验证父目录中是否还包含该文件
            System.out.println("  b) 验证父目录列表 (listFileStats)...");
            List<StatInfo> parentDirListing = fs.listFileStats(PARENT_DIR_PATH);
            boolean fileFoundInParent = parentDirListing.stream()
                    .anyMatch(stat -> stat.getPath().equals(REMOTE_FILE_PATH));

            if (!fileFoundInParent) {
                System.out.println("    [成功] ✅ 在父目录列表中已找不到该文件。");
            } else {
                System.err.println("    [失败] ❌ 文件仍然存在于父目录的列表中！");
            }

            // --- 步骤 4: 物理删除验证 (最重要的一步！) ---
            System.out.println("\n  [4. 物理删除验证 (需要人工检查)]");
            if (firstBlockId != null && firstReplicaDs != null) {
                System.out.println("  请手动执行以下操作来验证物理数据块是否已被删除：");
                String[] dsAddressParts = firstReplicaDs.split("-"); // 假设格式是 ip-port
                String dsHost = dsAddressParts[0];
                System.out.println("  1. SSH 登录到 DataServer 服务器: " + dsHost);
                System.out.println("  2. 检查以下文件路径是否【不存在】:");
                // 假设 LocalDataService 的存储路径格式
                String expectedBlockPath = String.format("/data/minfs/dataserver/%s/%s/%s",
                        firstReplicaDs, fs.getDefaultFileSystemName(), firstBlockId);
                System.out.println("     " + expectedBlockPath);
                System.out.println("  3. 如果 `ls " + expectedBlockPath + "` 报告 'No such file or directory'，则物理删除验证成功！");
            } else {
                System.out.println("  无法进行物理删除验证，因为文件没有数据块。");
            }

        } catch (Exception e) {
            System.err.println("\n[错误] 测试过程中发生异常: " + e.getMessage());
            e.printStackTrace();
        } finally {
            if (fs != null) {
                try {
                    fs.close();
                } catch (Exception e) {
                    // ignore
                }
            }
        }
        System.out.println("\n[Test Case: 大文件删除测试完成]");
    }
}