package com.ksyun.campus.metaserver.mapper;

import com.ksyun.campus.metaserver.entity.Block;
import org.apache.ibatis.annotations.*;

import java.util.List;

/**
 * 用于操作blocks表
 */
@Mapper
public interface BlockMapper {
    /**
     * @return 获取所有blocks
     */
    @Select("SELECT block_id, file_path, ds_node, file_system FROM blocks WHERE file_system = #{fileSystem} ORDER BY block_id")
    List<Block> findAll(@Param("fileSystem") String fileSystem);

    @Insert({
            "<script>" +
                    "INSERT INTO blocks (block_id, file_path, ds_node,file_system) VALUES " +
                    "<foreach collection='blocks' item='block' separator=','>" +
                    "(#{block.blockId}, #{block.filePath}, #{block.dsNode}, #{block.fileSystem})" +
                    "</foreach>" +
                    "</script>"
    })
    int batchInsert(@Param("blocks") List<Block> blocks);

    @Delete("DELETE FROM blocks WHERE (file_path = #{filePath} OR file_path LIKE #{filePathPattern}) AND file_system = #{fileSystem}")
    int deleteByFilePath(@Param("filePath") String filePath, @Param("filePathPattern") String filePathPattern, @Param("fileSystem") String fileSystem);

    @Delete("DELETE FROM blocks WHERE file_system = #{fsName} AND block_id = #{blockId} AND ds_node = #{dsNode}")
    int deleteSingle(@Param("fsName") String fsName,
                     @Param("blockId") String blockId,
                     @Param("dsNode") String dsNode);


}
