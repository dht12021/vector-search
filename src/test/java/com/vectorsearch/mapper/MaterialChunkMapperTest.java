package com.vectorsearch.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vectorsearch.domain.entity.MaterialChunk;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 片段 Mapper 集成测试，直连真实库验证 SQL 是否正确。
 *
 * <p>类上的 @Transactional 保证测试结束后自动回滚，不会往业务表里留垃圾数据。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class MaterialChunkMapperTest {

    /** 测试用文件ID，取负数避免和真实数据撞号 */
    private static final long TEST_FILE_ID = -999L;

    @Autowired
    private MaterialChunkMapper materialChunkMapper;

    @Test
    void batchInsert_shouldInsertAllAndBeQueryable() {
        List<MaterialChunk> list = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            MaterialChunk chunk = new MaterialChunk();
            chunk.setFileId(TEST_FILE_ID);
            chunk.setFileName("服务质量保证.docx");
            chunk.setChunkNo(i);
            chunk.setHeadingPath("服务质量保证 > " + i + "、测试章节");
            chunk.setHeadingTitle(i + "、测试章节");
            chunk.setHeadingLevel(1);
            // 中文 + 较长正文，验证 NVARCHAR(MAX) 的写入
            chunk.setContent("这是第 " + i + " 个片段的正文，包含中文与标点，用于验证 NVARCHAR(MAX) 能否正常写入。"
                    + "重复内容用于撑长度，验证大字段参数化不报错。");
            chunk.setContentTokens("这是 第 " + i + " 个 片段 正文 包含 中文 标点");
            chunk.setContentHash(String.format("%064d", i));
            chunk.setCharCount(chunk.getContent().length());
            chunk.setEmbedding(new byte[]{1, 2, 3});
            chunk.setEmbeddingDim(3);
            chunk.setIndexStatus(0);
            chunk.setVersion(1);
            chunk.setDeleted(0);
            list.add(chunk);
        }

        int affected = materialChunkMapper.batchInsert(list);
        assertEquals(3, affected, "批量插入应影响 3 行");

        // 回查验证：中文没有乱码、路径与正文都对
        List<MaterialChunk> rows = materialChunkMapper.selectList(
                new LambdaQueryWrapper<MaterialChunk>()
                        .eq(MaterialChunk::getFileId, TEST_FILE_ID)
                        .orderByAsc(MaterialChunk::getChunkNo));

        assertEquals(3, rows.size(), "应能查回 3 条");
        MaterialChunk first = rows.get(0);
        assertNotNull(first.getId(), "自增主键应已回填");
        assertEquals("1、测试章节", first.getHeadingTitle());
        assertEquals("服务质量保证.docx", first.getFileName());
        assertEquals(true, first.getContent().contains("包含中文与标点"));
        assertEquals(true, first.getContent().contains("这是第 1 个片段"));
    }
}
