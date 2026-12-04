package com.vectorsearch.split;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;

/**
 * 标题识别器。
 *
 * <p>三级识别，前者不命中才退到后者：</p>
 * <ol>
 *   <li>段落大纲级别（Word 的“标题1/2/3”样式本质就是设置了这个属性）</li>
 *   <li>段落样式名/ID（Heading 1..9、标题 1..9）</li>
 *   <li>正文首部编号正则（兼容手动敲编号的文档）</li>
 * </ol>
 *
 * <p>兜底正则会额外做“长度/句尾标点”校验，避免把“2024年3月完成验收。”这类
 * 以数字开头的普通句子误判成标题。</p>
 */
public class HeadingDetector {

    /** 一段文字被认定为标题的最大长度，超过基本都是正文 */
    private int maxHeadingLength = 60;

    /** 靠自动编号判标题时，正文段落的字数上限（编号自动生成，文字里没有编号可依，只能靠"短"来兜） */
    private static final int AUTO_NUM_MAX_LEN = 60;

    /** "第X章 / 第X编 / 第X篇 / 第X部分" —— 顶级 */
    private static final Pattern CHAPTER =
            Pattern.compile("^第[一二三四五六七八九十百零〇0-9]{1,8}(章|编|篇|部分)");

    /** "第X节 / 第X讲" —— 挂在章之下。实测标书里"第四节 培训方案"没被认出来，
        因为它 style 为空、又没有"一、"的编号，整节并进了上一章 */
    private static final Pattern SECTION =
            Pattern.compile("^第[一二三四五六七八九十百零〇0-9]{1,8}(节|讲)");

    /** “一、”“十二、” */
    private static final Pattern CN_ORDINAL = Pattern.compile("^[一二三四五六七八九十]{1,4}[、.．]");

    /** “1.1”“1.2.3” 多级点号 */
    private static final Pattern DOTTED = Pattern.compile("^(\\d{1,2}(?:[.．]\\d{1,2}){1,6})");

    /** “1、”“2.” 单级阿拉伯数字（后面不能紧跟数字，否则是多级点号） */
    private static final Pattern ARABIC = Pattern.compile("^(\\d{1,2})[、.．](?!\\d)");

    /** “（一）”“(二)” */
    private static final Pattern CN_PAREN = Pattern.compile("^[（(][一二三四五六七八九十]{1,4}[）)](?!\\d)");

    /** “（1）”“(2)” */
    private static final Pattern NUM_PAREN = Pattern.compile("^[（(](\\d{1,2})[）)]");

    /** “①”“⑩” 带圈数字 */
    private static final Pattern CIRCLED = Pattern.compile("^[\u2460-\u2473]");

    /** 样式名/样式ID：Heading1、"标题 1"、"标题2" */
    private static final Pattern STYLE_NAME = Pattern.compile("(?i)(?:heading|标题|head)\\s*([1-9])");

    /** 标题末尾不应出现的句读符号（冒号也算：正文里的引导句几乎都以"："收尾） */
    private static final String FORBIDDEN_TAIL = "。！？；，,;：:";

    /**
     * 识别一个段落的标题级别（不带自动编号上下文）。
     *
     * @param paragraph 段落
     * @return 1~9 表示标题层级；0 表示正文
     */
    public int detect(XWPFParagraph paragraph) {
        return detect(paragraph, null);
    }

    /**
     * 识别一个段落的标题级别。
     *
     * @param paragraph       段落
     * @param numLevelCounts  文档内每个自动编号 numId 用到了几个层级（null 表示不做自动编号判定）
     * @return 1~9 表示标题层级；0 表示正文
     */
    public int detect(XWPFParagraph paragraph, Map<String, Integer> numLevelCounts) {
        String text = normalize(paragraph.getText());
        if (text.isEmpty()) {
            return 0;
        }

        // 0. 全局闸门：超过 maxHeadingLength 一律不是标题，不管它套了什么样式。
        //    实测一份标书，作者把 167 字、154 字的正文段落全都套成了"标题 3"，
        //    只看样式就会把这些整段正文判成标题，那一节被切成十几个碎片，
        //    层级也全乱。样式、大纲级别都能被"粘贴带样式"骗到，只有长度骗不了。
        if (text.length() > maxHeadingLength) {
            return 0;
        }
        // 0.1 末尾是句读的也不是标题。实测一份标书里"3.投标应答栏中应当注明具体内容
        //     以及投标文件中具体内容的位置（页码）。"被套了 heading 1，成了整棵标题树的
        //     根，后面几十片全挂在它下面。真标题几乎不会以句号结尾，这条比长度更管用。
        if (FORBIDDEN_TAIL.indexOf(text.charAt(text.length() - 1)) >= 0) {
            return 0;
        }

        // 1. 大纲级别（最可靠，由 Word 的标题样式产生）
        int outlineLevel = detectByOutlineLevel(paragraph);
        if (outlineLevel > 0) {
            return outlineLevel;
        }

        // 2. 样式名 / 样式ID
        int styleLevel = detectByStyle(paragraph);
        if (styleLevel > 0) {
            return styleLevel;
        }

        // 3. 正文里自带编号（手敲的"一、""（1）"）
        int numbered = detectByNumbering(text);
        if (numbered > 0) {
            return numbered;
        }

        // 4. 自动编号：文字里没有编号，目录顺序由 numbering.xml 决定
        return detectByAutoNumbering(paragraph, text, numLevelCounts);
    }

