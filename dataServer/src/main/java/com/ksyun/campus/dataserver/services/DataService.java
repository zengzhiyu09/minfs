package com.ksyun.campus.dataserver.services;

import java.io.InputStream;
import java.util.List;

/**
 * DataService 接口，定义了数据块在本地磁盘上的核心操作。
 */
public interface DataService {

    /**
     * 将一个数据流写入到本地磁盘，以 blockId 为名。
     * @param blockId 数据块的唯一ID
     * @param inputStream 包含数据块内容的输入流
     * @param length 数据的长度
     * @return 写入成功返回 true，否则返回 false
     */
    boolean writeBlock(String fileSystemName,String blockId, InputStream inputStream, long length);

    /**
     * 从本地磁盘读取一个数据块。
     * @param blockId 要读取的数据块的ID
     * @return 包含数据块内容的输入流；如果块不存在或读取失败，则返回 null。
     *         调用者有责任关闭此输入流。
     */
    InputStream readBlock(String fileSystemName,String blockId);

    /**
     * 从本地磁盘删除一个数据块。
     * @param blockId 要删除的数据块的ID
     * @return 删除成功或文件本就不存在时返回 true，否则返回 false
     */
    boolean deleteBlock(String fileSystemName,String blockId);

    /**
     * 批量删除数据块
     * @param fileSystemName 命名系统
     * @param blockIds 数据块ID列表
     * @return 批量删除结果
     */
    LocalDataService.BatchDeleteResult deleteBlocks(String fileSystemName, List<String> blockIds);
}