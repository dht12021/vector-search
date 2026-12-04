package com.vectorsearch.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.split.model.DocElement;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.poi.xwpf.usermodel.Document;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.junit.jupiter.api.Test;

/**
 * 解析 + 切分集成测试：用 POI 现场生成一份 docx，走完整链路。
 */
class DocxParserTest {

    private static final String FILE_NAME = "售后服务方案.docx";

    /** 生成一份结构接近真实方案的 docx */
    private XWPFDocument buildDocx() {
        XWPFDocument doc = new XWPFDocument();

        // 一级标题（用样式名，模拟 Word 里的“标题 1”）
        XWPFParagraph h1 = doc.createParagraph();
        h1.setStyle("Heading1");
        XWPFRun r1 = h1.createRun();
        r1.setText("售后服务方案");

        XWPFParagraph p = doc.createParagraph();
        p.createRun().setText("1、服务期限");
        XWPFParagraph body1 = doc.createParagraph();
        body1.createRun().setText("本项目提供自验收之日起 3 年的免费质保服务，质保期内免费更换损坏配件，"
                + "并提供每年不少于 4 次的巡检服务，巡检完成后出具书面报告。质保期内因产品质量问题导致的停机，"
                + "我方承担全部维修费用并赔偿相应损失，确保系统可用率不低于 99%。");

        // 表格：必须整体进入片段，不能拆
        XWPFTable table = doc.createTable(3, 3);
        fill(table.getRow(0), "序号", "服务项目", "响应时限");
        fill(table.getRow(1), "1", "电话响应", "2 小时内");
        fill(table.getRow(2), "2", "现场到场", "24 小时内");

        XWPFParagraph p2 = doc.createParagraph();
        p2.createRun().setText("2、响应时效");
        XWPFParagraph body2 = doc.createParagraph();
        body2.createRun().setText("接到报修后 2 小时内响应，24 小时内到场，48 小时内修复完毕；"
                + "重大故障 4 小时内给出处置方案，并在故障期间提供临时替代方案，"
                + "确保业务不中断。7×24 小时值班电话与在线工单双通道受理，响应过程全程留痕。");

        XWPFParagraph p3 = doc.createParagraph();
        p3.createRun().setText("3、备件保障");
        XWPFParagraph body3 = doc.createParagraph();
        body3.createRun().setText("在西安、成都设立备件库，常用备件库存率不低于 95%，"
                + "紧急备件可在 8 小时内调拨到位；备件库每季度盘点一次，缺货预警提前 30 天触发。");

        return doc;
    }

    private void fill(XWPFTableRow row, String... values) {
        for (int i = 0; i < values.length; i++) {
            row.getCell(i).setText(values[i]);
        }
    }

    @Test
    void parse_shouldKeepDocumentOrderAndConvertTable() throws Exception {
        DocxParser parser = new DocxParser(new HeadingDetector(), new MarkdownTableConverter());
        try (XWPFDocument doc = buildDocx()) {
            List<DocElement> elements = parser.parse(doc);

            assertTrue(elements.size() >= 7, "应解析出标题、正文与表格，实际 " + elements.size());
            // 第 1 个元素是标题，且被识别为 1 级
            assertEquals(DocElement.Type.PARAGRAPH, elements.get(0).getType());
            assertEquals(1, elements.get(0).getHeadingLevel());
            // 表格必须出现在“1、服务期限”之后、“2、响应时限”之前（保持文档顺序）
            int tableIndex = -1;
            int title2Index = -1;
            for (int i = 0; i < elements.size(); i++) {
                DocElement e = elements.get(i);
                if (e.isTable() && tableIndex < 0) {
                    tableIndex = i;
                }
                if (e.getText().equals("2、响应时效")) {
                    title2Index = i;
                }
            }
            assertTrue(tableIndex > 0 && title2Index > tableIndex, "表格应位于两个标题之间");
            // 表格已转 Markdown
            String markdown = elements.get(tableIndex).getText();
            assertNotNull(markdown);
            assertTrue(markdown.startsWith("| 序号"), "表格应转成 Markdown，实际：" + markdown);
            assertTrue(markdown.contains("24 小时内"));
        }
    }

    @Test
    void splitService_shouldProduceExpectedChunks() throws Exception {
        SplitProperties props = new SplitProperties();
        props.setMinChars(80);
        props.setMaxChars(1200);
        props.setOverlapChars(120);
        props.setIncludeFileName(true);

        ChunkSplitService service = new ChunkSplitService(props);
        DocxParser parser = new DocxParser(new HeadingDetector(), new MarkdownTableConverter());

        try (XWPFDocument doc = buildDocx()) {
            List<DocElement> elements = parser.parse(doc);
            SplitResult result = service.splitElements(FILE_NAME, elements);

            List<ChunkDraft> chunks = result.getChunks();
            assertTrue(chunks.size() >= 2, "至少应有 2 个片段，实际 " + chunks.size());

            // 标题路径应带文件名根节点
            assertTrue(chunks.get(0).getHeadingPath().startsWith("售后服务方案 > "),
                    "路径实际：" + chunks.get(0).getHeadingPath());

            // 找“响应时效”这一节，正文里应有 48 小时
            ChunkDraft responseChunk = null;
            for (ChunkDraft c : chunks) {
                if (c.getHeadingPath().contains("2、响应时效")) {
                    responseChunk = c;
                }
            }
            assertNotNull(responseChunk, "应存在响应时效片段");
            assertTrue(responseChunk.getContent().contains("48 小时内修复"));

            // 报告指标可读
            org.junit.jupiter.api.Assertions.assertNotNull(result.getReport().summary());
        }
    }

    /**
     * 回归测试：文档里带"高压缩比"内嵌矢量图时，不能被 POI 的 Zip bomb 保护误杀。
     *
     * <p>真实案例（伽玛刀项目 docx）里 word/media/image357.emf 解压 104KB、压缩后 867 字节，
     * 压缩比 0.008，低于 POI 默认 1% 阈值，直接抛 Zip bomb detected。
     * 这里用 300KB 重复字节造一张同等量级的 EMF，压缩比约 0.001，
     * 用来验证 DocxParser 里把阈值降到 0.1% 之后能正常解析。</p>
     */
    @Test
    void parse_shouldSurviveHighlyCompressedEmbeddedMedia() throws Exception {
        byte[] emf = new byte[300 * 1024];
        Arrays.fill(emf, (byte) 'A');

        byte[] docxBytes;
        try (XWPFDocument doc = buildDocx()) {
            doc.addPictureData(emf, Document.PICTURE_TYPE_EMF);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.write(out);
            docxBytes = out.toByteArray();
        }

        DocxParser parser = new DocxParser(new HeadingDetector(), new MarkdownTableConverter());
        List<DocElement> elements;
        try (XWPFDocument reopened = new XWPFDocument(new ByteArrayInputStream(docxBytes))) {
            elements = parser.parse(reopened);
        }
        assertTrue(elements.size() >= 7, "含高压缩比内嵌图的文档也应能正常解析，实际元素数 " + elements.size());
    }

    @Test
    void tableConverter_shouldEscapePipesAndNewlines() {        MarkdownTableConverter converter = new MarkdownTableConverter();
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("项目|名称");
            table.getRow(0).getCell(1).setText("说明");
            table.getRow(1).getCell(0).setText("第一行\n第二行");
            table.getRow(1).getCell(1).setText("值");

            String markdown = converter.convert(table);
            assertTrue(markdown.contains("项目\\|名称"), "竖线应转义");
            assertTrue(markdown.contains("第一行 第二行"), "单元格内换行应压平");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
