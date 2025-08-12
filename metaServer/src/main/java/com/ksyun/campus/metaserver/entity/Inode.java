package com.ksyun.campus.metaserver.entity;


import com.ksyun.campus.metaserver.domain.FileType;
import lombok.Data;

/**
 * 实体类 只用于mapper和数据库的映射
 */
@Data
public class Inode {
    private String path;
    private Integer type;
    private Long size;
    private Long mtime;
    private String fileSystem;
    private String fileUUID;

    public void setType(FileType type){
        this.type = type.getCode();
    }
    public void setType(Integer type){ this.type = type; }
}

