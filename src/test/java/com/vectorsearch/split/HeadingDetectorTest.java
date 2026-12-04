package com.vectorsearch.split;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;

/**
 * 标题识别单测，覆盖三级识别规则与误判防护。
 */
class HeadingDetectorTest {

    private final HeadingDetector detector = new HeadingDetector();

    private XWPFDocument document;

    @AfterEach
    void tearDown() throws Exception {
        if (document != null) {
            document.close();
        }
    }

    private int levelOf(String text) {
        document = new XWPFDocument();
        XWPFParagraph p = document.createParagraph();
        p.createRun().setText(text);
        return detector.detect(p);
    }

    @Test
    void numberingPatterns_shouldMapToLevels() {
        assertEquals(1, levelOf("第一章 总则"));
        assertEquals(2, levelOf("一、总体要求"));
        assertEquals(3, levelOf("1、服务期限"));
        assertEquals(4, levelOf("1.1 响应时效"));
        assertEquals(5, levelOf("1.1.1 备件保障"));
        assertEquals(4, levelOf("（一）质保范围"));
        assertEquals(5, levelOf("（1）响应时限"));
        assertEquals(6, levelOf("①响应流程"));
        // "第X节"挂在章之下，是第 2 级；漏了它，整节会并进上一章
        assertEquals(2, levelOf("第四节 培训方案"));
        assertEquals(2, levelOf("第二节 商务条款差异表"));
    }

    @Test
    void styledButSentenceLike_shouldNotBeHeading() {
        // 实测坑：作者把整段正文套成 heading 1，末尾带句号的句子成了整棵标题树的根
        document = new XWPFDocument();
        XWPFParagraph p = document.createParagraph();
        p.setStyle("Heading1");
        p.createRun().setText("3.投标应答栏中应当注明具体内容以及投标文件中具体内容的位置（页码）。");
        assertEquals(0, detector.detect(p));

        XWPFDocument doc2 = new XWPFDocument();
        XWPFParagraph p2 = doc2.createParagraph();
        p2.setStyle("Heading3");
        p2.createRun().setText("本次项目实施过程中，我公司将采取如下措施以便保证平台属于高质量的软件平台：");
        assertEquals(0, detector.detect(p2));
        try {
            doc2.close();
        } catch (Exception ignored) {
            // 测试清理，忽略
        }
    }

    @Test
    void ordinarySentences_shouldNotBeHeading() {
        assertEquals(0, levelOf("本项目提供自验收之日起3年的免费质保服务。"));
        assertEquals(0, levelOf("2024年3月完成验收"));
        // 句尾带句号，明显是正文
        assertEquals(0, levelOf("1、服务期限。"));
        // 只有编号没有标题文字
        assertEquals(0, levelOf("1、"));
        // 超长，超过 maxHeadingLength（60）
        assertEquals(0, levelOf("1、这是一个写得非常冗长的所谓标题，实际上是一整段完整的正文内容，"
                + "它包含了好几个从句和补充说明，长度远远超过六十个字的阈值，因此绝对不应该被识别成标题。"));
    }

    @Test
    void autoNumbering_multiLevelList_shouldBeRecognized() {
        // 文字里没有编号，编号由 numbering.xml 生成——只有多级列表才认
        document = new XWPFDocument();
        XWPFParagraph p = document.createParagraph();
        p.createRun().setText("供货流程规划");
        CTNumPr numPr = CTNumPr.Factory.newInstance();
        numPr.addNewNumId().setVal(BigInteger.valueOf(3));
        numPr.addNewIlvl().setVal(BigInteger.valueOf(1));
        CTPPr ppr = p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
        ppr.setNumPr(numPr);

        Map<String, Integer> multiLevel = new HashMap<>();
        multiLevel.put("3", 3);
        // ilvl=1 → 第 3 级
        assertEquals(3, detector.detect(p, multiLevel));

        // 单级列表（正文里的项目符号）不认，避免把一段话切成一堆碎片
        Map<String, Integer> singleLevel = new HashMap<>();
        singleLevel.put("3", 1);
        assertEquals(0, detector.detect(p, singleLevel));

        // 没有编号上下文时也不认
        assertEquals(0, detector.detect(p, null));
    }

    @Test
    void autoNumbering_longTextOrSentenceTail_shouldNotBeHeading() {
        document = new XWPFDocument();
        XWPFParagraph p = document.createParagraph();
        p.createRun().setText("供货流程规划需要现场踏勘、制定方案、报审通过之后才能进入实施阶段。");
        CTNumPr numPr = CTNumPr.Factory.newInstance();
        numPr.addNewNumId().setVal(BigInteger.valueOf(5));
        numPr.addNewIlvl().setVal(BigInteger.ZERO);
        CTPPr ppr = p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
        ppr.setNumPr(numPr);

        Map<String, Integer> counts = new HashMap<>();
        counts.put("5", 4);
        // 末尾是句号，明显是正文
        assertEquals(0, detector.detect(p, counts));
    }

    @Test
    void styleName_shouldBeRecognized() {
        document = new XWPFDocument();
        XWPFParagraph p = document.createParagraph();
        p.setStyle("Heading2");
        p.createRun().setText("售后服务体系");
        assertEquals(2, detector.detect(p));

        XWPFDocument doc2 = new XWPFDocument();
        XWPFParagraph p2 = doc2.createParagraph();
        p2.setStyle("标题3");
        p2.createRun().setText("分层说明");
        assertEquals(3, detector.detect(p2));
        try {
            doc2.close();
        } catch (Exception ignored) {
            // 测试清理，忽略
        }
    }

    @Test
    void normalize_shouldStripInvisibleChars() {
        assertEquals("服务期限", HeadingDetector.normalize("\u3000\u200B服务期限 "));
        assertEquals("", HeadingDetector.normalize(null));
    }
}
