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
import java.util.List;

@Slf4j
public class EFileSystem extends FileSystem implements AutoCloseable {


    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 默认构造函数，用户的标准入口。
     */
    public EFileSystem() {
        this("default");
    }

    /**
     * 带 fileSystemName 的构造函数。
     */
    public EFileSystem(String fileSystemName) {
        this.defaultFileSystemName=fileSystemName;
    }



    /**
     * 内部辅助方法，用于获取主 MetaServer 的完整 URL。
     * @return URL字符串，或在失败时返回null
     */
    private String getMetaServerUrl() throws Exception {

        return "http://" + ZkUtil.getMaster();
    }


    public FSInputStream open(String path) throws Exception {
        log.info("正在尝试打开文件: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) {
            log.error("打开文件 '{}' 失败：无法找到主 MetaServer。", path);
            return null;
        }

        String url = metaServerUrl + "/open?path=" + path;
        String statInfoJson = HttpClientUtil.doGet(url);
        if (statInfoJson == null) {
            log.error("打开文件 '{}' 失败：无法从 MetaServer 获取文件元数据。", path);
            return null;
        }

        try {
            StatInfo statInfo = objectMapper.readValue(statInfoJson, StatInfo.class);
            if (statInfo == null || statInfo.getType() == FileType.Directory) {
                log.error("打开文件 '{}' 失败：路径不是一个文件或不存在。", path);
                return null;
            }
            log.info("成功获取文件 '{}' 的元数据，准备创建输入流。", path);
            // 将获取到的文件元数据传入 FSInputStream 的构造函数
            return new FSInputStream(statInfo);
        } catch (Exception e) {
            log.error("打开文件 '{}' 失败：解析文件元数据JSON时出错。", path, e);
            return null;
        }
    }


    public FSOutputStream create(String path) throws Exception {
        log.info("正在尝试创建文件: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) {
            log.error("创建文件 '{}' 失败：无法找到主 MetaServer。", path);
            return null;
        }

        String url = metaServerUrl + "/create?path=" + path;
        String response = HttpClientUtil.doPost(url, null, -1);

        // 假设MetaServer成功创建后，会返回一个OK或true的响应体
        if (response != null && (response.equalsIgnoreCase("true") || response.contains("OK"))) {
            log.info("成功在 MetaServer 上创建文件条目 '{}'，准备创建输出流。", path);
            // 将文件路径和 MetaServer 地址传入 FSOutputStream 的构造函数
            return new FSOutputStream(path, metaServerUrl);
        } else {
            log.error("创建文件 '{}' 失败：MetaServer 返回错误。响应: {}", path, response);
            return null;
        }
    }


    public boolean mkdir(String path) throws Exception {
        log.info("正在尝试创建目录: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return false;

        String url = metaServerUrl + "/mkdir?path=" + path;
        String response = HttpClientUtil.doPost(url, null, -1);
        boolean success = response != null && (response.equalsIgnoreCase("true") || response.contains("OK"));
        log.info("创建目录 '{}' {}", path, success ? "成功" : "失败");
        return success;
    }


    public boolean delete(String path) throws Exception {
        log.info("正在尝试删除路径: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return false;

        String url = metaServerUrl + "/delete?path=" + path;
        String response = HttpClientUtil.doPost(url, null, -1);
        boolean success = response != null && (response.equalsIgnoreCase("true") || response.contains("OK"));
        log.info("删除路径 '{}' {}", path, success ? "成功" : "失败");
        return success;
    }


    public StatInfo getFileStats(String path) throws Exception {
        log.info("正在获取路径状态: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return null;

        String url = metaServerUrl + "/getstatus?path=" + path;
        String responseJson = HttpClientUtil.doGet(url);
        if (responseJson == null) return null;

        try {
            return objectMapper.readValue(responseJson, StatInfo.class);
        } catch (Exception e) {
            log.error("解析 StatInfo JSON 失败: {}", responseJson, e);
            return null;
        }
    }


    public List<StatInfo> listFileStats(String path) throws Exception {
        log.info("正在列出目录内容: {}", path);
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return Collections.emptyList();

        String url = metaServerUrl + "/liststatus?path=" + path;
        String responseJson = HttpClientUtil.doGet(url);
        if (responseJson == null) return Collections.emptyList();

        try {
            return objectMapper.readValue(responseJson, new TypeReference<List<StatInfo>>() {});
        } catch (Exception e) {
            log.error("解析 List<StatInfo> JSON 失败: {}", responseJson, e);
            return Collections.emptyList();
        }
    }


    public ClusterInfo getClusterInfo() throws Exception {
        log.info("正在获取集群信息...");
        String metaServerUrl = getMetaServerUrl();
        if (metaServerUrl == null) return null;

        String url = metaServerUrl + "/getClusterInfo";
        String responseJson = HttpClientUtil.doGet(url);
        if (responseJson == null) return null;

        try {
            return objectMapper.readValue(responseJson, ClusterInfo.class);
        } catch (Exception e) {
            log.error("解析 ClusterInfo JSON 失败: {}", responseJson, e);
            return null;
        }
    }

    /**
     * 实现 AutoCloseable 接口，用于释放资源。
     * 当使用 try-with-resources 语法时，此方法会被自动调用。
     */

    public void close() {
        log.info("【EFileSystem】正在关闭，将销毁 ZkUtil 并关闭 HttpClient...");

        HttpClientUtil.shutdown();
    }

    public static void main(String[] args) throws Exception {
        EFileSystem eFileSystem = new EFileSystem();
        System.out.println(eFileSystem.getClusterInfo());
    }
}