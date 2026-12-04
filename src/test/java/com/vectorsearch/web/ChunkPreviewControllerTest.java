package com.vectorsearch.web;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 切分预览接口测试。
 *
 * <p>另外会把生成的示例 docx 落到 target/sample-docx 下，方便手工用 curl 再验一次。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ChunkPreviewControllerTest {

    private static final String DOCX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    @Autowired
    private MockMvc mockMvc;

    /** 生成一份内容足够长的示例文档（保证每个章节都超过最小片段阈值） */
    private byte[] buildDocxBytes() throws Exception {
        try (XWPFDocument doc = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {

            XWPFParagraph h = doc.createParagraph();
            h.setStyle("Heading1");
            h.createRun().setText("售后服务方案");

            XWPFParagraph p1 = doc.createParagraph();
            p1.createRun().setText("1、服务期限");
            XWPFParagraph b1 = doc.createParagraph();
            b1.createRun().setText("本项目提供自验收之日起 3 年的免费质保服务，质保期内免费更换损坏配件，"
                    + "并提供每年不少于 4 次的巡检服务，巡检完成后出具书面报告。质保期内因产品质量问题导致的停机，"
                    + "我方承担全部维修费用，确保系统可用率不低于 99%。");

            XWPFTable table = doc.createTable(2, 3);
            fill(table.getRow(0), "序号", "服务项目", "响应时限");
            fill(table.getRow(1), "1", "电话响应", "2 小时内");

            XWPFParagraph p2 = doc.createParagraph();
            p2.createRun().setText("2、响应时效");
            XWPFParagraph b2 = doc.createParagraph();
            b2.createRun().setText("接到报修后 2 小时内响应，24 小时内到场，48 小时内修复完毕；"
                    + "重大故障 4 小时内给出处置方案，故障期间提供临时替代方案，确保业务不中断。"
                    + "7×24 小时值班电话与在线工单双通道受理。");

            doc.write(out);
            return out.toByteArray();
        }
    }

    private void fill(XWPFTableRow row, String... values) {
        for (int i = 0; i < values.length; i++) {
            row.getCell(i).setText(values[i]);
        }
    }

    @Test
    void preview_shouldReturnChunksAndReport() throws Exception {
        byte[] docx = buildDocxBytes();
        MockMultipartFile file = new MockMultipartFile("file", "售后服务方案.docx", DOCX_CONTENT_TYPE, docx);

        mockMvc.perform(multipart("/api/chunk/preview").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.totalChunks").value(greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.data.chunks[0].headingPath").isNotEmpty())
                .andExpect(jsonPath("$.data.headingCoveragePercent").value(greaterThanOrEqualTo(50)));
    }

    @Test
    void preview_shouldRejectDocFile() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "老格式.doc", "application/msword", new byte[]{1, 2, 3});
        mockMvc.perform(multipart("/api/chunk/preview").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1));
    }

    @Test
    void previewBatch_shouldGenerateReportFile(@TempDir Path tempDir) throws Exception {
        File docx = tempDir.resolve("售后服务方案.docx").toFile();
        Files.write(docx.toPath(), buildDocxBytes());

        mockMvc.perform(multipart("/api/chunk/preview/batch")
                        .param("directory", tempDir.toAbsolutePath().toString())
                        .param("previewSize", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isNotEmpty());
    }

    @Test
    void sampleDocx_shouldBeWrittenForManualCurl() throws Exception {
        File dir = new File("target/sample-docx");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建示例目录：" + dir.getAbsolutePath());
        }
        Files.write(new File(dir, "售后服务方案.docx").toPath(), buildDocxBytes());
    }
}
