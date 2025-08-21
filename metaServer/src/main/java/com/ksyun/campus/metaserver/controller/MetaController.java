package com.ksyun.campus.metaserver.controller;

import com.ksyun.campus.metaserver.domain.ClusterInfo;
import com.ksyun.campus.metaserver.domain.FileType;
import com.ksyun.campus.metaserver.domain.ReplicaData;
import com.ksyun.campus.metaserver.domain.StatInfo;
import com.ksyun.campus.metaserver.services.MetaService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 对传入参数进行校验 错误默认返回404
 */
@Slf4j
@RestController("/")
public class MetaController {
    @Autowired
    private MetaService metaService;
    @RequestMapping("stats")
    public ResponseEntity stats(@RequestHeader String fileSystemName,@RequestParam String path){
        if (path == null || !path.startsWith("/")){
            log.warn("传入的路径 {} 不合法。", path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        StatInfo status = metaService.getStatus(fileSystemName, path);
        if(status == null){
            log.warn("传入的路径 {} 不存在。", path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        return new ResponseEntity(status,HttpStatus.OK);
    }
    @GetMapping("getClusterInfo")
    public ResponseEntity<ClusterInfo>getClusterInfo() throws Exception {
        return new ResponseEntity(metaService.getClusterInfo(),HttpStatus.OK);
    }

    @RequestMapping("create")
    public ResponseEntity createFile(@RequestHeader String fileSystemName, @RequestParam String path){
        if (path == null || path.equals("/") || !path.startsWith("/")){
            log.warn("传入的路径 {} 不合法。", path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        try {
            metaService.createFile(fileSystemName, path);
        } catch (Exception e) {
            log.warn("创建文件 {} 失败：{}", path, e.getMessage());
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        return new ResponseEntity(HttpStatus.OK);
    }
    @RequestMapping("mkdir")
    public ResponseEntity mkdir(@RequestHeader String fileSystemName, @RequestParam String path){
        if (path == null  || !path.startsWith("/")){
            log.warn("传入的路径 {} 不合法。", path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }else if(path.equals("/")){
            log.warn("根目录默认已存在");
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        try {
            metaService.mkdir(fileSystemName, path);
        } catch (Exception e) {
            log.warn("创建目录 {} 失败：{}", path, e.getMessage());
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        return new ResponseEntity(HttpStatus.OK);
    }

    /**
     * 返回目标文件夹下的所有文件和文件夹信息
     * @param fileSystemName 文件系统名称
     * @param path 文件夹路径
     * @return 信息列表
     */
    @RequestMapping("listdir")
    public ResponseEntity listdir(@RequestHeader String fileSystemName,@RequestParam String path){
        if (path == null || !path.startsWith("/")){
            log.warn("传入的路径 {} 不合法。", path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        List<StatInfo> listdir = metaService.listdir(fileSystemName, path);
        return new ResponseEntity(listdir,HttpStatus.OK);
    }
    @RequestMapping("delete")
    public ResponseEntity delete(@RequestHeader String fileSystemName, @RequestParam String path){
        if (path == null || path.equals("/") || !path.startsWith("/")){//根目录不允许删除
            log.warn("传入的路径 {} 不合法。", path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        try {
            metaService.delete(fileSystemName, path);
        } catch (Exception e) {
            log.warn("删除文件 {} 失败：{}", path, e.getMessage());
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        return new ResponseEntity(HttpStatus.OK);
    }
    /**
     * 为文件写入分配一个新的数据块，并返回该块的三副本存储位置。
     * 这个接口是客户端 FSOutputStream 的核心，在每次刷写数据块时调用。
     * @param fileSystemName 命名空间
     * @param path           正在写入的文件的路径
     * @return 成功则返回一个包含3个 ReplicaData 对象的列表 (200 OK)，失败则返回 500 Internal Server Error
     */
    @RequestMapping("addblock")
    public ResponseEntity<List<ReplicaData>> addBlock(@RequestHeader String fileSystemName, @RequestParam String path) {
        List<ReplicaData> newBlockReplicas;
        try {
            newBlockReplicas = metaService.addBlock(fileSystemName, path);
        } catch (Exception e) {
            log.warn("分配文件块失败：{}", e.getMessage());
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (newBlockReplicas != null && !newBlockReplicas.isEmpty()) {
            return ResponseEntity.ok(newBlockReplicas);
        } else {
            // 分配失败可能是因为没有足够的可用DataServer
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }


    /**
     * 保存文件写入成功后的元数据信息，包括文件path、size、三副本信息等
     * 当客户端完成文件写入并关闭流时，调用此接口。metaServer更新元数据的文件大小和修改时间
     * @param fileSystemName 命名空间
     * @param path 文件路径
     * @param size 文件大小（由客户端统计并上报)
     * @return 成功返回200 OK
     */
    @RequestMapping(value = "write")
    public ResponseEntity commitWrite(@RequestHeader String fileSystemName,
                                      @RequestParam String path,
                                      @RequestParam long size)  {
        if (path == null || path.equals("/") || !path.startsWith("/")){
            log.warn("传入的路径 {} 不合法。", path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }

        try {
            metaService.commitWrite(fileSystemName, path, size);
        } catch (Exception e) {
            log.warn("保存文件写入成功后的元数据信息失败：{}", e.getMessage());
            e.printStackTrace();
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
        return new ResponseEntity(HttpStatus.OK);
    }

    /**
     * 根据文件path查询三副本的位置，返回客户端具体ds、文件分块信息，对应客户端open方法
     * @param fileSystemName 命名空间
     * @param path 文件路径
     * @return 成功则返回完整的 StatInfo (200 OK)，如果路径不是文件或不存在则返回 404
     */
    @RequestMapping("open")
    public ResponseEntity<StatInfo> open(@RequestHeader String fileSystemName,@RequestParam String path){
        if (path == null || path.equals("/") || !path.startsWith("/")){
            log.warn("传入的路径 {} 不合法。", path);
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        StatInfo statInfo = metaService.getStatus(fileSystemName, path);
        if (statInfo != null && statInfo.getType() == FileType.File) {
            return ResponseEntity.ok(statInfo);
        } else {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }
    /*获取三副本分布信息*/
    @RequestMapping("getCopiesInfo")
public ResponseEntity<Map<String,List<String>>>getCopiesInfo() throws Exception {
        return ResponseEntity.ok(metaService.getCopiesInfo());
    }

    /**
     * 关闭退出进程
     */
    @RequestMapping("shutdown")
    public void shutdownServer(){
        System.exit(-1);
    }

}
