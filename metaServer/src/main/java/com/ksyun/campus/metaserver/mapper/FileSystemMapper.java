package com.ksyun.campus.metaserver.mapper;

import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface FileSystemMapper {

    @Insert("INSERT INTO filesystems (name) VALUES (#{name})")
    int insert(@Param("name") String name);

    @Select("SELECT name FROM filesystems ORDER BY id")
    List<String> findAll();

    @Select("SELECT COUNT(*) FROM filesystems WHERE name = #{name}")
    int exists(@Param("name") String name);

    @Delete("DELETE FROM filesystems WHERE name = #{name}")
    int deleteByName(@Param("name") String name);

    @Select("SELECT COUNT(*) FROM filesystems")
    int count();
}
