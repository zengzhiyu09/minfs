package com.ksyun.campus.metaserver.mapper;

import com.ksyun.campus.metaserver.entity.Inode;
import org.apache.ibatis.annotations.*;

import java.util.List;

/**
 * 用于操作 inodes 表
 */

@Mapper
public interface InodeMapper {
    /**
     * 按路径由短到长返回所有 inode
     */
    @Select("SELECT path, type, size, mtime FROM inodes ORDER BY LENGTH(path)")
    List<Inode> findAllOrderedByPathLength();

    @Insert("INSERT INTO inodes (path, type, size, mtime) VALUES (#{path}, #{type}, #{size}, #{mtime})")
    int insert(Inode inode);

    @Delete("DELETE FROM inodes WHERE path = #{path} OR path LIKE #{pathPattern}")
    int deleteByPath(@Param("path") String path, @Param("pathPattern") String pathPattern);

    @Update("UPDATE inodes SET size = #{size}, mtime = #{mtime} WHERE path = #{path}")
    int update(Inode inode);
}
