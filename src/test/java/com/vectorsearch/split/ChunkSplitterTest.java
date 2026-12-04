package com.vectorsearch.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.split.model.DocElement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 切分核心逻辑单测：标题树、碎片合并、超长切分、表格片段。
 */
class ChunkSplitterTest {

    private static final String FILE_NAME = "售后服务方案.docx";

    private SplitProperties props() {
        SplitProperties props = new SplitProperties();
        props.setMinChars(80);
        props.setMaxChars(1200);
        props.setOverlapChars(120);
        props.setIncludeFileName(true);
        return props;
    }

    private static String repeat(String unit, int times) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < times; i++) {
            sb.append(unit);
        }
        return sb.toString();
    }

    @Test
    void basicHeadingTree_shouldProduceChunksWithPath() {
        List<DocElement> elements = new ArrayList<>();
        elements.add(DocElement.paragraph("1、服务期限", 3));
        elements.add(DocElement.paragraph(repeat("本项目提供自验收之日起三年的免费质保服务，质保期内免费更换配件。", 3), 0));
        elements.add(DocElement.paragraph("2、响应时效", 3));
        elements.add(DocElement.paragraph(repeat("接到报修后两小时内响应，二十四小时内到场，四十八小时内修复完毕。", 3), 0));

        List<ChunkDraft> chunks = new ChunkSplitter(props()).split(FILE_NAME, elements);

        assertEquals(2, chunks.size());
        assertEquals(1, chunks.get(0).getChunkNo());
        assertEquals("售后服务方案 > 1、服务期限", chunks.get(0).getHeadingPath());
        assertEquals("1、服务期限", chunks.get(0).getHeadingTitle());
        assertEquals("售后服务方案 > 2、响应时效", chunks.get(1).getHeadingPath());
        assertTrue(chunks.get(0).getContent().contains("三年"));
    }

    @Test
    void nestedHeading_shouldBuildFullPath() {
        List<DocElement> elements = new ArrayList<>();
        elements.add(DocElement.paragraph("1、服务内容", 3));
        elements.add(DocElement.paragraph(repeat("本章描述整体服务内容与范围。", 5), 0));
        elements.add(DocElement.paragraph("1.1 响应时效", 4));
        elements.add(DocElement.paragraph(repeat("接到报修后两小时内响应，二十四小时内到场。", 5), 0));

        List<ChunkDraft> chunks = new ChunkSplitter(props()).split(FILE_NAME, elements);

        assertEquals(2, chunks.size());
        assertEquals("售后服务方案 > 1、服务内容 > 1.1 响应时效", chunks.get(1).getHeadingPath());
    }

    @Test
    void tinySection_shouldNotMergeAcrossSection() {
        // 跨节的小片段不合并：这一节只有"详见附件。"一句，
        // 并进上一节会让它在检索结果里挂到"1、服务期限"名下，归属就错了。
        List<DocElement> elements = new ArrayList<>();
        elements.add(DocElement.paragraph("1、服务期限", 3));
        elements.add(DocElement.paragraph(repeat("本项目提供三年的免费质保服务。", 8), 0));
        elements.add(DocElement.paragraph("2、备件保障", 3));
        elements.add(DocElement.paragraph("详见附件。", 0));

        List<ChunkDraft> chunks = new ChunkSplitter(props()).split(FILE_NAME, elements);

        assertEquals(2, chunks.size(), "跨节的小片段应保留，不并入上一节");
        assertEquals("售后服务方案 > 2、备件保障", chunks.get(1).getHeadingPath());
        assertTrue(chunks.get(1).getContent().contains("详见附件"));
    }

    @Test
    void largeSection_shouldSplitWithOverlap() {
        List<DocElement> elements = new ArrayList<>();
        elements.add(DocElement.paragraph("1、售后服务承诺", 3));
        // 约 3500 字，必须被切成多片
        elements.add(DocElement.paragraph(repeat("我方承诺提供全天候服务，接到通知后立即响应并安排技术人员处理相关问题。", 100), 0));

        SplitProperties props = props();
        List<ChunkDraft> chunks = new ChunkSplitter(props).split(FILE_NAME, elements);

        assertTrue(chunks.size() >= 3, "约 3500 字至少切 3 片，实际 " + chunks.size());
        for (ChunkDraft chunk : chunks) {
            assertTrue(chunk.getCharCount() <= props.getMaxChars(), "单片段不能超过 maxChars");
            assertEquals("售后服务方案 > 1、售后服务承诺", chunk.getHeadingPath());
        }
        // 相邻片段应存在重叠，保证跨边界内容不丢
        String first = chunks.get(0).getContent();
        String second = chunks.get(1).getContent();
        int overlap = Math.min(props.getOverlapChars(), first.length());
        String expectedOverlap = first.substring(first.length() - overlap);
        assertTrue(second.startsWith(expectedOverlap), "相邻片段应保留 " + overlap + " 字重叠");
    }

    @Test
    void tableOnlySection_shouldBeTypedAsTable() {
        List<DocElement> elements = new ArrayList<>();
        elements.add(DocElement.paragraph("1、服务清单", 3));
        elements.add(DocElement.table("| 序号 | 服务项目 | 时限 |\n| --- | --- | --- |\n| 1 | 电话响应 | 2小时 |"));

        List<ChunkDraft> chunks = new ChunkSplitter(props()).split(FILE_NAME, elements);

        assertEquals(1, chunks.size());
        assertEquals(ChunkDraft.ChunkType.TABLE, chunks.get(0).getChunkType());
        // 标题归本节，正文从表格开始
        assertTrue(chunks.get(0).getContent().contains("| 序号"));
    }

    @Test
    void preambleSmall_shouldMergeIntoFirstSection() {
        List<DocElement> elements = new ArrayList<>();
        elements.add(DocElement.paragraph("本方案适用于本次项目。", 0));
        elements.add(DocElement.paragraph("1、服务期限", 3));
        elements.add(DocElement.paragraph(repeat("本项目提供三年的免费质保服务。", 8), 0));

        List<ChunkDraft> chunks = new ChunkSplitter(props()).split(FILE_NAME, elements);

        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).getContent().startsWith("本方案适用于本次项目"));
    }

    @Test
    void oversizedTable_shouldNotBeSplitByChars() {
        // 一张 1800 字的表超过 maxChars，也不能按字符切成两半——
        // 表头一断，下半片就是没有列名的裸数据，裁出来的 docx 也是半张表。
        StringBuilder table = new StringBuilder("| 序号 | 服务项目 | 时限 |\n| --- | --- | --- |\n");
        for (int i = 1; i <= 60; i++) {
            table.append("| ").append(i).append(" | 电话响应与现场处理服务项目").append(i).append(" | 2小时 |\n");
        }

        List<DocElement> elements = new ArrayList<>();
        elements.add(DocElement.paragraph("1、服务清单", 3));
        elements.add(DocElement.table(table.toString()));

        List<ChunkDraft> chunks = new ChunkSplitter(props()).split(FILE_NAME, elements);

        assertEquals(1, chunks.size(), "超长表格应独占一片，不切分");
        assertEquals(ChunkDraft.ChunkType.TABLE, chunks.get(0).getChunkType());
        String content = chunks.get(0).getContent();
        assertTrue(content.contains("| 序号 | 服务项目 | 时限 |"), "表头必须保留在片内");
        assertTrue(content.contains("| --- | --- | --- |"), "分隔行必须保留在片内");
        assertTrue(content.contains("服务项目60"), "最后一行也不能丢");
    }

    @Test
    void emptyElements_shouldProduceNoChunk() {
        List<ChunkDraft> chunks = new ChunkSplitter(props()).split(FILE_NAME, new ArrayList<DocElement>());
        assertEquals(0, chunks.size());
    }
}
