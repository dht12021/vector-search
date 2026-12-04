package com.vectorsearch.split.model;

/**
 * 文档解析后的最小元素：一个段落，或一个表格。
 *
 * <p>解析层只负责“按文档顺序把内容摊平”，不负责切分。
 * 标题判断结果直接挂在段落上（headingLevel &gt; 0 表示标题）。</p>
 *
 * <p>除了文字，每个元素还必须记住自己在原始 docx 里的位置（{@link #bodyIndex}）。
 * 这是"片段能落成独立 docx 文件"的前提：切完分之后要知道这一片覆盖原文第几到第几
 * 个 body 元素，才能把原文档照着区间裁一份出来，样式和图片才不会丢。</p>
 */
public class DocElement {

    /** 元素类型 */
    public enum Type {
        /** 普通段落 */
        PARAGRAPH,
        /** 表格，text 里已经是 Markdown 形式 */
        TABLE
    }

    private Type type;

    /** 段落文字；表格则是转好的 Markdown 文本 */
    private String text;

    /** 标题层级，0 表示正文；1~9 表示标题 */
    private int headingLevel;

    /**
     * 该元素在 {@code document.getBodyElements()} 里的下标。
     *
     * <p>-1 表示"人工构造的元素，没有原文位置"，比如调试时手工拼的列表。
     * 这种元素不能参与裁片，只能出文字。</p>
     */
    private int bodyIndex = -1;

    /**
     * 该元素里包含的图片数量。
     *
     * <p>图片本身不塞进 DocElement，它挂在 {@link DocxParseResult#getImages()} 上，
     * 靠 bodyIndex 对应。这里只存个数，切分时用来判断"这一段是不是图"。</p>
     */
    private int imageCount;

    public DocElement() {
    }

    public DocElement(Type type, String text, int headingLevel) {
        this.type = type;
        this.text = text;
        this.headingLevel = headingLevel;
    }

    public static DocElement paragraph(String text, int headingLevel) {
        return new DocElement(Type.PARAGRAPH, text, headingLevel);
    }

    public static DocElement table(String markdown) {
        return new DocElement(Type.TABLE, markdown, 0);
    }

    public boolean isHeading() {
        return type == Type.PARAGRAPH && headingLevel > 0;
    }

    public boolean isTable() {
        return type == Type.TABLE;
    }

    /** 这一段是不是"以图为主"（有图且文字很少），用于切分时整块保留 */
    public boolean isImageAnchor() {
        return imageCount > 0;
    }

    public Type getType() {
        return type;
    }

    public void setType(Type type) {
        this.type = type;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public int getHeadingLevel() {
        return headingLevel;
    }

    public void setHeadingLevel(int headingLevel) {
        this.headingLevel = headingLevel;
    }

    public int getBodyIndex() {
        return bodyIndex;
    }

    public void setBodyIndex(int bodyIndex) {
        this.bodyIndex = bodyIndex;
    }

    public int getImageCount() {
        return imageCount;
    }

    public void setImageCount(int imageCount) {
        this.imageCount = imageCount;
    }

    /** 参与切分字数统计的长度（表格按 Markdown 文本算） */
    public int length() {
        return text == null ? 0 : text.length();
    }
}
