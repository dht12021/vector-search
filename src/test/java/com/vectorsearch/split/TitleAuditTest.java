package com.vectorsearch.split;

import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.split.model.DocElement;
import com.vectorsearch.split.model.DocxParseResult;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;

/**
 * 标题识别体检工具（不是单元测试，是把真实标书摊开看）。
 *
 * <p>输出两份文件到训练数据目录：</p>
 * <ol>
 *   <li>audit-elements.csv：每个段落的格式特征 + 当前判定层级，用来核对"该判标题的有没有判出来"</li>
 *   <li>audit-chunks.txt：切出来的片段清单，用来核对"切完是否合理"</li>
 * </ol>
 *
 * <p>文档不存在时自动跳过，不影响正常构建。</p>
 */
class TitleAuditTest {

    /** 训练文档路径，换文档时改这里 */
    private static final String DOC =
            "D:\\工作文档\\向量检索RAG\\训练数据\\中乌药学专业鲁班工坊共建课程.docx";

    /** 体检报告输出目录 */
    private static final String OUT = "D:\\工作文档\\向量检索RAG\\训练数据\\audit\\";

    @Test
    void auditHeadingsAndChunks() throws Exception {
        File docFile = new File(DOC);
        Assumptions.assumeTrue(docFile.exists(), "训练文档不存在，跳过体检");
        new File(OUT).mkdirs();

        SplitProperties props = new SplitProperties();
        HeadingDetector detector = new HeadingDetector();
        detector.setMaxHeadingLength(props.getMaxHeadingLength());
        DocxParser parser = new DocxParser(detector, new MarkdownTableConverter());

        DocxParseResult parsed;
        XWPFDocument document;
        try (InputStream in = new FileInputStream(docFile)) {
            document = new XWPFDocument(in);
            parsed = parser.parseDocument(document);
        }

        List<DocElement> elements = parsed.getElements();
        int headingCount = 0;
        for (DocElement element : elements) {
            if (element.isHeading()) {
                headingCount++;
            }
        }

        writeElementAudit(document, elements);
        List<ChunkDraft> chunks = new ChunkSplitter(props).split(docFile.getName(), elements);
        writeChunkAudit(chunks);

        System.out.println("[audit] body元素=" + document.getBodyElements().size()
                + " 有效元素=" + elements.size()
                + " 图片=" + parsed.getImages().size()
                + " 标题=" + headingCount
                + " 片段=" + chunks.size());
        document.close();
    }

    /** 每个段落一行：格式特征（样式/大纲/编号/加粗/字号/对齐）+ 当前判定 */
    private void writeElementAudit(XWPFDocument document, List<DocElement> elements) throws Exception {
        // 解析结果里只有 text/level，格式特征要回原文取，所以按 bodyIndex 对齐
        File out = new File(OUT + "audit-elements.csv");
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(out), StandardCharsets.UTF_8))) {
            writer.write("bodyIndex,level,chars,style,outlineLvl,ilvl,numId,bold,fontSize,align,text");
            writer.newLine();
            List<IBodyElement> body = document.getBodyElements();
            for (DocElement element : elements) {
                int idx = element.getBodyIndex();
                StringBuilder line = new StringBuilder();
                line.append(idx).append(',')
                        .append(element.getHeadingLevel()).append(',')
                        .append(element.getText() == null ? 0 : element.getText().length()).append(',');

                if (idx >= 0 && idx < body.size() && body.get(idx) instanceof XWPFParagraph) {
                    XWPFParagraph p = (XWPFParagraph) body.get(idx);
                    line.append(csv(p.getStyle())).append(',');
                    CTPPr ppr = p.getCTP() == null ? null : p.getCTP().getPPr();
                    line.append(ppr != null && ppr.isSetOutlineLvl() && ppr.getOutlineLvl().getVal() != null
                            ? ppr.getOutlineLvl().getVal().intValue() : "").append(',');
                    CTNumPr numPr = ppr != null && ppr.isSetNumPr() ? ppr.getNumPr() : null;
                    line.append(numPr != null && numPr.getIlvl() != null && numPr.getIlvl().getVal() != null
                            ? numPr.getIlvl().getVal().intValue() : "").append(',');
                    line.append(numPr != null && numPr.getNumId() != null && numPr.getNumId().getVal() != null
                            ? numPr.getNumId().getVal().toString() : "").append(',');
                    boolean bold = false;
                    int fontSize = -1;
                    for (XWPFRun run : p.getRuns()) {
                        if (run.isBold()) {
                            bold = true;
                        }
                        if (run.getFontSize() > 0) {
                            fontSize = Math.max(fontSize, run.getFontSize());
                        }
                    }
                    line.append(bold).append(',')
                            .append(fontSize > 0 ? fontSize : "").append(',')
                            .append(p.getAlignment() == null ? "" : p.getAlignment().toString()).append(',');
                } else if (idx >= 0 && idx < body.size() && body.get(idx) instanceof XWPFTable) {
                    line.append("(table),,,,,,,");
                }

                line.append(csv(element.getText() == null ? "" : head(element.getText(), 80)));
                writer.write(line.toString());
                writer.newLine();
            }
        }
    }

    /** 片段清单：序号、字数、路径、正文开头 */
    private void writeChunkAudit(List<ChunkDraft> chunks) throws Exception {
        File out = new File(OUT + "audit-chunks.txt");
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(out), StandardCharsets.UTF_8))) {
            writer.write("片段总数: " + chunks.size());
            writer.newLine();
            int totalChars = 0;
            for (ChunkDraft chunk : chunks) {
                totalChars += chunk.getCharCount();
            }
            writer.write("合计字数: " + totalChars);
            writer.newLine();
            writer.write("========================================");
            writer.newLine();
            for (ChunkDraft chunk : chunks) {
                writer.write("片" + chunk.getChunkNo()
                        + " [" + chunk.getCharCount() + "字]"
                        + " " + chunk.getChunkType()
                        + " 图" + chunk.getImageCount()
                        + " | " + chunk.getHeadingPath());
                writer.newLine();
                writer.write("  " + head(chunk.getContent(), 120).replace("\n", " / "));
                writer.newLine();
            }
        }
    }

    /** CSV 转义：逗号换行引号 */
    private String csv(String value) {
        if (value == null) {
            return "\"\"";
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private String head(String text, int limit) {
        if (text == null) {
            return "";
        }
        String flat = text.replace("\r", "").replace("\n", " ");
        return flat.length() <= limit ? flat : flat.substring(0, limit);
    }
}
