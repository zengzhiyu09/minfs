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
    @Select("SELECT path, type, size, mtime, file_system FROM inodes WHERE file_system = #{fileSystem} ORDER BY LENGTH(path)")
    List<Inode> findAllOrderedByPathLength(@Param("fileSystem") String filSystem);

    @Insert("INSERT INTO inodes (path, type, size, mtime,file_system) VALUES (#{path}, #{type}, #{size}, #{mtime}, #{fileSystem})")
    int insert(Inode inode);

    @Delete("DELETE FROM inodes WHERE (path = #{path} OR path LIKE #{pathPattern}) AND file_system = #{fileSystem}")
    int deleteByPath(@Param("path") String path, @Param("pathPattern") String pathPattern, @Param("fileSystem") String fileSystem);

    @Update("UPDATE inodes SET size = #{size}, mtime = #{mtime} WHERE path = #{path} AND file_system = #{fileSystem}")
    int update(Inode inode);
}
