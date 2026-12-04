package com.vectorsearch.web.dto;

/**
 * 入库结果。
 */
public class IngestResult {

    /** 文件ID：调用方没传时用时间戳生成，后续增量更新靠它定位 */
    private Long fileId;

    /** 本次写入的版本号 */
    private int version;

    /** 文件名 */
    private String fileName;

    /** 切分出的片段数 */
    private int totalChunks;

    /** 实际写入行数 */
    private int insertedRows;

    /** 片段字数合计 */
    private int totalChars;

    /** 向量化状态：0 未启用（配置里 embedding.enabled=false） 1 全部成功 2 有失败 */
    private int embeddingStatus;

    /** 向量维度，未向量化时为 0 */
    private int dimension;

    /** 入库耗时（毫秒） */
    private long costMs;

    /** 原文档留档相对路径 */
    private String sourcePath;

    /** 成功裁出的片段文件数 */
    private int slicedFiles;

    /** 裁片失败（区间无效或读写异常）的片段数 */
    private int sliceFailures;

    /** 片段文件总字节数 */
    private long sliceBytes;

    /** 抽出的图片张数 */
    private int imageCount;

    public Long getFileId() {
        return fileId;
    }

    public void setFileId(Long fileId) {
        this.fileId = fileId;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public int getTotalChunks() {
        return totalChunks;
    }

    public void setTotalChunks(int totalChunks) {
        this.totalChunks = totalChunks;
    }

    public int getInsertedRows() {
        return insertedRows;
    }

    public void setInsertedRows(int insertedRows) {
        this.insertedRows = insertedRows;
    }

    public int getTotalChars() {
        return totalChars;
    }

    public void setTotalChars(int totalChars) {
        this.totalChars = totalChars;
    }

    public int getEmbeddingStatus() {
        return embeddingStatus;
    }

    public void setEmbeddingStatus(int embeddingStatus) {
        this.embeddingStatus = embeddingStatus;
    }

    public int getDimension() {
        return dimension;
    }

    public void setDimension(int dimension) {
        this.dimension = dimension;
    }

    public long getCostMs() {
        return costMs;
    }

    public void setCostMs(long costMs) {
        this.costMs = costMs;
    }

    public String getSourcePath() {
        return sourcePath;
    }

    public void setSourcePath(String sourcePath) {
        this.sourcePath = sourcePath;
    }

    public int getSlicedFiles() {
        return slicedFiles;
    }

    public void setSlicedFiles(int slicedFiles) {
        this.slicedFiles = slicedFiles;
    }

    public int getSliceFailures() {
        return sliceFailures;
    }

    public void setSliceFailures(int sliceFailures) {
        this.sliceFailures = sliceFailures;
    }

    public long getSliceBytes() {
        return sliceBytes;
    }

    public void setSliceBytes(long sliceBytes) {
        this.sliceBytes = sliceBytes;
    }

    public int getImageCount() {
        return imageCount;
    }

    public void setImageCount(int imageCount) {
        this.imageCount = imageCount;
    }
}
