package com.ksyun.campus.metaserver.mapper;

import com.ksyun.campus.metaserver.entity.Block;
import org.apache.ibatis.annotations.*;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 用于操作blocks表
 */
@Mapper
public interface BlockMapper {
    /**
     * @return 获取所有blocks
     */
    @Select("SELECT block_id, file_path, ds_node FROM blocks")
    List<Block> findAll();

    @Insert({
        "<script>",
        "INSERT INTO blocks (block_id, file_path, ds_node) VALUES ",
        "<foreach collection='blocks' item='block' separator=','>",
        "(#{block.blockId}, #{block.filePath}, #{block.dsNode})",
        "</foreach>",
        "</script>"
    })
    int batchInsert(@Param("blocks") List<Block> blocks);

    @Delete("DELETE FROM blocks WHERE file_path = #{filePath} OR file_path LIKE #{filePathPattern}")
    int deleteByFilePath(@Param("filePath") String filePath, @Param("filePathPattern") String filePathPattern);
}
