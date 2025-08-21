package com.ksyun.campus.dataserver.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Slf4j
public class HttpClientUtil {

    private static volatile CloseableHttpClient httpClient = null;

    private HttpClientUtil() {}

    private static CloseableHttpClient getHttpClient() {
        if (httpClient == null) {
            synchronized (HttpClientUtil.class) {
                if (httpClient == null) {
                    log.info("【HttpClientUtil】HttpClient实例尚未创建，正在进行首次初始化...");
                    HttpClientConfig config = new HttpClientConfig();

                    PoolingHttpClientConnectionManager connectionManager = new PoolingHttpClientConnectionManager();
                    connectionManager.setMaxTotal(config.getMaxConnections());
                    connectionManager.setDefaultMaxPerRoute(config.getMaxConnections());
                    connectionManager.setDefaultMaxPerRoute(config.getMaxConnectionsPerRoute());
                    RequestConfig requestConfig = RequestConfig.custom()
                            .setConnectTimeout(Timeout.ofMilliseconds(config.getConnectionTimeOut()))
                            .setResponseTimeout(Timeout.ofMilliseconds(config.getSocketTimeOut()))
                            .build();

                    DefaultHttpRequestRetryStrategy retryStrategy = new DefaultHttpRequestRetryStrategy(config.getMaxRetry(), TimeValue.ofMilliseconds(1000));

                    httpClient = HttpClients.custom()
                            .setConnectionManager(connectionManager)
                            .setDefaultRequestConfig(requestConfig)
                            .setRetryStrategy(retryStrategy)
                            .build();
                    log.info("【HttpClientUtil】HttpClient实例初始化完成。");
                }
            }
        }
        return httpClient;
    }

    public static String doGet(String url) {
        HttpGet httpGet = new HttpGet(url);
        try (CloseableHttpResponse response = getHttpClient().execute(httpGet)) {
            return handleResponse(url, response);
        } catch (IOException e) {
            log.error("【HttpClientUtil】执行GET请求时发生IO异常, URL: {}", url, e);
            return null;
        } catch (ParseException e) {
            throw new RuntimeException(e);
        }
    }

    // --- 新增的核心方法，支持传递自定义 Headers ---
    /**
     * 执行一个POST请求，可以携带自定义的HTTP Headers和流式请求体。
     * 这是功能最全的POST方法。
     *
     * @param url         请求的URL
     * @param headers     一个包含自定义请求头的Map (可以为null)
     * @param inputStream 包含请求体数据的输入流
     * @param length      数据流的长度 (-1表示未知，将使用chunked编码)
     * @return 响应体的字符串内容，或在失败时返回null
     */
    public static String doPost(String url, Map<String, String> headers, InputStream inputStream, long length) {
        HttpPost httpPost = new HttpPost(url);

        // --- 关键修改：添加 Headers ---
        // 如果传入了headers，则遍历Map并将其添加到请求中
        if (headers != null && !headers.isEmpty()) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                httpPost.addHeader(entry.getKey(), entry.getValue());
            }
        }

        // --- 处理请求体流的逻辑保持不变 ---
        if (inputStream != null) {
            InputStreamEntity reqEntity = new InputStreamEntity(inputStream, length, ContentType.APPLICATION_OCTET_STREAM);
            httpPost.setEntity(reqEntity);
        }

        try (CloseableHttpResponse response = getHttpClient().execute(httpPost)) {
            return handleResponse(url, response);
        } catch (IOException e) {
            log.error("【HttpClientUtil】执行POST请求时发生IO异常, URL: {}", url, e);
            return null;
        } catch (ParseException e) {
            throw new RuntimeException(e);
        }
    }

    // --- 将旧方法重构为对新方法的调用，以保持向后兼容 ---
    /**
     * 执行POST请求的便捷方法，不带任何自定义Headers。
     * 内部调用了支持Header的doPost方法。
     *
     * @param url         请求的URL
     * @param inputStream 包含请求体数据的输入流
     * @param length      数据流的长度
     * @return 响应体的字符串内容，或在失败时返回null
     */
    public static String doPost(String url, InputStream inputStream, long length) {
        // 调用我们新的、功能更全的 doPost 方法，headers 参数传 null
        return doPost(url, null, inputStream, length);
    }


    public static CloseableHttpResponse doGetForStream(String url) {
        HttpGet httpGet = new HttpGet(url);
        try {
            CloseableHttpClient client = getHttpClient();
            CloseableHttpResponse response = client.execute(httpGet);
            int statusCode = response.getCode();
            if (statusCode >= 200 && statusCode < 300) {
                return response;
            } else {
                log.error("【HttpClientUtil】GET(Stream)请求失败, URL: {}, 状态码: {}", url, statusCode);
                response.close();
                return null;
            }
        } catch (IOException e) {
            log.error("【HttpClientUtil】执行GET(Stream)请求时发生IO异常, URL: " + url, e);
            return null;
        }
    }

    private static String handleResponse(String url, CloseableHttpResponse response) throws IOException, ParseException {
        int statusCode = response.getCode();
        HttpEntity entity = response.getEntity();
        String responseBody = entity != null ? EntityUtils.toString(entity, StandardCharsets.UTF_8) : null;

        if (statusCode >= 200 && statusCode < 300) {
            return responseBody;
        } else {
            log.error("【HttpClientUtil】HTTP请求失败, URL: {}, 状态码: {}, 响应体: {}", url, statusCode, responseBody);
            return null;
        }
    }

    public static void shutdown() {
        if (httpClient != null) {
            log.info("【HttpClientUtil】正在关闭HttpClient实例...");
            try {
                httpClient.close();
                httpClient = null;
                log.info("【HttpClientUtil】HttpClient实例已成功关闭。");
            } catch (IOException e) {
                log.error("【HttpClientUtil】关闭HttpClient时发生异常", e);
            }
        }
    }
}