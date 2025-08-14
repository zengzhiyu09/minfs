package com.ksyun.campus.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ksyun.campus.client.domain.ClusterInfo;
import com.ksyun.campus.client.domain.FileType;
import com.ksyun.campus.client.domain.StatInfo;
import com.ksyun.campus.client.util.HttpClientUtil;
import com.ksyun.campus.client.util.ZkUtil;
import lombok.extern.slf4j.Slf4j;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 分布式文件系统的客户端实现。
 * 封装了所有与后端服务（MetaServer, DataServer）的交互细节，
 * 为用户提供了一套类似标准文件系统的操作接口。
 */
@Slf4j
public class EFileSystem extends FileSystem implements AutoCloseable {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 默认构造函数，使用 "default" 作为文件系统名称。
     */
    public EFileSystem() {
        this("default");
    }

    /**
     * 带 fileSystemName 的构造函数。
     * @param fileSystemName 要操作的文件系统名称
     */
    public EFileSystem(String fileSystemName) {
        this.defaultFileSystemName = fileSystemName;
    }

    /**
     * 创建一个包含当前文件系统名称的 HTTP Headers Map。
     * @return 包含 "fileSystemName" 的 Map
     */
    private Map<String, String> createApiHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("fileSystemName", this.defaultFileSystemName);
        return headers;
    }

    /**
     * 内部辅助方法，通过 ZooKeeper 服务发现获取主 MetaServer 的 URL。
     * @return URL 字符串，如 "http://ip:port"
     * @throws Exception 如果 ZooKeeper 连接失败或找不到 Master 节点
     */
    private String getMetaServerUrl() throws Exception {
        return "http://" + ZkUtil.getMaster();
    }

    /**
     * 打开一个文件并返回一个输入流。
     * @param path 文件的完整路径
     * @return FSInputStream 用于读取文件内容，或在失败时返回 null
     */

    public FSInputStream open(String path) throws Exception {
        log.info("正在尝试打开文件: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) {
            log.error("打开文件 '{}' 失败：无法找到主 MetaServer。", path);
            return null;
        }

        String url = metaServerUrl + "/open?path=" + path;
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());

        if (!response.isSuccess()) {
            log.error("打开文件 '{}' 失败：MetaServer 返回错误 (状态码: {})", path, response.getStatusCode());
            return null;
        }

        try {
            StatInfo statInfo = objectMapper.readValue(response.getBody(), StatInfo.class);
            if (statInfo == null || statInfo.getType() == FileType.Directory) {
                log.error("打开文件 '{}' 失败：路径不是一个文件或不存在。", path);
                return null;
            }
            log.info("成功获取文件 '{}' 的元数据，准备创建输入流。", path);
            return new FSInputStream(statInfo,this.defaultFileSystemName);
        } catch (Exception e) {
            log.error("打开文件 '{}' 失败：解析文件元数据JSON时出错。响应体: '{}'", path, response.getBody(), e);
            return null;
        }
    }

    /**
     * 创建一个新文件并返回一个输出流。
     * @param path 要创建的文件的完整路径
     * @return FSOutputStream 用于写入文件内容，或在失败时返回 null
     */

    public FSOutputStream create(String path) throws Exception {
        log.info("正在尝试创建文件: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) {
            log.error("创建文件 '{}' 失败：无法找到主 MetaServer。", path);
            return null;
        }

        String url = metaServerUrl + "/create?path=" + path;
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doPostAndGetResponse(url, createApiHeaders(), null, -1);

        if (response.isSuccess()) {
            log.info("成功在 MetaServer 上创建文件条目 '{}'，准备创建输出流。", path);
            return new FSOutputStream(path, metaServerUrl,this.defaultFileSystemName);
        } else {
            log.error("创建文件 '{}' 失败：MetaServer 返回错误 (状态码: {}). 响应: {}", path, response.getStatusCode(), response.getBody());
            return null;
        }
    }

    /**
     * 创建一个目录。
     * @param path 要创建的目录的完整路径
     * @return 如果创建成功返回 true，否则返回 false
     */

    public boolean mkdir(String path) throws Exception {
        log.info("正在尝试创建目录: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return false;

        String url = metaServerUrl + "/mkdir?path=" + path;
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doPostAndGetResponse(url, createApiHeaders(), null, -1);

        boolean success = response.isSuccess();
        if (success) {
            log.info("创建目录 '{}' 成功 (状态码: {})", path, response.getStatusCode());
        } else {
            log.error("创建目录 '{}' 失败 (状态码: {})", path, response.getStatusCode());
        }
        return success;
    }

    /**
     * 删除一个文件或目录。
     * @param path 要删除的路径
     * @return 如果删除成功返回 true，否则返回 false
     */

    public boolean delete(String path) throws Exception {
        log.info("正在尝试删除路径: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return false;

        String url = metaServerUrl + "/delete?path=" + path;
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doPostAndGetResponse(url, createApiHeaders(), null, -1);

        boolean success = response.isSuccess();
        if (success) {
            log.info("删除路径 '{}' 成功 (状态码: {})", path, response.getStatusCode());
        } else {
            log.error("删除路径 '{}' 失败 (状态码: {})", path, response.getStatusCode());
        }
        return success;
    }

    /**
     * 获取指定路径（文件或目录）的元数据信息。
     * @param path 目标路径
     * @return StatInfo 对象，或在路径不存在或出错时返回 null
     */

    public StatInfo getFileStats(String path) throws Exception {
        log.info("正在获取路径状态: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return null;

        String url = metaServerUrl + "/stats?path=" + path;
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());

        if (!response.isSuccess()) {
            log.error("获取路径状态 '{}' 失败：MetaServer 返回错误 (状态码: {})", path, response.getStatusCode());
            return null;
        }

        try {
            return objectMapper.readValue(response.getBody(), StatInfo.class);
        } catch (Exception e) {
            log.error("解析 StatInfo JSON 失败: {}", response.getBody(), e);
            return null;
        }
    }

    /**
     * 列出指定目录下的所有文件和子目录的元数据信息。
     * @param path 目标目录路径
     * @return 一个 StatInfo 对象的列表，如果目录为空或出错则返回空列表
     */

    public List<StatInfo> listFileStats(String path) throws Exception {
        log.info("正在列出目录内容: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return Collections.emptyList();

        String url = metaServerUrl + "/listdir?path=" + path;
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());

        if (!response.isSuccess()) {
            log.error("列出目录内容 '{}' 失败：MetaServer 返回错误 (状态码: {})", path, response.getStatusCode());
            return Collections.emptyList();
        }

        try {
            return objectMapper.readValue(response.getBody(), new TypeReference<List<StatInfo>>() {});
        } catch (Exception e) {
            log.error("解析 List<StatInfo> JSON 失败: {}", response.getBody(), e);
            return Collections.emptyList();
        }
    }

    /**
     * 获取整个分布式文件系统的集群信息。
     * @return ClusterInfo 对象，或在出错时返回 null
     */

    public ClusterInfo getClusterInfo() throws Exception {
        log.info("正在获取集群信息...");
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return null;

        String url = metaServerUrl + "/getClusterInfo";
        HttpClientUtil.HttpResponseWrapper response = HttpClientUtil.doGetAndGetResponse(url, createApiHeaders());

        if (!response.isSuccess()) {
            log.error("获取集群信息失败：MetaServer 返回错误 (状态码: {})", response.getStatusCode());
            return null;
        }

        try {
            return objectMapper.readValue(response.getBody(), ClusterInfo.class);
        } catch (Exception e) {
            log.error("解析 ClusterInfo JSON 失败: {}", response.getBody(), e);
            return null;
        }
    }

    /**
     * 实现 AutoCloseable 接口，用于释放资源。
     * 当使用 try-with-resources 语法时，此方法会被自动调用。
     * 它会触发 HttpClient 的关闭钩子。
     */
    @Override
    public void close() {
        log.info("【EFileSystem】实例正在关闭，相关资源将通过JVM关闭钩子释放。");
        // HttpClientUtil.shutdown() 会由其内部的关闭钩子处理，这里无需显式调用。
    }

    public static void main(String[] args) throws Exception {
        EFileSystem fs = new EFileSystem();
        System.out.println(fs.getClusterInfo());
    }

    public String getDefaultFileSystemName() {
        return this.defaultFileSystemName;
    }
}