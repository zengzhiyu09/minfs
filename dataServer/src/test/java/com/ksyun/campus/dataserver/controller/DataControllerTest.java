package com.ksyun.campus.dataserver.controller;

import com.ksyun.campus.dataserver.services.DataService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultHandlers.print;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DataController.class)
@DisplayName("DataController 接口测试")
class DataControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private DataService dataService;

    @Test
    @DisplayName("读取存在的块应该返回200 OK和原始字节流")
    void testReadFile_WhenBlockExists_ShouldReturnOk() throws Exception {
        // --- 1. 准备 (Given) ---
        final String fileSystemName = "my-fs";
        final String blockId = "blk-123";
        final String blockContent = "这是数据块的内容";
        // 确保源字节流是UTF-8编码
        final byte[] blockBytes = blockContent.getBytes("UTF-8");
        final InputStream inputStream = new ByteArrayInputStream(blockBytes);

        given(dataService.readBlock(eq(fileSystemName), eq(blockId))).willReturn(inputStream);

        // --- 2. 执行 (When) & 3. 断言 (Then) ---
        mockMvc.perform(MockMvcRequestBuilders.get("/read")
                        .header("X-FileSystem-Name", fileSystemName)
                        .param("blockId", blockId))
                .andDo(print())
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                // --- 这是最终的、正确的断言方式 ---
                // 直接比较响应体的字节数组，完全绕过字符编码问题
                .andExpect(content().bytes(blockBytes));

        // 验证交互
        verify(dataService).readBlock(eq(fileSystemName), eq(blockId));
    }

    @Test
    @DisplayName("读取不存在的块应该返回404 Not Found")
    void testReadFile_WhenBlockNotExists_ShouldReturnNotFound() throws Exception {
        final String fileSystemName = "my-fs";
        final String blockId = "non-existent-block";

        given(dataService.readBlock(eq(fileSystemName), eq(blockId))).willReturn(null);

        mockMvc.perform(MockMvcRequestBuilders.get("/read")
                        .header("X-FileSystem-Name", fileSystemName)
                        .param("blockId", blockId))
                .andDo(print())
                .andExpect(status().isNotFound());

        verify(dataService).readBlock(eq(fileSystemName), eq(blockId));
    }

    @Test
    @DisplayName("写入块成功（无转发）应该返回200 OK和'true'")
    void testWriteFile_Success_NoForwarding() throws Exception {
        final String fileSystemName = "my-fs";
        final String blockId = "blk-new";
        final String contentToWrite = "这是要写入的新数据";

        given(dataService.writeBlock(eq(fileSystemName), eq(blockId), any(InputStream.class), eq(-1L))).willReturn(true);

        mockMvc.perform(MockMvcRequestBuilders.post("/write")
                        .header("X-FileSystem-Name", fileSystemName)
                        .param("blockId", blockId)
                        .content(contentToWrite.getBytes("UTF-8")))
                .andDo(print())
                .andExpect(status().isOk())
                // 对于返回"true"这种纯ASCII字符串的，用string()比较是安全的
                .andExpect(content().string("true"));

        verify(dataService).writeBlock(eq(fileSystemName), eq(blockId), any(InputStream.class), eq(-1L));
        verify(dataService, never()).deleteBlock(any(), any());
    }

    @Test
    @DisplayName("写入块失败时应该返回500错误和'false'")
    void testWriteFile_WhenLocalWriteFails_ShouldReturnError() throws Exception {
        final String fileSystemName = "my-fs";
        final String blockId = "blk-fail";
        final String contentToWrite = "这些数据将会写入失败";

        given(dataService.writeBlock(eq(fileSystemName), eq(blockId), any(InputStream.class), eq(-1L))).willReturn(false);

        mockMvc.perform(MockMvcRequestBuilders.post("/write")
                        .header("X-FileSystem-Name", fileSystemName)
                        .param("blockId", blockId)
                        .content(contentToWrite.getBytes("UTF-8")))
                .andDo(print())
                .andExpect(status().isInternalServerError())
                .andExpect(content().string("false"));

        verify(dataService).deleteBlock(eq(fileSystemName), eq(blockId));
    }
}