package com.ksyun.campus.metaserver.domain;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor // 自动生成包含所有字段的构造函数
public class FileNodeContext {
    private final FileNode fileNode;
    private final String fileSystemName;
}