package com.vectorsearch.web.dto;

/**
 * 全局统计，浏览页顶部卡片用。
 */
public class ChunkStats {

    /** 片段总数 */
    private long chunkCount;

    /** 涉及的文件数 */
    private long fileCount;

    /** 所有片段的正文字数合计 */
    private long totalChars;

    /** 已成功向量化的片段数 */
    private long vectorCount;

    public long getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(long chunkCount) {
        this.chunkCount = chunkCount;
    }

    public long getFileCount() {
        return fileCount;
    }

    public void setFileCount(long fileCount) {
        this.fileCount = fileCount;
    }

    public long getTotalChars() {
        return totalChars;
    }

    public void setTotalChars(long totalChars) {
        this.totalChars = totalChars;
    }

    public long getVectorCount() {
        return vectorCount;
    }

    public void setVectorCount(long vectorCount) {
        this.vectorCount = vectorCount;
    }
}
