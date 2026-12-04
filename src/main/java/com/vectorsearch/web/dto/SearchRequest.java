package com.vectorsearch.web.dto;

/**
 * 检索请求。
 *
 * <p>后半段三个 enable* 开关和三个权重是为调参准备的：单路开关用来做消融实验
 * （只开一路，看这一路的能力上限），权重用来做网格搜索。不传就按代码里的默认值走，
 * 业务方正常调用时完全不用关心这些字段。</p>
 */
public class SearchRequest {

    /** 查询语句，必填 */
    private String query;

    /** 返回条数，默认 5，最大 50 */
    private int topK = 5;

    /** 只在这个文件内检索，可空 */
    private Long fileId;

    /** 是否启用标题路，null 视为 true */
    private Boolean enableHeading;

    /** 是否启用全文路，null 视为 true */
    private Boolean enableFulltext;

    /** 是否启用向量路，null 视为 true */
    private Boolean enableVector;

    /** 标题路权重，null 用默认 1.2 */
    private Double headingWeight;

    /** 全文路权重，null 用默认 1.0 */
    private Double fulltextWeight;

    /** 向量路权重，null 用默认 1.0 */
    private Double vectorWeight;

    /** RRF 平滑常数 k，null 用默认 60 */
    private Integer rrfK;

    /** 候选池大小，null 用默认 200 */
    private Integer candidateLimit;

    /**
     * 检索模式：single（默认，一句话查询）/ outline（标书生成用的大纲检索）。
     *
     * <p>outline 模式下 keywords 才是真正的主输入：每个关键词当作一次独立子查询，
     * 分别召回后再按"跨关键词命中数 + 大纲路径前缀"排序。query 可以留空。</p>
     */
    private String mode;

    /**
     * 当前要写的大纲节点路径，用 " > " 分段，例如
     * "第五章 服务方案 > 供货方案 > 进度计划"。
     *
     * <p>只用来做层级先验加权：候选的 heading_path 与它公共前缀越长，
     * 说明"同一位置"的可能性越高。不做硬过滤，因为大纲措辞和素材标题
     * 经常差一两个字（"供货方案" vs "供货服务方案"）。</p>
     */
    private String outlinePath;

    /**
     * 大纲关键词，用空白/顿号/斜杠分隔，例如
     * "供货方案 进度计划保证措施 项目进度计划"。
     *
     * <p>每个关键词是一次独立子查询，不做整句拼接——拼起来既不是任何真实标题，
     * 分词后又会被"措施""计划"这类高频词稀释。</p>
     */
    private String keywords;

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        this.topK = topK;
    }

    public Long getFileId() {
        return fileId;
    }

    public void setFileId(Long fileId) {
        this.fileId = fileId;
    }

    public Boolean getEnableHeading() {
        return enableHeading;
    }

    public void setEnableHeading(Boolean enableHeading) {
        this.enableHeading = enableHeading;
    }

    public Boolean getEnableFulltext() {
        return enableFulltext;
    }

    public void setEnableFulltext(Boolean enableFulltext) {
        this.enableFulltext = enableFulltext;
    }

    public Boolean getEnableVector() {
        return enableVector;
    }

    public void setEnableVector(Boolean enableVector) {
        this.enableVector = enableVector;
    }

    public Double getHeadingWeight() {
        return headingWeight;
    }

    public void setHeadingWeight(Double headingWeight) {
        this.headingWeight = headingWeight;
    }

    public Double getFulltextWeight() {
        return fulltextWeight;
    }

    public void setFulltextWeight(Double fulltextWeight) {
        this.fulltextWeight = fulltextWeight;
    }

    public Double getVectorWeight() {
        return vectorWeight;
    }

    public void setVectorWeight(Double vectorWeight) {
        this.vectorWeight = vectorWeight;
    }

    public Integer getRrfK() {
        return rrfK;
    }

    public void setRrfK(Integer rrfK) {
        this.rrfK = rrfK;
    }

    public Integer getCandidateLimit() {
        return candidateLimit;
    }

    public void setCandidateLimit(Integer candidateLimit) {
        this.candidateLimit = candidateLimit;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getOutlinePath() {
        return outlinePath;
    }

    public void setOutlinePath(String outlinePath) {
        this.outlinePath = outlinePath;
    }

    public String getKeywords() {
        return keywords;
    }

    public void setKeywords(String keywords) {
        this.keywords = keywords;
    }
}
