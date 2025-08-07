package com.ksyun.campus.dataserver.controller;

import com.ksyun.campus.dataserver.services.DataService;
import com.ksyun.campus.dataserver.util.HttpClientUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * DataServer 的主控制器，负责处理数据块的读、写、复制等请求。
 */
@RestController
@RequestMapping("/")
@Slf4j
public class DataController {

    @Autowired
    private DataService dataService;

    /**
     * 写入数据块（流式处理版本），并根据指令将数据转发给下一个副本节点。
     * 此版本使用 Piped Streams 实现真正的流式处理，内存占用极低。
     *
     * @param blockId          要写入的数据块的唯一ID
     * @param replicaForwardTo (可选) 一个逗号分隔的 "ip:port" 列表
     * @param request          HttpServletRequest，用于获取请求体中的数据流
     * @return 成功返回 "true"，失败返回 "false"
     */
    @RequestMapping("write")
    public ResponseEntity<String> writeFile(@RequestParam String blockId,
                                            @RequestParam(required = false) String replicaForwardTo,
                                            HttpServletRequest request) {
        log.info("接收到【流式】写入请求 -> 块ID: {}, 转发至: {}", blockId, replicaForwardTo);

        // --- 1. 准备两条数据管道 ---
        // 管道 A: 用于本地写入
        PipedOutputStream pipedOutForLocal = new PipedOutputStream();
        PipedInputStream pipedInForLocal;
        try {
            pipedInForLocal = new PipedInputStream(pipedOutForLocal);
        } catch (IOException e) {
            log.error("创建本地写入管道失败", e);
            return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
        }

        // 管道 B: 用于网络转发
        PipedOutputStream pipedOutForForward = new PipedOutputStream();
        PipedInputStream pipedInForForward;
        try {
            pipedInForForward = new PipedInputStream(pipedOutForForward);
        } catch (IOException e) {
            log.error("创建网络转发管道失败", e);
            try { pipedOutForLocal.close(); pipedInForLocal.close(); } catch (IOException ignored) {}
            return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
        }

        try {
            // --- 2. 启动两个异步的“消费者”任务 ---

            // 消费者 A: 从管道A读取数据并写入本地磁盘
            CompletableFuture<Boolean> localWriteFuture = CompletableFuture.supplyAsync(() -> {
                log.debug("本地写入任务启动，等待数据...");
                // dataService.writeBlock 会阻塞在 read() 上，直到有数据或管道关闭
                return dataService.writeBlock(blockId, pipedInForLocal, -1);
            });

            // 消费者 B: 从管道B读取数据并进行网络转发
            CompletableFuture<Boolean> forwardWriteFuture;
            if (replicaForwardTo != null && !replicaForwardTo.isEmpty()) {
                forwardWriteFuture = CompletableFuture.supplyAsync(() -> {
                    log.debug("网络转发任务启动，等待数据...");
                    return forwardData(blockId, pipedInForForward, -1, replicaForwardTo);
                });
            } else {
                forwardWriteFuture = CompletableFuture.completedFuture(true);
            }

            // --- 3. 主线程作为“生产者”，从请求中读取数据并分发到两个管道 ---
            log.debug("主线程开始从请求体读取数据并分发...");
            try (InputStream requestInputStream = request.getInputStream()) {
                byte[] buffer = new byte[8192]; // 使用一个小的中间缓冲区
                int bytesRead;
                while ((bytesRead = requestInputStream.read(buffer)) != -1) {
                    // 将读到的数据块，同时写入两个管道的输出端
                    pipedOutForLocal.write(buffer, 0, bytesRead);
                    pipedOutForForward.write(buffer, 0, bytesRead);
                }
                log.debug("请求体数据读取并分发完毕。");
            } finally {
                // --- 4. 数据生产结束，关闭两个输出管道 ---
                // 这会向管道的输入端发送 EOF 信号，让阻塞的消费者任务得以正常结束。
                // 必须在 finally 块中确保它们被关闭。
                pipedOutForLocal.close();
                pipedOutForForward.close();
            }

            // --- 5. 等待两个消费者任务都完成 ---
            CompletableFuture.allOf(localWriteFuture, forwardWriteFuture).join();
            boolean localWriteSuccess = localWriteFuture.get();
            boolean forwardSuccess = forwardWriteFuture.get();

            if (localWriteSuccess && forwardSuccess) {
                log.info("块 {} 流式写入本地并成功转发。", blockId);
                return new ResponseEntity<>("true", HttpStatus.OK);
            } else {
                log.error("块 {} 流式写入失败。本地写入: {}, 转发: {}", blockId, localWriteSuccess, forwardSuccess);
                dataService.deleteBlock(blockId); // 清理可能产生的垃圾文件
                return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
            }

        } catch (Exception e) {
            log.error("处理【流式】写入请求时发生严重异常，块ID: {}", blockId, e);
            // 确保管道资源被关闭
            try { pipedInForLocal.close(); } catch (IOException ignored) {}
            try { pipedInForForward.close(); } catch (IOException ignored) {}
            return new ResponseEntity<>("false", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    // --- 其他方法 (forwardData, readFile, replicateBlock, shutdownServer) 保持不变 ---
    // 我在这里将它们完整地复制过来，以保证代码的完整性。

    private boolean forwardData(String blockId, InputStream inputStream, long length, String replicaForwardTo) {
        List<String> targets = Arrays.asList(replicaForwardTo.split(","));
        String nextTarget = targets.get(0);
        String remainingTargets = targets.size() > 1 ? String.join(",", targets.subList(1, targets.size())) : "";

        String forwardUrl = String.format("http://%s/write?blockId=%s&replicaForwardTo=%s",
                nextTarget, blockId, remainingTargets);

        log.info("正在将块 {} 流式转发到下一个节点: {}", blockId, nextTarget);
        String response = HttpClientUtil.doPost(forwardUrl, inputStream, length);

        return response != null && (response.equalsIgnoreCase("true") || response.equalsIgnoreCase("\"OK\""));
    }

    @RequestMapping("read")
    public ResponseEntity<?> readFile(@RequestParam String blockId) {
        log.info("接收到读取请求 -> 块ID: {}", blockId);
        InputStream blockStream = dataService.readBlock(blockId);
        if (blockStream != null) {
            InputStreamResource resource = new InputStreamResource(blockStream);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(resource);
        } else {
            log.warn("读取失败：在本地找不到块 {}", blockId);
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
    }

    @RequestMapping("replicate")
    public ResponseEntity<String> replicateBlock(@RequestParam String blockId, @RequestParam String targetDsNode) {
        log.info("接收到复制指令：将块 {} 复制到 {}", blockId, targetDsNode);
        try (InputStream blockStream = dataService.readBlock(blockId)) {
            if (blockStream == null) {
                return new ResponseEntity<>("Source block not found", HttpStatus.NOT_FOUND);
            }
            String writeUrl = String.format("http://%s/write?blockId=%s", targetDsNode, blockId);
            String response = HttpClientUtil.doPost(writeUrl, blockStream, -1);
            if (response != null && (response.equalsIgnoreCase("true") || response.equalsIgnoreCase("\"OK\""))) {
                log.info("成功将块 {} 复制到 {}", blockId, targetDsNode);
                return new ResponseEntity<>("OK", HttpStatus.OK);
            } else {
                return new ResponseEntity<>("Failed to write to target", HttpStatus.INTERNAL_SERVER_ERROR);
            }
        } catch (IOException e) {
            log.error("复制块 {} 时发生IO异常", blockId, e);
            return new ResponseEntity<>(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @RequestMapping("shutdown")
    public void shutdownServer() {
        log.info("接收到关闭指令，应用将在500ms后退出...");
        new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {}
            System.exit(0);
        }).start();
    }
}