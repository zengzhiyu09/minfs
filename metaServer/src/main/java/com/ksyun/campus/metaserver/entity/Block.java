package com.ksyun.campus.metaserver.entity;

import lombok.Data;

/**
 * 实体类 只用于mapper和数据库的映射
 */
@Data
public class Block {
    private String blockId;
    private String filePath;
    private String dsNode;
    private String fileSystem;
}

