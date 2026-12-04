package com.vectorsearch.web.dto;

/**
 * 单条检索命中，带命中证据，便于调参时定位是哪一路起的作用。
 */
public class SearchHit {

    /** 片段主键 */
    private Long chunkId;

    /** 文件ID */
    private Long fileId;

    /** 文件名 */
    private String fileName;

    /** 文档内顺序号 */
    private Integer chunkNo;

    /** 标题全路径 */
    private String headingPath;

    /** 末级标题 */
    private String headingTitle;

    /** 正文字数 */
    private Integer charCount;

    /** 融合分数（RRF） */
    private double score;

    /** 命中来源：heading / fulltext / vector */
    private java.util.List<String> matchedBy;

    /** 各路的排名，1 表示该路第一名；未命中该路则为 0 */
    private java.util.Map<String, Integer> ranks;

    /** 正文片段（截断展示用） */
    private String content;

    /** 与 query 的余弦相似度（未走向量路为 0），调参时用来校准分档线 */
    private double cosine;

    /** 相关度得分 0~100，完全匹配为 100（给人看的口径，不参与排序） */
    private int relevance;

    /** 相关度的一句话说明，例如"标题完整命中""正文命中 80% 的词" */
    private String relevanceReason;

    /**
     * 这一节（同一 heading_path）共被切成几片。
     *
     * <p>候选按节归并后，同一节只占一个候选位，这个数字告诉用户
     * "点开能看到多少片"，也是判断这一节内容厚不厚的依据。</p>
     */
    private int sectionChunkCount;

    /** 这一节的总字数（同节所有片段的 char_count 之和） */
    private int sectionChars;

    /**
     * 同节的其余片段 id（按 chunk_no 升序，不含自己）。
     *
     * <p>前端点"展开整节"时用它拼回完整正文，不必再查库。</p>
     */
    private java.util.List<Long> sectionSiblingIds;

    /** 归并了多少条同节片段（= sectionChunkCount - 1，直接告诉前端被合并掉多少） */
    private int mergedCount;

    /** 大纲检索：这条片段命中的关键词名单（single 模式为空） */
    private java.util.List<String> hitKeywords;

    /** 大纲检索：命中了几个关键词 */
    private int keywordHitCount;

    /** 大纲检索：参与统计的关键词总数（有的词全库零召回，不计入） */
    private int keywordTotal;

    /** 大纲检索：heading_path 与大纲节点的公共前缀占比 0~1 */
    private double pathOverlap;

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

    public Integer getChunkNo() {
        return chunkNo;
    }

    public void setChunkNo(Integer chunkNo) {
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

    public Integer getCharCount() {
        return charCount;
    }

    public void setCharCount(Integer charCount) {
        this.charCount = charCount;
    }

    public double getScore() {
        return score;
    }

    public void setScore(double score) {
        this.score = score;
    }

    public java.util.List<String> getMatchedBy() {
        return matchedBy;
    }

    public void setMatchedBy(java.util.List<String> matchedBy) {
        this.matchedBy = matchedBy;
    }

    public java.util.Map<String, Integer> getRanks() {
        return ranks;
    }

    public void setRanks(java.util.Map<String, Integer> ranks) {
        this.ranks = ranks;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public double getCosine() {
        return cosine;
    }

    public void setCosine(double cosine) {
        this.cosine = cosine;
    }

    public int getRelevance() {
        return relevance;
    }

    public void setRelevance(int relevance) {
        this.relevance = relevance;
    }

    public String getRelevanceReason() {
        return relevanceReason;
    }

    public void setRelevanceReason(String relevanceReason) {
        this.relevanceReason = relevanceReason;
    }

    public int getSectionChunkCount() {
        return sectionChunkCount;
    }

    public void setSectionChunkCount(int sectionChunkCount) {
        this.sectionChunkCount = sectionChunkCount;
    }

    public int getSectionChars() {
        return sectionChars;
    }

    public void setSectionChars(int sectionChars) {
        this.sectionChars = sectionChars;
    }

    public java.util.List<Long> getSectionSiblingIds() {
        return sectionSiblingIds;
    }

    public void setSectionSiblingIds(java.util.List<Long> sectionSiblingIds) {
        this.sectionSiblingIds = sectionSiblingIds;
    }

    public int getMergedCount() {
        return mergedCount;
    }

    public void setMergedCount(int mergedCount) {
        this.mergedCount = mergedCount;
    }

    public java.util.List<String> getHitKeywords() {
        return hitKeywords;
    }

    public void setHitKeywords(java.util.List<String> hitKeywords) {
        this.hitKeywords = hitKeywords;
    }

    public int getKeywordHitCount() {
        return keywordHitCount;
    }

    public void setKeywordHitCount(int keywordHitCount) {
        this.keywordHitCount = keywordHitCount;
    }

    public int getKeywordTotal() {
        return keywordTotal;
    }

    public void setKeywordTotal(int keywordTotal) {
        this.keywordTotal = keywordTotal;
    }

    public double getPathOverlap() {
        return pathOverlap;
    }

    public void setPathOverlap(double pathOverlap) {
        this.pathOverlap = pathOverlap;
    }
}
