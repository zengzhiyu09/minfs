package com.ksyun.campus.client.util;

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
import java.util.concurrent.TimeUnit;

@Slf4j
public class HttpClientUtil {

    private static volatile CloseableHttpClient httpClient = null;

    // --- 1. 定义响应包装类 ---
    /**
     * 内部类，用于封装HTTP响应的状态码和响应体。
     */
    public static class HttpResponseWrapper {
        private final int statusCode;
        private final String body;

        public HttpResponseWrapper(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body;
        }

        public int getStatusCode() { return statusCode; }
        public String getBody() { return body; }
        public boolean isSuccess() { return statusCode >= 200 && statusCode < 300; }
    }

    private HttpClientUtil() {}

    private static CloseableHttpClient getHttpClient() {
        if (httpClient == null) {
            synchronized (HttpClientUtil.class) {
                if (httpClient == null) {
                    log.info("【HttpClientUtil】HttpClient实例尚未创建，正在进行首次初始化...");
                    HttpClientConfig config = new HttpClientConfig();

                    PoolingHttpClientConnectionManager connectionManager = new PoolingHttpClientConnectionManager();
                    connectionManager.setMaxTotal(config.getMaxConnections());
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

                    Runtime.getRuntime().addShutdownHook(new Thread(HttpClientUtil::shutdown));

                    log.info("【HttpClientUtil】HttpClient实例初始化完成。");
                }
            }
        }
        return httpClient;
    }

    // --- 2. 统一的响应处理逻辑 ---
    private static HttpResponseWrapper handleResponseToWrapper(String url, CloseableHttpResponse response) throws IOException, ParseException {
        int statusCode = response.getCode();
        HttpEntity entity = response.getEntity();
        String body = (entity != null) ? EntityUtils.toString(entity, StandardCharsets.UTF_8) : "";

        if (! (statusCode >= 200 && statusCode < 300) ) {
            log.error("【HttpClientUtil】HTTP请求失败, URL: {}, 状态码: {}, 响应体: {}", url, statusCode, body);
        }

        return new HttpResponseWrapper(statusCode, body);
    }

    // --- 3. 新的、推荐使用的方法，返回 HttpResponseWrapper ---

    /**
     * (新) 执行GET请求，并返回一个包含状态码和响应体的包装对象。
     */
    public static HttpResponseWrapper doGetAndGetResponse(String url, Map<String, String> headers) {
        HttpGet httpGet = new HttpGet(url);
        if (headers != null && !headers.isEmpty()) {
            headers.forEach(httpGet::addHeader);
        }

        try (CloseableHttpResponse response = getHttpClient().execute(httpGet)) {
            return handleResponseToWrapper(url, response);
        } catch (IOException | ParseException e) {
            log.error("【HttpClientUtil】执行GET请求时发生严重异常, URL: {}", url, e);
            return new HttpResponseWrapper(500, e.getMessage());
        }
    }

    /**
     * (新) 执行POST请求，并返回一个包含状态码和响应体的包装对象。
     */
    public static HttpResponseWrapper doPostAndGetResponse(String url, Map<String, String> headers, InputStream inputStream, long length) {
        HttpPost httpPost = new HttpPost(url);
        if (headers != null && !headers.isEmpty()) {
            headers.forEach(httpPost::addHeader);
        }

        if (inputStream != null) {
            InputStreamEntity reqEntity = new InputStreamEntity(inputStream, length, ContentType.APPLICATION_OCTET_STREAM);
            httpPost.setEntity(reqEntity);
        }
        long startTime = System.nanoTime(); // 使用纳秒计时更精确
        log.info("==> HTTP POST [START] URL: {}", url);
        // 为了安全和简洁，可以只在DEBUG级别打印完整的Headers和Body信息
        log.info("==> HTTP POST Headers: {}", headers);
        log.info("==> HTTP POST Body Length: {}", length);

        try (CloseableHttpResponse response = getHttpClient().execute(httpPost)) {
            HttpResponseWrapper wrapper = handleResponseToWrapper(url, response); // 这个方法内部已经有失败日志了

            // --- 【新增】成功返回日志 ---
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTime);
            log.info("<== HTTP POST [SUCCESS] URL: {}, Status: {}, Duration: {}ms",
                    url, wrapper.getStatusCode(), durationMs);
            log.info("<== HTTP POST Response Body: {}", wrapper.getBody());
            return wrapper;
        } catch (IOException | ParseException e) {
            log.error("【HttpClientUtil】执行POST请求时发生严重异常, URL: {}", url, e);
            return new HttpResponseWrapper(500, e.getMessage());
        }
    }

    // --- 4. 保留旧方法，并将其重构为调用新方法，以实现向后兼容 ---

    /**
     * (旧, 已重构) 执行GET请求，直接返回响应体字符串。
     * @return 成功时返回响应体字符串，失败时返回null。
     */
    public static String doGet(String url, Map<String, String> headers) {
        HttpResponseWrapper wrapper = doGetAndGetResponse(url, headers);
        // 只有在请求成功时才返回body，否则返回null，保持旧的行为
        return wrapper.isSuccess() ? wrapper.getBody() : null;
    }

    public static String doGet(String url) {
        return doGet(url, null);
    }

    /**
     * (旧, 已重构) 执行POST请求，直接返回响应体字符串。
     * @return 成功时返回响应体字符串，失败时返回null。
     */
    public static String doPost(String url, Map<String, String> headers, InputStream inputStream, long length) {
        HttpResponseWrapper wrapper = doPostAndGetResponse(url, headers, inputStream, length);
        return wrapper.isSuccess() ? wrapper.getBody() : null;
    }

    public static String doPost(String url, InputStream inputStream, long length) {
        return doPost(url, null, inputStream, length);
    }

    // --- 5. 用于流式处理的特殊方法 ---

    /**
     * 发送GET请求并返回一个可关闭的HTTP响应对象，用于需要直接处理响应流的场景 (如FSInputStream)。
     * @param url 请求的URL
     * @param headers 自定义的HTTP Headers (可以为null)
     * @return 成功时返回 CloseableHttpResponse，失败时返回null。**调用者有责任关闭此响应。**
     */
    public static CloseableHttpResponse doGetForStream(String url, Map<String, String> headers) {
        HttpGet httpGet = new HttpGet(url);
        if (headers != null && !headers.isEmpty()) {
            headers.forEach(httpGet::addHeader);
        }
        try {
            CloseableHttpResponse response = getHttpClient().execute(httpGet);
            if (response.getCode() >= 200 && response.getCode() < 300) {
                return response;
            } else {
                log.error("【HttpClientUtil】GET(Stream)请求失败, URL: {}, 状态码: {}", url, response.getCode());
                response.close(); // 请求失败，必须关闭响应以释放连接
                return null;
            }
        } catch (IOException e) {
            log.error("【HttpClientUtil】执行GET(Stream)请求时发生IO异常, URL: {}", url, e);
            return null;
        }
    }

    public static void shutdown() {
        if (httpClient != null) {
            synchronized (HttpClientUtil.class) {
                if (httpClient != null) {
                    log.info("【HttpClientUtil】正在关闭HttpClient实例...");
                    try {
                        httpClient.close();
                    } catch (IOException e) {
                        log.error("【HttpClientUtil】关闭HttpClient时发生异常", e);
                    } finally {
                        httpClient = null;
                    }
                }
            }
        }
    }
}