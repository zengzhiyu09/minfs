package com.ksyun.campus.metaserver.services;

import lombok.extern.slf4j.Slf4j;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.imps.CuratorFrameworkState;
import org.apache.curator.framework.recipes.cache.PathChildrenCache;
import org.apache.curator.framework.recipes.cache.PathChildrenCacheEvent;
import org.apache.zookeeper.CreateMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.stereotype.Component;
import sun.nio.ch.ThreadPool;

import javax.annotation.PreDestroy;
import java.net.InetAddress;
import java.util.Collections;
import java.util.List;

@Slf4j
@Component
public class RegistService implements ApplicationRunner {
    @Autowired
    private CuratorFramework client;
    @Autowired
    private ServletWebServerApplicationContext context;
    private PathChildrenCache nodeCache;

        // 应用关闭前执行：先停缓存，再关客户端
        @PreDestroy
        public void cleanUp() {
            try {
                // 1. 先停止PathChildrenCache，避免监听器线程继续运行
                if (nodeCache != null) {
                    nodeCache.close(); // 停止缓存，释放线程
                    log.info("PathChildrenCache已停止");
                }
                // 2. 再关闭Curator客户端
                if (client != null && client.getState() == CuratorFrameworkState.STARTED) {
                    client.close();
                    log.info("Curator客户端已关闭");
                }
            } catch (Exception e) {
                log.error("Curator资源清理失败", e);
            }
        }

        /*zk实现分布式锁，防止多实例同时更新主节点*/
private boolean tryLock(){
            try{
                client.create().withMode(CreateMode.EPHEMERAL).forPath("/lock");
            }catch (Exception e){
                return false;
            }
            return true;
}
private void unLock(){
            try{
                client.delete().forPath("/lock");
            }catch (Exception e){
            }
}
    public void registToCenter() throws Exception {
        if(client.checkExists().forPath("/minfs/metaServers")== null){
            client.create().creatingParentsIfNeeded().withMode(CreateMode.PERSISTENT).forPath("/minfs/metaServers");
        }
        if(client.checkExists().forPath("/minfs/master")== null){
            client.create().creatingParentsIfNeeded().withMode(CreateMode.PERSISTENT).forPath("/minfs/master");
        }
        String host = InetAddress.getLocalHost().getHostAddress();
        WebServer server = context.getWebServer();
        TomcatWebServer tomcatWebServer = (TomcatWebServer) server;
        int port = tomcatWebServer.getTomcat().getConnector().getLocalPort();
        nodeCache = new PathChildrenCache(client, "/minfs/metaServers",true);
        nodeCache.getListenable().addListener((client, event) -> {
            PathChildrenCacheEvent.Type type = event.getType();
            if (type == PathChildrenCacheEvent.Type.CHILD_ADDED) {
                if (tryLock()) {
                List<String> list = client.getChildren().forPath("/minfs/master");
                if (list.isEmpty()) {
                    client.create().withMode(CreateMode.EPHEMERAL).forPath("/minfs/master/" + host + ":" + port);
                    log.info("metaServer主节点变更:{}", host + ":" + port);
                }
                unLock();
                }

            } else {
                List<String> list = client.getChildren().forPath("/minfs/master");
                if(!list.isEmpty()){
                    List<String>childrens=client.getChildren().forPath("/minfs/metaServers");
                    if(childrens.contains(list.get(0))){
                        return;
                    }
                }
                if (tryLock()) {
                    if (!list.isEmpty()) {
                        client.delete().forPath("/minfs/master/" + list.get(0));
                    }
                    List<String>child=client.getChildren().forPath("/minfs/metaServers");
                    Collections.sort(child);
                    String ip = child.get(0);
                    try {
                        client.create().withMode(CreateMode.EPHEMERAL).forPath("/minfs/master/" + ip);
                    } catch (Exception e) {
                        log.error("master节点已存在");
                    }
                    log.info("metaServer主节点变更:{}", ip);
                    unLock();
                }
            }
        } );
        nodeCache.start();
        String path = "/minfs/metaServers/"+host+":" + port;
        client.create().withMode(CreateMode.EPHEMERAL).forPath(path);

    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        registToCenter();
    }


}