    /**
     * 靠 Word 自动编号（numPr）推断层级。
     *
     * <p>为什么必须有这一条：标书里大量用"自动编号"，段落的可见编号不在文字里，
     * {@code paragraph.getText()} 只有"供货流程规划"本身。前三条判据全部落空，
     * 整节被判成正文，层级直接塌掉——一章糊成一个巨片。</p>
     *
     * <p>为什么必须加护栏：numPr 也广泛用于普通项目符号列表。无脑认会把一段话
     * 切成十几个碎片，比不认更糟。护栏有四道：</p>
     * <ol>
     *   <li>该 numId 在本文档中确实用到了 2 个以上层级（单级列表一律不认）</li>
     *   <li>文字不超过 60 字</li>
     *   <li>文字末尾不能是句读符号</li>
     *   <li>ilvl 落在 0~6 的合理范围</li>
     * </ol>
     *
     * <p>层级映射取 {@code ilvl + 2}：中文标书的最外层编号（"一、"）通常挂在
     * 文件名之下，正好是第 2 级；ilvl=0 对应它，往下逐层递进。</p>
     */
    private int detectByAutoNumbering(XWPFParagraph paragraph, String text,
                                     Map<String, Integer> numLevelCounts) {
        if (numLevelCounts == null || numLevelCounts.isEmpty()) {
            return 0;
        }
        if (text.length() > AUTO_NUM_MAX_LEN) {
            return 0;
        }
        if (FORBIDDEN_TAIL.indexOf(text.charAt(text.length() - 1)) >= 0) {
            return 0;
        }

        CTPPr ppr = paragraph.getCTP() == null ? null : paragraph.getCTP().getPPr();
        if (ppr == null || !ppr.isSetNumPr() || ppr.getNumPr() == null) {
            return 0;
        }
        CTNumPr numPr = ppr.getNumPr();
        if (numPr.getNumId() == null || numPr.getNumId().getVal() == null) {
            return 0;
        }

        String numId = String.valueOf(numPr.getNumId().getVal());
        Integer levelCount = numLevelCounts.get(numId);
        if (levelCount == null || levelCount < 2) {
            return 0;
        }

        int ilvl = numPr.getIlvl() != null && numPr.getIlvl().getVal() != null
                ? numPr.getIlvl().getVal().intValue() : 0;
        if (ilvl < 0 || ilvl > 6) {
            return 0;
        }
        return ilvl + 2;
    }

    /**
     * 按编号格式推断层级。
     *
     * <p>层级不是“数点号个数”那么简单，而是按中文公文的书写习惯排定优先级：
     * 章 &lt; 中文顿号 &lt; 阿拉伯数字 &lt; 多级点号 &lt; 括号中文 &lt; 括号数字 &lt; 带圈数字。
     * 这样“一、”下面挂“1、”、“1、”下面挂“（1）”才不会变成同级兄弟。</p>
     */
    private int detectByNumbering(String text) {
        if (text.length() > maxHeadingLength) {
            return 0;
        }
        if (!text.isEmpty() && FORBIDDEN_TAIL.indexOf(text.charAt(text.length() - 1)) >= 0) {
            return 0;
        }

        if (matchRemain(CHAPTER, text) > 0) {
            return 1;
        }
        if (matchRemain(SECTION, text) > 0) {
            return 2;
        }
        if (matchRemain(CN_ORDINAL, text) > 0) {
            return 2;
        }
        int dotted = matchDotted(text);
        if (dotted > 0) {
            return dotted;
        }
        if (matchRemain(ARABIC, text) > 0) {
            return 3;
        }
        if (matchRemain(CN_PAREN, text) > 0) {
            return 4;
        }
        if (matchRemain(NUM_PAREN, text) > 0) {
            return 5;
        }
        if (matchRemain(CIRCLED, text) > 0) {
            return 6;
        }
        return 0;
    }

