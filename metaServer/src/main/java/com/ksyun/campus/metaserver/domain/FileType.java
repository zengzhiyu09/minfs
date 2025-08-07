package com.ksyun.campus.metaserver.domain;
/**
 * 文件类型的枚举。
 * 用于在 StatInfo 中明确指出一个路径代表的是文件还是目录。
 */
public enum FileType
{
    // 定义了四种类型，每种类型关联一个整数代码，便于网络传输或持久化
    Unknown(0),  // 未知类型
    Volume(1),   // 卷或命名空间根，可能未使用
    File(2),     // 普通文件
    Directory(3); // 目录

    private int code;
    FileType(int code) {
        this.code=code;
    }
    public int getCode(){
        return code;
    }
    public static FileType get(int code){
        switch (code){
            case 1:
                return Volume;
            case 2:
                return File;
            case 3:
                return Directory;
            default:
                return Unknown;
        }
    }
}
