package com.vectorsearch.web.dto;

import java.util.List;

/**
 * 整节展开结果：把被切成多片的同一节拼回完整正文。
 *
 * <p>检索时同一节只占一个候选位（避免 Top5 被同一节的碎片占满），
 * 用户选定后再调这个接口拿完整内容，直接复制进标书的大纲对应位置。</p>
 */
public class SectionResponse {

    /** 请求锚定的片段 id（用户点开的那一条） */
    private Long chunkId;

    /** 文件ID */
    private Long fileId;

    /** 文件名，展示"这一节来自哪份标书" */
    private String fileName;

    /** 标题路径 */
    private String headingPath;

    /** 末级标题 */
    private String headingTitle;

    /** 这一节共几片 */
    private int chunkCount;

    /** 合并后的总字数（已去掉重叠部分，是真实可用字数） */
    private int totalChars;

    /** 原始片段字数之和（未去重，用于验证去重叠有没有生效） */
    private int rawChars;

    /** 去重裁掉的字数（rawChars - totalChars） */
    private int trimmedChars;

    /** 实际使用的重叠上限（来自 split.overlap-chars 配置） */
    private int overlapLimit;

    /** 合并后的完整正文，可直接复制使用 */
    private String content;

    /** 参与合并的片段 id，按 chunk_no 升序 */
    private List<Long> chunkIds;

    /** 同一标题路径下的片段总数（可能包含文档中另一处同名章节） */
    private int sectionTotal;

    /** 这一节在文档里出现了几处；>1 说明有同名章节，本次只展开其中一处 */
    private int occurrenceCount;

    /**
     * 本节篇幅是否明显偏薄。
     *
     * <p>判据：总字数 < split.min-chars × 2。这类节往往只是一句过渡说明
     * （"本节措施详见下一节"），真正的内容被作者写在相邻章节里，
     * 而跨章节的内容本服务没有重叠保护也拼不过来，必须提醒用户人工确认。</p>
     */
    private boolean thinSection;

    /** 每片各自去掉了多少重复字，null 表示该片无重叠（便于排查切分异常） */
    private List<Integer> trimmedPerChunk;

    public Long getChunkId() {
        return chunkId;
    }

    public void setChunkId(Long chunkId) {
        this.chunkId = chunkId;
    }

    public Long getFileId() {
        return fileId;
    }

    public void setFileId(Long fileId) {
        this.fileId = fileId;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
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

    public int getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(int chunkCount) {
        this.chunkCount = chunkCount;
    }

    public int getTotalChars() {
        return totalChars;
    }

    public void setTotalChars(int totalChars) {
        this.totalChars = totalChars;
    }

    public int getRawChars() {
        return rawChars;
    }

    public void setRawChars(int rawChars) {
        this.rawChars = rawChars;
    }

    public int getTrimmedChars() {
        return trimmedChars;
    }

    public void setTrimmedChars(int trimmedChars) {
        this.trimmedChars = trimmedChars;
    }

    public int getOverlapLimit() {
        return overlapLimit;
    }

    public void setOverlapLimit(int overlapLimit) {
        this.overlapLimit = overlapLimit;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public List<Long> getChunkIds() {
        return chunkIds;
    }

    public void setChunkIds(List<Long> chunkIds) {
        this.chunkIds = chunkIds;
    }

    public int getSectionTotal() {
        return sectionTotal;
    }

    public void setSectionTotal(int sectionTotal) {
        this.sectionTotal = sectionTotal;
    }

    public int getOccurrenceCount() {
        return occurrenceCount;
    }

    public void setOccurrenceCount(int occurrenceCount) {
        this.occurrenceCount = occurrenceCount;
    }

    public boolean isThinSection() {
        return thinSection;
    }

    public void setThinSection(boolean thinSection) {
        this.thinSection = thinSection;
    }

    public List<Integer> getTrimmedPerChunk() {
        return trimmedPerChunk;
    }

    public void setTrimmedPerChunk(List<Integer> trimmedPerChunk) {
        this.trimmedPerChunk = trimmedPerChunk;
    }
}