    /** 匹配后要求“编号之后还有实际文字”，避免 “1、” 这种孤立编号被当成标题 */
    private int matchRemain(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return 0;
        }
        String rest = text.substring(m.end()).trim();
        return rest.isEmpty() ? 0 : 1;
    }

    /** 多级点号：1.1 → 4 级，1.1.1 → 5 级 */
    private int matchDotted(String text) {
        Matcher m = DOTTED.matcher(text);
        if (!m.find()) {
            return 0;
        }
        String rest = text.substring(m.end()).trim();
        if (rest.isEmpty()) {
            return 0;
        }
        int segments = m.group(1).split("[.．]").length;
        // 1.1 是 4 级（挂在 1、下面），每多一层加 1，最多到 9
        return Math.min(2 + segments, 9);
    }

    /** 大纲级别：outlineLvl 取值 0~8 对应 1~9 级，9 表示正文 */
    private int detectByOutlineLevel(XWPFParagraph paragraph) {
        CTPPr ppr = paragraph.getCTP() == null ? null : paragraph.getCTP().getPPr();
        if (ppr == null || !ppr.isSetOutlineLvl() || ppr.getOutlineLvl().getVal() == null) {
            return 0;
        }
        int value = ppr.getOutlineLvl().getVal().intValue();
        return value >= 0 && value <= 8 ? value + 1 : 0;
    }

    /**
     * 样式判定：Heading 1 / 标题1 / 样式ID "1"。
     *
     * <p>关键教训：不能只看"样式ID是不是纯数字"就认定是标题。实测有一份 docx，
     * 样式ID {@code 5} 对应的是 <b>Body Text</b>（正文），ID {@code 6} 是
     * <b>Normal (Web)</b>。按"数字ID=标题级"的老规则，这两个正文样式会被判成
     * 5/6 级标题，整段内容因为"标题下没有正文"被丢掉——这份文档直接丢了 614 字，
     * 用户看到的是一片"说不出哪里不对，但内容就是不在了"。</p>
     *
     * <p>所以现在必须先查 styles.xml 里的真实样式名，名字里带 heading/标题/head 才算标题；
     * 查不到样式定义时**保守当正文**，宁可标题少认一个，也不能把正文当标题丢掉。</p>
     */
    private int detectByStyle(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if (style == null || style.trim().isEmpty()) {
            return 0;
        }
        style = style.trim();

        // 样式ID 本身形如 Heading1 / 标题2 的（英文版 Word 常见）
        Matcher m = STYLE_NAME.matcher(style);
        if (m.find()) {
            return Integer.parseInt(m.group(1));
        }
        // 中文版 Word 样式ID 常是 "1".."9"，得查样式名才知道是不是标题
        String styleName = resolveStyleName(paragraph, style);
        if (styleName != null && !styleName.isEmpty()) {
            Matcher nameMatcher = STYLE_NAME.matcher(styleName);
            if (nameMatcher.find()) {
                return Integer.parseInt(nameMatcher.group(1));
            }
        }
        return 0;
    }

    /**
     * 从 styles.xml 查样式ID 对应的样式名。
     *
     * @param paragraph 段落
     * @param styleId   样式ID
     * @return 样式名，查不到返回 null
     */
    private String resolveStyleName(XWPFParagraph paragraph, String styleId) {
        try {
            XWPFDocument document = paragraph.getDocument();
            if (document == null || document.getStyles() == null) {
                return null;
            }
            XWPFStyle style = document.getStyles().getStyle(styleId);
            if (style == null || style.getCTStyle() == null || style.getCTStyle().getName() == null) {
                return null;
            }
            return style.getCTStyle().getName().getVal();
        } catch (Exception e) {
            return null;
        }
    }

    /** 去掉全角空格、零宽字符，保证正则不被脏字符干扰 */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace('\u00A0', ' ')
                .replace('\u3000', ' ')
                .replace("\u200B", "")
                .replace("\u200C", "")
                .replace("\uFEFF", "")
                .trim();
    }

    public int getMaxHeadingLength() {
        return maxHeadingLength;
    }

    public void setMaxHeadingLength(int maxHeadingLength) {
        this.maxHeadingLength = maxHeadingLength;
    }
}
