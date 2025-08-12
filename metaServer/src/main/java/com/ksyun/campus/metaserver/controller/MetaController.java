package com.ksyun.campus.metaserver.controller;

import com.ksyun.campus.metaserver.domain.ClusterInfo;
import com.ksyun.campus.metaserver.domain.StatInfo;
import com.ksyun.campus.metaserver.services.MetaService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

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
        if(status == null) return new ResponseEntity(HttpStatus.NOT_FOUND);
        return new ResponseEntity(status,HttpStatus.OK);
    }
    @GetMapping("/getClusterInfo")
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
        if(listdir.isEmpty()){
            log.warn("传入的路径{}不是目录类型",path);
            return new ResponseEntity(HttpStatus.NOT_FOUND);
        }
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
     * 保存文件写入成功后的元数据信息，包括文件path、size、三副本信息等
    // * @param fileSystemName
    // * @param path
     //* @param offset
    // * @param length
     * @return
     */
    @RequestMapping(value = "write")
    public ResponseEntity commitWrite() throws Exception {

        return new ResponseEntity(metaService.pickThreeDataServers(),HttpStatus.OK);
    }

    /**
     * 根据文件path查询三副本的位置，返回客户端具体ds、文件分块信息
     * @param fileSystemName
     * @param path
     * @return
     */
    @RequestMapping("open")
    public ResponseEntity open(@RequestHeader String fileSystemName,@RequestParam String path){
        return new ResponseEntity(HttpStatus.OK);
    }

    /**
     * 关闭退出进程
     */
    @RequestMapping("shutdown")
    public void shutdownServer(){
        System.exit(-1);
    }

}
