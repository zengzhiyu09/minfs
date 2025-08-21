package com.ksyun.campus.dataserver.controller;

import com.ksyun.campus.dataserver.services.DataService;
import com.ksyun.campus.dataserver.services.LocalDataService;
import com.ksyun.campus.dataserver.services.StatusReportService;
import com.ksyun.campus.dataserver.util.HttpClientUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * DataServer 的主控制器，负责处理数据块的读、写、复制等请求。
 * 已支持基于 fileSystemName (命名空间) 的多租户数据隔离。
 * 日志和API响应消息已统一为中文。
 */
@RestController
@RequestMapping("/")
@Slf4j
public class DataController {

    @Autowired
    private DataService dataService;
    @Autowired
    private StatusReportService statusReportService;
    @GetMapping("update")
    public ResponseEntity<String> updateClusterInfo() {
        statusReportService.reportStatus();
    return new ResponseEntity<>(HttpStatus.OK);
    }

    @Resource
    private ThreadPoolExecutor threadPoolExecutor;

    /**
     * 写入数据块（流式处理版本），并根据指令将数据转发给下一个副本节点。
     *
     * @param fileSystemName   文件系统名称（命名空间），从 HTTP Header "fileSystemName" 获取
     * @param blockId          要写入的数据块的唯一ID
     * @param replicaForwardTo (可选) 一个逗号分隔的 "ip:port" 列表，用于数据复制流水线
     * @param request          HttpServletRequest，用于获取请求体中的数据流
     * @return 成功返回 "true"，失败返回 "false"
     */
    @RequestMapping("write")
    public ResponseEntity<String> writeFile(
            @RequestHeader("fileSystemName") String fileSystemName,
            @RequestParam String blockId,
            @RequestParam(required = false) String replicaForwardTo,
            HttpServletRequest request) {
        boolean isForwardingNeeded = replicaForwardTo != null && !replicaForwardTo.isEmpty();
        log.info("接收到【流式】写入请求 -> 命名空间: {}, 块ID: {}, 转发至: {}", fileSystemName, blockId, replicaForwardTo);

        PipedOutputStream pipedOutForLocal = new PipedOutputStream();
        PipedInputStream pipedInForLocal;
        try {
            pipedInForLocal = new PipedInputStream(pipedOutForLocal);
        } catch (IOException e) {
            log.error("创建本地写入管道失败", e);
            return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
        }

        PipedOutputStream pipedOutForForward = null;
        PipedInputStream pipedInForForward =null;
        if (isForwardingNeeded) {
            try {
                pipedOutForForward = new PipedOutputStream();
                pipedInForForward = new PipedInputStream(pipedOutForForward);
            } catch (IOException e) {
                log.error("创建网络转发管道失败", e);
                try { pipedOutForLocal.close(); pipedInForLocal.close(); } catch (IOException ignored) {}
                return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
            }
        }

        try {
            CompletableFuture<Boolean> localWriteFuture = CompletableFuture.supplyAsync(() -> {
                log.info("本地写入任务启动，等待数据 (命名空间: {})", fileSystemName);
                log.info("开始");
                return dataService.writeBlock(fileSystemName, blockId, pipedInForLocal, -1);
            },threadPoolExecutor);

            CompletableFuture<Boolean> forwardWriteFuture;
            if (replicaForwardTo != null && !replicaForwardTo.isEmpty()) {
                final PipedInputStream finalPipedInForForward = pipedInForForward;
                forwardWriteFuture = CompletableFuture.supplyAsync(() -> {
                    log.info("网络转发任务启动，等待数据 (命名空间: {})", fileSystemName);
                    return forwardData(fileSystemName, blockId, finalPipedInForForward , -1, replicaForwardTo);
               } ,threadPoolExecutor);
            } else {
                forwardWriteFuture = CompletableFuture.completedFuture(true);
            }

            try (InputStream requestInputStream = request.getInputStream()) {
                byte[] buffer = new byte[64 * 1024];
                int bytesRead;
                long totalBytesProcessed = 0; // 新增一个计数器
                int chunkCount = 0; // 新增块计数器
                while ((bytesRead = requestInputStream.read(buffer)) != -1) {
                    log.info("【生产者】准备向本地管道写入 {} 字节...", bytesRead);
                    pipedOutForLocal.write(buffer, 0, bytesRead);
                    log.info("【生产者】成功向本地管道写入 {} 字节。", bytesRead);
                    if (isForwardingNeeded) { // 只在需要转发时才写入转发管道
                        pipedOutForForward.write(buffer, 0, bytesRead);
                    }
                    // 2. 更新计数器
                    totalBytesProcessed += bytesRead;
                    chunkCount++;

                    // 3. 打印“脉搏”日志。这条日志每处理8KB数据就打印一次，
                    //    如果它在持续出现，就证明数据正在流动！
                    log.info("【数据流动】生产者：已处理第 {} 个数据块(64KB)，总计 {} 字节。", chunkCount, totalBytesProcessed);
                }
                log.info("【数据流动】生产者：数据读取并分发完毕。总计 {} 字节。", totalBytesProcessed);
            } finally {
                pipedOutForLocal.close();
                if (isForwardingNeeded) { // 只在创建了转发管道时才关闭它
                    pipedOutForForward.close();
                }
            }

            CompletableFuture.allOf(localWriteFuture, forwardWriteFuture).join();
            boolean localWriteSuccess = localWriteFuture.get();
            boolean forwardSuccess = forwardWriteFuture.get();
            log.info("localWriteSuccess:"+localWriteSuccess+",forwardSuccess:"+forwardSuccess);
            if (localWriteSuccess && forwardSuccess) {
                log.info("块 {} 流式写入命名空间 {} 并成功转发。", blockId, fileSystemName);
                return new ResponseEntity<>("true", HttpStatus.OK);
            } else {
                log.info("块 {} 流式写入失败。本地写入: {}, 转发: {}", blockId, localWriteSuccess, forwardSuccess);
                dataService.deleteBlock(fileSystemName, blockId);
                return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
            }

        } catch (Exception e) {
            log.error("处理【流式】写入请求时发生严重异常，块ID: {}", blockId, e);
            try { pipedInForLocal.close(); } catch (IOException ignored) {}
            try { pipedInForForward.close(); } catch (IOException ignored) {}
            return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }


    /**
     * 将数据块流式转发到复制链条中的下一个节点。
     */
    private boolean forwardData(String fileSystemName, String blockId, InputStream inputStream, long length, String replicaForwardTo) {
        List<String> targets = Arrays.asList(replicaForwardTo.split(","));
        String nextTarget = targets.get(0);
        String remainingTargets = targets.size() > 1 ? String.join(",", targets.subList(1, targets.size())) : "";

        String forwardUrl = String.format("http://%s/write?blockId=%s&replicaForwardTo=%s",
                nextTarget, blockId, remainingTargets);

        Map<String, String> headers = new HashMap<>();
        headers.put("fileSystemName", fileSystemName);

        log.info("正在将块 {} 流式转发到下一个节点: {}，命名空间: {}", blockId, nextTarget, fileSystemName);

        String response = HttpClientUtil.doPost(forwardUrl, headers, inputStream, length);

        return response != null && (response.equalsIgnoreCase("true") || response.equalsIgnoreCase("\"OK\""));
    }

    /**
     * 从本地磁盘读取一个指定的数据块。
     */
    @RequestMapping("read")
    public ResponseEntity<?> readFile(
            @RequestHeader("fileSystemName") String fileSystemName,
            @RequestParam String blockId) {
        log.info("接收到读取请求 -> 命名空间: {}, 块ID: {}", fileSystemName, blockId);
        InputStream blockStream = dataService.readBlock(fileSystemName, blockId);
        if (blockStream != null) {
            InputStreamResource resource = new InputStreamResource(blockStream);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(resource);
        } else {
            log.warn("读取失败：在命名空间 {} 中找不到块 {}", fileSystemName, blockId);
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
    }

    /**
     * 在DataServer之间复制数据块，用于副本修复等场景。
     */
    @RequestMapping("replicate")
    public ResponseEntity<String> replicateBlock(
            @RequestHeader("fileSystemName") String fileSystemName,
            @RequestParam String blockId,
            @RequestParam String targetDsNode) {
        log.info("接收到复制指令：将命名空间 {} 的块 {} 复制到 {}", fileSystemName, blockId, targetDsNode);
        try (InputStream blockStream = dataService.readBlock(fileSystemName, blockId)) {
            if (blockStream == null) {

                return new ResponseEntity<>("源数据块未在本节点找到。", HttpStatus.NOT_FOUND);
            }
            String writeUrl = String.format("http://%s/write?blockId=%s", targetDsNode, blockId);

            Map<String, String> headers = new HashMap<>();
            headers.put("fileSystemName", fileSystemName);

            String response = HttpClientUtil.doPost(writeUrl, headers, blockStream, -1);

            if (response != null && (response.equalsIgnoreCase("true") || response.equalsIgnoreCase("\"OK\""))) {
                log.info("成功将块 {} 复制到 {}", blockId, targetDsNode);
                return new ResponseEntity<>("OK", HttpStatus.OK);
            } else {

                return new ResponseEntity<>("写入目标节点失败。", HttpStatus.INTERNAL_SERVER_ERROR);
            }
        } catch (IOException e) {
            log.error("复制块 {} 时发生IO异常", blockId, e);

            return new ResponseEntity<>("复制过程中发生IO错误。", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
    /**
     * 从本地磁盘删除一个指定的数据块。
     */
    @RequestMapping(value = "delete", method = RequestMethod.DELETE)
    public ResponseEntity<String> deleteFile(
            @RequestHeader("fileSystemName") String fileSystemName,
            @RequestParam String blockId) {
        log.info("接收到删除请求 -> 命名空间: {}, 块ID: {}", fileSystemName, blockId);

        boolean deleted = dataService.deleteBlock(fileSystemName, blockId);

        if (deleted) {
            log.info("成功删除块 {}，命名空间: {}", blockId, fileSystemName);
            return new ResponseEntity<>("OK", HttpStatus.OK);
        } else {
            log.warn("删除失败：在命名空间 {} 中删除块 {} 失败", fileSystemName, blockId);
            return new ResponseEntity<>("删除数据块失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
    /**
     * 批量删除本地磁盘上的数据块。
     *
     * @param fileSystemName 文件系统名称（命名空间）
     * @param blockIds       要删除的数据块ID列表
     * @return 成功返回 "OK" 并返回 200 状态码，部分失败返回 207 状态码，全部失败返回 500 状态码
     */
    @RequestMapping(value = "deleteBatch")
    public ResponseEntity<String> deleteBatchFiles(
            @RequestHeader("fileSystemName") String fileSystemName,
            @RequestBody List<String> blockIds) {

        if (fileSystemName == null || fileSystemName.isEmpty() || blockIds == null || blockIds.isEmpty()) {
            return new ResponseEntity<>("参数不能为空", HttpStatus.BAD_REQUEST);
        }

        log.info("接收到批量删除请求 -> 命名空间: {}, 块数量: {}", fileSystemName, blockIds.size());

        // 调用 Service 层的批量删除方法
        LocalDataService.BatchDeleteResult result = dataService.deleteBlocks(fileSystemName, blockIds);

        log.info("批量删除完成 -> 命名空间: {}, 结果: {}", fileSystemName, result.toString());

        if (result.getSuccessCount() > 0 && result.getErrorCount() == 0 && result.getInvalidParamCount() == 0) {
            // 全部成功
            return new ResponseEntity<>("OK", HttpStatus.OK);
        } else if (result.getSuccessCount() > 0) {
            // 部分成功
            Map<String, Object> response = new HashMap<>();
            response.put("message", "部分删除成功");
            response.put("successCount", result.getSuccessCount());
            response.put("failCount", result.getErrorCount() + result.getInvalidParamCount());
            return ResponseEntity.status(HttpStatus.MULTI_STATUS).body(response.toString());
        } else {
            // 全部失败或没有有效操作
            Map<String, Object> response = new HashMap<>();
            response.put("message", "删除失败");
            response.put("failCount", result.getErrorCount() + result.getInvalidParamCount());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response.toString());
        }
    }


    /**
     * 关闭并退出DataServer进程。
     */
    @RequestMapping("shutdown")
    public void shutdownServer() {
        log.info("接收到关闭指令，应用将在500ms后退出...");
        new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(0);
        }).start();
    }
}