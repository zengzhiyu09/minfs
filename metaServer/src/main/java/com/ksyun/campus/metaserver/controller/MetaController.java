package com.ksyun.campus.metaserver.controller;

import com.ksyun.campus.metaserver.domain.ClusterInfo;
import com.ksyun.campus.metaserver.domain.FileType;
import com.ksyun.campus.metaserver.domain.ReplicaData;
import com.ksyun.campus.metaserver.domain.StatInfo;
import com.ksyun.campus.metaserver.services.MetaService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * MetaServer 的主控制器 (Controller)，是所有元数据操作的HTTP API入口。
 * 它负责接收来自客户端 (easyClient) 的请求，调用后端的 MetaService 来处理，
 * 并将处理结果封装成 HTTP 响应返回给客户端。
 */
@RestController
@RequestMapping("/") // 将所有请求都映射到这个控制器
public class MetaController {

    // 使用 @Autowired 注解，让 Spring 框架自动注入一个 MetaService 的实例
    @Autowired
    private MetaService metaService;

    /**
     * 获取文件或目录的元数据信息。
     * 对应客户端的 getFileStats() 方法。
     * @param fileSystemName 命名空间 (从HTTP Header中获取，你的骨架要求)
     * @param path           文件或目录的完整路径
     * @return 成功则返回包含 StatInfo 数据的 ResponseEntity (200 OK)，如果路径不存在则返回 404 Not Found
     */
    @RequestMapping("getstatus") // 建议使用 "getstatus" 替代 "stats"
    public ResponseEntity<StatInfo> getStatus(@RequestHeader String fileSystemName, @RequestParam String path) {
        StatInfo statInfo = metaService.getStatus(fileSystemName, path);
        if (statInfo != null) {
            // Spring 会自动将 statInfo 对象转换为 JSON 格式
            return ResponseEntity.ok(statInfo);
        } else {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }

    /**
     * 在元数据中创建一个空文件条目。
     * 对应客户端的 create() 方法的第一步。
     * @param fileSystemName 命名空间
     * @param path           要创建的文件的完整路径
     * @return 成功返回 "true" (200 OK)，如果路径已存在或父目录不存在则返回 409 Conflict
     */
    @RequestMapping("create")
    public ResponseEntity<Boolean> createFile(@RequestHeader String fileSystemName, @RequestParam String path) {
        boolean success = metaService.createFile(fileSystemName, path);
        if (success) {
            return ResponseEntity.ok(true);
        } else {
            // 409 Conflict 表示请求与服务器当前状态冲突（例如，文件已存在）
            return ResponseEntity.status(HttpStatus.CONFLICT).body(false);
        }
    }

    /**
     * 创建一个目录。
     * 对应客户端的 mkdir() 方法。
     * @param fileSystemName 命名空间
     * @param path           要创建的目录的完整路径
     * @return 成功返回 "true" (200 OK)，失败返回 409 Conflict
     */
    @RequestMapping("mkdir")
    public ResponseEntity<Boolean> mkdir(@RequestHeader String fileSystemName, @RequestParam String path) {
        boolean success = metaService.mkdir(fileSystemName, path);
        if (success) {
            return ResponseEntity.ok(true);
        } else {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(false);
        }
    }

    /**
     * 列出一个目录下的所有文件和子目录的元数据信息。
     * 对应客户端的 listFileStats() 方法。
     * @param fileSystemName 命名空间
     * @param path           要列出的目录的路径
     * @return 成功则返回 List<StatInfo> (200 OK)，如果路径不是目录或不存在则返回 404 Not Found
     */
    @RequestMapping("listdir")
    public ResponseEntity<List<StatInfo>> listdir(@RequestHeader String fileSystemName, @RequestParam String path) {
        StatInfo currentPathStat = metaService.getStatus(fileSystemName, path);
        if (currentPathStat == null || currentPathStat.getType() != FileType.Directory) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        List<StatInfo> childrenStats = metaService.listdir(fileSystemName, path);
        return ResponseEntity.ok(childrenStats);
    }

    /**
     * 删除一个文件或目录。
     * 对应客户端的 delete() 方法。
     * @param fileSystemName 命名空间
     * @param path           要删除的路径
     * @return 成功返回 "true" (200 OK)，失败（如路径不存在或目录非空）返回 404 或 409
     */
    @RequestMapping("delete")
    public ResponseEntity<Boolean> delete(@RequestHeader String fileSystemName, @RequestParam String path) {
        boolean success = metaService.delete(fileSystemName, path);
        if (success) {
            return ResponseEntity.ok(true);
        } else {
            // 删除失败的原因有很多，404 是一个比较通用的失败状态码
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(false);
        }
    }

    /**
     * 为文件写入分配一个新的数据块，并返回该块的三副本存储位置。
     * 这个接口是客户端 FSOutputStream 的核心，在每次刷写数据块时调用。
     * @param fileSystemName 命名空间
     * @param path           正在写入的文件的路径
     * @return 成功则返回一个包含3个 ReplicaData 对象的列表 (200 OK)，失败则返回 500 Internal Server Error
     */
    @RequestMapping("addblock") // 新增/重命名接口以匹配客户端逻辑
    public ResponseEntity<List<ReplicaData>> addBlock(@RequestHeader String fileSystemName, @RequestParam String path) {
        List<ReplicaData> newBlockReplicas = metaService.addBlock(fileSystemName, path);
        if (newBlockReplicas != null && !newBlockReplicas.isEmpty()) {
            return ResponseEntity.ok(newBlockReplicas);
        } else {
            // 分配失败可能是因为没有足够的可用DataServer
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * 当客户端完成文件写入并关闭流时，调用此接口。
     * MetaServer 会在此处更新文件的最终大小等元数据。
     * @param fileSystemName 命名空间
     * @param path           文件路径
     * @param size           文件的最终大小 (由客户端统计并上报)
     * @return 200 OK
     */
    @RequestMapping("/close") // 对应客户端 FSOutputStream.close() 中的调用
    public ResponseEntity<Boolean> closeFile(@RequestHeader String fileSystemName,
                                             @RequestParam String path,
                                             @RequestParam long size) {
        boolean success = metaService.closeFile(fileSystemName, path, size);
        if (success) {
            return ResponseEntity.ok(true);
        } else {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(false);
        }
    }


    /**
     * 打开一个文件进行读取。
     * 对于 MetaServer 来说，"打开"操作的核心就是返回文件的完整元数据（特别是数据块列表）。
     * 对应客户端的 open() 方法。
     * @param fileSystemName 命名空间
     * @param path           文件路径
     * @return 成功则返回完整的 StatInfo (200 OK)，如果路径不是文件或不存在则返回 404
     */
    @RequestMapping("open")
    public ResponseEntity<StatInfo> open(@RequestHeader String fileSystemName, @RequestParam String path) {
        StatInfo statInfo = metaService.getStatus(fileSystemName, path);
        if (statInfo != null && statInfo.getType() == FileType.File) {
            return ResponseEntity.ok(statInfo);
        } else {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }

    /**
     * 获取集群的整体信息。
     * @return 包含 Master/Slave 和所有 DataServer 信息的 ClusterInfo 对象
     */
    @RequestMapping("getclusterinfo")
    public ResponseEntity<ClusterInfo> getClusterInfo() {
        ClusterInfo clusterInfo = metaService.getClusterInfo();
        return ResponseEntity.ok(clusterInfo);
    }


    /**
     * 远程关闭服务进程。
     * 这是一个危险的操作，通常仅用于调试或自动化测试。
     */
    @RequestMapping("shutdown")
    public void shutdownServer() {
        // 启动一个新线程来执行退出，以便HTTP响应可以先返回给客户端
        new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
            }
            System.exit(0); // 0 表示正常退出
        }).start();
    }
}