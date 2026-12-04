package com.vectorsearch.split.model;

import com.vectorsearch.util.HashUtils;
import java.util.ArrayList;
import java.util.List;

/**
 * 切分产出的片段草稿，是入库前的中间对象。
 *
 * <p>与实体 MaterialChunk 的区别：这里只负责“文档结构的产物”，
 * 不含 file_id、向量、版本等业务字段，由入库 Service 补齐。</p>
 *
 * <p>除了文字，片段还必须记住自己的"出身"——它是原文第几个到第几个 body 元素。
 * 有了 {@link #elementStart} / {@link #elementEnd}，才能把原文档照这个区间裁一份，
 * 连图带样式原样给到用户。</p>
 */
public class ChunkDraft {

    /** 片段类型 */
    public enum ChunkType {
        /** 普通文字 */
        TEXT,
        /** 表格（内容为 Markdown） */
        TABLE
    }

    /** 在文档内的顺序号，从 1 开始 */
    private int chunkNo;

    /** 标题全路径，如 "售后服务方案 > 2、响应时效" */
    private String headingPath;

    /** 末级标题 */
    private String headingTitle;

    /** 标题层级，0 表示文档开头的无标题正文 */
    private int headingLevel;

    /** 片段正文 */
    private String content;

    /** 片段类型 */
    private ChunkType chunkType = ChunkType.TEXT;

    /** 起始 body 元素下标（含），-1 表示不可定位 */
    private int elementStart = -1;

    /** 结束 body 元素下标（含），-1 表示不可定位 */
    private int elementEnd = -1;

    /**
     * 区间是否精确。
     *
     * <p>1（默认）表示片段正好由这几个完整的元素组成，裁出来的文件与片段正文对得上。
     * 0 表示片段只是一个超长段落内部的文字片段，裁出来会连带整段，
     * 需要给用户一句提示，不能装作完全一致。</p>
     */
    private int sliceExact = 1;

    /** 片段内图片张数 */
    private int imageCount;

    /** 组成该片段的元素引用，用于二次切分时按元素重新打包 */
    private List<DocElement> sourceElements = new ArrayList<>();

    /** 裁好的片段 docx 相对路径，入库时由裁片环节回填 */
    private String slicePath;

    /** 片段文件字节数 */
    private long sliceBytes;

    public int getChunkNo() {
        return chunkNo;
    }

    public void setChunkNo(int chunkNo) {
        this.chunkNo = chunkNo;
    }

    public String getHeadingPath() {
        return headingPath;
    }

    public void setHeadingPath(String headingPath) {
        this.headingPath = headingPath;
    }

    public String getHeadingTitle() {
        return headingTitle;
    }

    public void setHeadingTitle(String headingTitle) {
        this.headingTitle = headingTitle;
    }

    public int getHeadingLevel() {
        return headingLevel;
    }

    public void setHeadingLevel(int headingLevel) {
        this.headingLevel = headingLevel;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public ChunkType getChunkType() {
        return chunkType;
    }

    public void setChunkType(ChunkType chunkType) {
        this.chunkType = chunkType;
    }

    public int getElementStart() {
        return elementStart;
    }

    public void setElementStart(int elementStart) {
        this.elementStart = elementStart;
    }

    public int getElementEnd() {
        return elementEnd;
    }

    public void setElementEnd(int elementEnd) {
        this.elementEnd = elementEnd;
    }

    public int getSliceExact() {
        return sliceExact;
    }

    public void setSliceExact(int sliceExact) {
        this.sliceExact = sliceExact;
    }

    public int getImageCount() {
        return imageCount;
    }

    public void setImageCount(int imageCount) {
        this.imageCount = imageCount;
    }

    public List<DocElement> getSourceElements() {
        return sourceElements;
    }

    public void setSourceElements(List<DocElement> sourceElements) {
        this.sourceElements = sourceElements;
    }

    public String getSlicePath() {
        return slicePath;
    }

    public void setSlicePath(String slicePath) {
        this.slicePath = slicePath;
    }

    public long getSliceBytes() {
        return sliceBytes;
    }

    public void setSliceBytes(long sliceBytes) {
        this.sliceBytes = sliceBytes;
    }

    /** 是否可裁片：区间有效 */
    public boolean isSliceable() {
        return elementStart >= 0 && elementEnd >= elementStart;
    }

    /** 正文字数（按字符数，中文场景够用） */
    public int getCharCount() {
        return content == null ? 0 : content.length();
    }

    /** 正文 SHA-256，入库时做去重与增量比对 */
    public String getContentHash() {
        return HashUtils.sha256Hex(content);
    }
}
