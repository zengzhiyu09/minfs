package com.ksyun.campus.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.client.domain.ClusterInfo;
import com.ksyun.campus.client.domain.FileType;
import com.ksyun.campus.client.domain.StatInfo;
import com.ksyun.campus.client.util.HttpClientUtil;
import com.ksyun.campus.client.util.ZkUtil;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 分布式文件系统的客户端实现。
 * 封装了与后端服务（MetaServer, DataServer）的交互细节，
 */
@Slf4j
@Setter
@Getter
public class EFileSystem extends FileSystem implements AutoCloseable {

    private final ObjectMapper objectMapper = new ObjectMapper();

    // --- 重试相关的常量 ---
    private static final int MAX_RETRIES = 3; // 定义最大重试次数
    private static final long RETRY_INTERVAL_MS = 1000; // 定义重试之间的等待间隔（毫秒）


    public EFileSystem() {
        this("default");
    }

    public EFileSystem(String fileSystemName) {
        this.defaultFileSystemName = fileSystemName;
    }
    // --- 公共 API 方法 ---
    public void setDefaultFileSystemName(String fileSystemName) {
        this.defaultFileSystemName = fileSystemName;
    }

    public FSInputStream open(String path) throws Exception {
        return executeWithRetry(metaServerUrl -> {
            String url = metaServerUrl + "/open?path=" + path;
            HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());

            if (response.isSuccess()) {
                StatInfo statInfo = objectMapper.readValue(response.getBody(), StatInfo.class);
                if (statInfo != null && statInfo.getType() == FileType.File) {
                    return new FSInputStream(statInfo, this.defaultFileSystemName);
                }
                throw new IllegalArgumentException("打开文件失败：路径不是一个文件或不存在。");
            } else if (isClientError(response.getStatusCode())) {
                throw new IllegalArgumentException("打开文件失败，服务器返回客户端错误: " + response.getBody());
            } else {
                throw new IOException("打开文件失败，服务器返回可重试错误 (状态码: " + response.getStatusCode() + ")");
            }
        });
    }


    public FSOutputStream create(String path) throws Exception {
        return executeWithRetry(metaServerUrl -> {
            String url = metaServerUrl + "/create?path=" + path;
            HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doPostAndGetResponse(url, createApiHeaders(), null, -1);
            if (response.isSuccess()) {
                return new FSOutputStream(path, metaServerUrl, this.defaultFileSystemName);
            }
            // 写操作的任何失败都认为是可重试的
            throw new IOException("创建文件失败：MetaServer 返回错误 (状态码: " + response.getStatusCode() + ", 响应: " + response.getBody() + ")");
        });
    }


    public boolean mkdir(String path) throws Exception {
        return executeWithRetry(metaServerUrl -> {
            String url = metaServerUrl + "/mkdir?path=" + path;
            HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doPostAndGetResponse(url, createApiHeaders(), null, -1);
            if (response.isSuccess()) {
                return true;
            }
            throw new IOException("mkdir 失败，状态码: " + response.getStatusCode());
        });
    }


    public boolean delete(String path) throws Exception {
        return executeWithRetry(metaServerUrl -> {
            String url = metaServerUrl + "/delete?path=" + path;
            HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doPostAndGetResponse(url, createApiHeaders(), null, -1);
            if (response.isSuccess()) {
                return true;
            }
            throw new IOException("delete 失败，状态码: " + response.getStatusCode());
        });
    }


    public StatInfo getFileStats(String path) throws Exception {
        return executeWithRetry(metaServerUrl -> {
            String url = metaServerUrl + "/stats?path=" + path;
            HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());

            if (response.isSuccess()) {
                return objectMapper.readValue(response.getBody(), StatInfo.class);
            } else if (response.getStatusCode() == 404) {
                log.info("路径 '{}' 不存在 (404)。", path);
                return null; // 404 是业务结果，不是错误，直接返回 null
            } else if (isClientError(response.getStatusCode())) {
                throw new IllegalArgumentException("获取状态失败，服务器返回客户端错误: " + response.getBody());
            } else {
                throw new IOException("服务器返回可重试错误 (状态码: " + response.getStatusCode() + ")");
            }
        });
    }


    public List<StatInfo> listFileStats(String path) throws Exception {
        return executeWithRetry(metaServerUrl -> {
            String url = metaServerUrl + "/listdir?path=" + path;
            HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());
            if (response.isSuccess()) {
                return objectMapper.readValue(response.getBody(), new TypeReference<List<StatInfo>>() {});
            } else if (isClientError(response.getStatusCode())) {
                throw new IllegalArgumentException("列出目录失败: " + response.getBody());
            } else {
                throw new IOException("列出目录失败，状态码: " + response.getStatusCode());
            }
        });
    }


    public ClusterInfo getClusterInfo() throws Exception {
        // getClusterInfo 通常用于诊断，失败了就直接失败，不进行复杂的重试。
        String metaServerUrl = getMetaServerUrlSafe();
        if (metaServerUrl == null) {
            log.error("获取集群信息失败：无法找到主 MetaServer。");
            return null;
        }
        String url = metaServerUrl + "/getClusterInfo";
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());
        if (!response.isSuccess()) {
            log.error("获取集群信息失败：MetaServer 返回错误 (状态码: {})", response.getStatusCode());
            return null;
        }
        return objectMapper.readValue(response.getBody(), ClusterInfo.class);
    }
    public Map<String, List<String>> getCopiesInfo() throws Exception {
        log.info("正在获取副本信息...");
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return null;

        String url = metaServerUrl + "/getCopiesInfo";
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());

        if (!response.isSuccess()) {
            log.error("获取副本信息失败：MetaServer 返回错误 (状态码: {})", response.getStatusCode());
            return null;
        }

        try {
            // 使用 TypeReference 明确指定泛型类型 Map<String, List<String>>
            return objectMapper.readValue(
                    response.getBody(),
                    new TypeReference<Map<String, List<String>>>() {}
            );
        } catch (Exception e) {
            log.error("反序列化副本信息失败", e); // 建议添加日志，便于排查问题
            return null;
        }
    }


    // --- 核心执行模板 ---

    /**
     * 内部核心执行模板，封装了 Leader 发现、操作执行和智能重试的逻辑。
     * @param <T> 操作的返回值类型。
     * @param action 一个 Lambda 表达式，代表要执行的具体远程操作。
     * @return 操作的返回值。
     * @throws IOException 如果是可重试错误且达到最大次数。
     * @throws IllegalArgumentException 如果是不可重试的业务错误。
     */
    private <T> T executeWithRetry(RemoteAction<T> action) throws IOException {
        int attempt = 0;
        Exception lastRetryableException = null;

        while (attempt < MAX_RETRIES) {
            attempt++;
            String metaServerUrl = getMetaServerUrlSafe();
            if (metaServerUrl == null) {
                log.warn("尝试 #{}: 未找到活动的 Master 节点，将在 {}ms 后重试。", attempt, RETRY_INTERVAL_MS);
                sleep(RETRY_INTERVAL_MS);
                continue;
            }

            try {
                log.debug("尝试 #{}: 正在向 Master '{}' 发送请求...", attempt, metaServerUrl);
                return action.execute(metaServerUrl);
            } catch (IllegalArgumentException e) {
                // [核心逻辑] 捕获到 IllegalArgumentException，我们约定它为不可重试的业务错误。
                log.error("收到不可重试的业务错误, 操作立即失败: {}", e.getMessage());
                // 直接将这个异常抛出，中断重试循环。
                throw e;
            } catch (Exception e) {
                // 捕获所有其他异常 (IOException 等)，这些都是可重试的。
                lastRetryableException = e;
                log.error("尝试 #{}: 操作失败 (Master: {}), 将在 {}ms 后重试。错误: {}",
                        attempt, metaServerUrl, e.getMessage());
                sleep(RETRY_INTERVAL_MS);
            }
        }
        throw new IOException("操作失败，已达到最大重试次数 (" + MAX_RETRIES + ")。", lastRetryableException);
    }

    public String getDefaultFileSystemName() {
        return defaultFileSystemName;
    }

    /**
     * 功能接口，用于将具体的操作逻辑作为 Lambda 表达式传递。
     * <p>
     * <b>实现约定:</b>
     * <ul>
     *   <li>如果操作成功，正常返回结果。</li>
     *   <li>如果遇到不可重试的业务错误 (如 4xx)，应抛出 {@link IllegalArgumentException}。</li>
     *   <li>如果遇到可重试的网络/服务器错误 (如 5xx)，应抛出 {@link IOException}。</li>
     * </ul>
     */
    @FunctionalInterface
    private interface RemoteAction<T> {
        T execute(String metaServerUrl) throws Exception;
    }


    // --- 私有辅助方法 ---

    private Map<String, String> createApiHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("fileSystemName", this.defaultFileSystemName);
        return headers;
    }

    private String getMetaServerUrl() throws Exception {
        return "http://" + ZkUtil.getMaster();
    }

    private String getMetaServerUrlSafe() {
        try {
            return getMetaServerUrl();
        } catch (Exception e) {
            return null;
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean isClientError(int statusCode) {
        return statusCode >= 400 && statusCode < 500;
    }

    @Override
    public void close() {
        log.info("【EFileSystem】实例正在关闭...");
        // ZkUtil 和 HttpClientUtil 通常有自己的关闭钩子，这里无需显式调用。
    }
}