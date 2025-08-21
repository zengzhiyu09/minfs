package com.ksyun.campus.metaserver.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.classic.methods.HttpDelete;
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
import org.apache.hc.core5.http.io.entity.StringEntity;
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
    public static String doPostWithJson(String url, Map<String, String> headers, String jsonBody) {
        HttpPost httpPost = new HttpPost(url);

        // 添加请求头
        if (headers != null) {
            headers.forEach(httpPost::addHeader);
        }

        // 设置Content-Type为application/json（如果没有手动设置）
        if (headers == null || !headers.containsKey("Content-Type")) {
            httpPost.addHeader("Content-Type", "application/json");
        }

        // 设置JSON请求体
        if (jsonBody != null) {
            StringEntity stringEntity = new StringEntity(jsonBody, ContentType.APPLICATION_JSON);
            httpPost.setEntity(stringEntity);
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
    /**
     * 执行一个带有自定义请求头的 HTTP DELETE 请求。
     *
     * @param url     请求的目标URL。
     * @param headers 一个包含请求头键值对的 Map。
     * @return 服务器的响应体字符串，如果请求失败或状态码非2xx，则返回 null。
     */
    public static String doDelete(String url, Map<String, String> headers) {
        // 1. 创建 HttpDelete 请求对象
        HttpDelete httpDelete = new HttpDelete(url);

        // 2. 添加请求头
        if (headers != null && !headers.isEmpty()) {
            headers.forEach(httpDelete::addHeader);
        }

        // 3. 执行请求并处理响应
        try (CloseableHttpResponse response = getHttpClient().execute(httpDelete)) {
            // 4. 复用统一的响应处理逻辑
            return handleResponse(url, response);
        } catch (IOException e) {
            log.error("【HttpClientUtil】执行DELETE请求时发生IO异常, URL: {}", url, e);
            return null;
        } catch (ParseException e) {
            log.error("【HttpClientUtil】解析DELETE响应时发生错误, URL: {}", url, e);
            return null;
        }
    }

    /**
     * 执行一个不带任何请求体的 POST 请求。
     * 这种请求通常用于触发一个远程的动作或命令。
     *
     * @param url 请求的目标URL，所有参数都应包含在URL中。
     * @return 服务器的响应体字符串，如果请求失败或状态码非2xx，则返回 null。
     */
    public static String doPost(String url) {
        HttpPost httpPost = new HttpPost(url);
        try (CloseableHttpResponse response = getHttpClient().execute(httpPost)) {
            return handleResponse(url, response);
        } catch (IOException e) {
            log.error("【HttpClientUtil】执行POST请求时发生IO异常, URL: {}", url, e);
            return null;
        } catch (ParseException e) {
            log.error("【HttpClientUtil】解析POST响应时发生错误, URL: {}", url, e);
            return null;
        }
    }
    /**
     * 执行一个带有自定义请求头、但不带请求体的 POST 请求。
     *
     * @param url     请求的目标URL。
     * @param headers 一个包含请求头键值对的 Map。
     * @return 服务器的响应体字符串，如果请求失败或状态码非2xx，则返回 null。
     */
    public static String doPost(String url, Map<String, String> headers) {
        HttpPost httpPost = new HttpPost(url);

        if (headers != null && !headers.isEmpty()) {
            headers.forEach(httpPost::addHeader);
        }

        try (CloseableHttpResponse response = getHttpClient().execute(httpPost)) {
            return handleResponse(url, response);
        } catch (IOException e) {
            log.error("【HttpClientUtil】执行带请求头的POST时发生IO异常, URL: {}", url, e);
            return null;
        } catch (ParseException e) {
            log.error("【HttpClientUtil】解析POST响应时发生错误, URL: {}", url, e);
            return null;
        }
    }
    public static String doPost(String url, InputStream inputStream, long length) {
        HttpPost httpPost = new HttpPost(url);

        if (inputStream != null) {
            // --- 这是修复后的关键代码 ---
            // 使用新版API：InputStreamEntity(InputStream, long, ContentType)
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