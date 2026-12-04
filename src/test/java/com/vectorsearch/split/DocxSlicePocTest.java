package com.vectorsearch.split;

import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.List;

/**
 * 一次性验证程序：验证"按元素区间从原 docx 裁剪出片段文件"的可行性。
 *
 * <p>要回答三个问题：</p>
 * <ol>
 *   <li>文档里有多少元素、多少图、多少表</li>
 *   <li>裁剪出来的文件能不能正常打开、图还在不在</li>
 *   <li>体积会不会爆（每片是否都揣着全文图片）</li>
 * </ol>
 *
 * <p>这不是正式测试，跑完就可以删。要跑：
 * {@code mvn -B test -Dtest=DocxSlicePocTest -DfailIfNoTests=false}</p>
 */
public class DocxSlicePocTest {

    private static final String SRC = "D:/工作文档/向量检索RAG/7 简单测试文档.docx";
    private static final String OUT_DIR = "D:/工作文档/向量检索RAG/poc-out";

    @Test
    public void exploreAndSlice() throws Exception {
        File src = new File(SRC);
        System.out.println("==== 原文档 " + src.getName() + "  " + (src.length() / 1024) + " KB ====");

        int total;
        int pics;
        try (XWPFDocument doc = new XWPFDocument(new FileInputStream(src))) {
            List<IBodyElement> body = doc.getBodyElements();
            total = body.size();
            pics = doc.getAllPictures().size();
            System.out.println("body 元素数 = " + total + "，包内图片 = " + pics);

            int imgInBody = 0;
            for (int i = 0; i < body.size(); i++) {
                IBodyElement e = body.get(i);
                if (e instanceof XWPFParagraph) {
                    XWPFParagraph p = (XWPFParagraph) e;
                    int picInPara = 0;
                    for (XWPFRun r : p.getRuns()) {
                        picInPara += r.getEmbeddedPictures().size();
                    }
                    imgInBody += picInPara;
                    String t = p.getText() == null ? "" : p.getText().replace("\n", " ");
                    if (t.trim().isEmpty() && picInPara == 0) {
                        continue;
                    }
                    System.out.printf("[%3d] 段落 style=%-8s 图=%d  %s%n",
                            i, p.getStyle() == null ? "-" : p.getStyle(), picInPara, cut(t, 46));
                } else if (e instanceof XWPFTable) {
                    XWPFTable tb = (XWPFTable) e;
                    String first = tb.getRows().isEmpty() ? "" : firstCellText(tb);
                    System.out.printf("[%3d] 表格 %d行      %s%n", i, tb.getRows().size(), cut(first, 46));
                }
            }
            System.out.println("正文内嵌图片出现次数 = " + imgInBody);
        }

        // 裁剪三个区间：纯文字段、含图片段、跨表格段
        File dir = new File(OUT_DIR);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        // 用正式服务裁剪，验证清理后的体积
        DocxSliceService.slice(src, 0, 5, new File(dir, "a-text.docx"));
        DocxSliceService.slice(src, 9, 12, new File(dir, "b-has-image.docx"));
        DocxSliceService.slice(src, Math.max(0, total - 8), total - 1, new File(dir, "c-tail.docx"));

        // 验证含图片段的图片关系是否还有效
        File b = new File(dir, "b-has-image.docx");
        try (XWPFDocument doc = new XWPFDocument(new FileInputStream(b))) {
            System.out.println("PIC-DOC elements=" + doc.getBodyElements().size()
                    + " pictures=" + doc.getAllPictures().size());
            int runPic = 0;
            for (IBodyElement e : doc.getBodyElements()) {
                if (e instanceof XWPFParagraph) {
                    for (XWPFRun r : ((XWPFParagraph) e).getRuns()) {
                        runPic += r.getEmbeddedPictures().size();
                    }
                }
            }
            System.out.println("PIC-RUNS = " + runPic);
            for (org.apache.poi.xwpf.usermodel.XWPFPictureData pd : doc.getAllPictures()) {
                System.out.println("PIC-FILE " + pd.getFileName() + " bytes=" + pd.getData().length);
            }
        }

        System.out.println("==== 输出体积 ====");
        for (File f : dir.listFiles()) {
            System.out.printf("%-16s %6d KB%n", f.getName(), f.length() / 1024);
        }
        System.out.println("原文档 " + (src.length() / 1024) + " KB");
    }


    private String firstCellText(XWPFTable table) {
        try {
            return table.getRow(0).getCell(0).getText();
        } catch (Exception e) {
            return "";
        }
    }

    private String cut(String s, int n) {
        if (s == null) {
            return "";
        }
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
