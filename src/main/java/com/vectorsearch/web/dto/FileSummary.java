package com.vectorsearch.web.dto;

import java.time.LocalDateTime;

/**
 * 单个文件（一次入库任务）的汇总信息。
 */
public class FileSummary {

    /** 文件ID */
    private Long fileId;

    /** 文件名 */
    private String fileName;

    /** 片段数 */
    private long chunkCount;

    /** 片段字数合计 */
    private long totalChars;

    /** 当前最大版本号 */
    private int version;

    /** 最后入库时间 */
    private LocalDateTime createTime;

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

    public long getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(long chunkCount) {
        this.chunkCount = chunkCount;
    }

    public long getTotalChars() {
        return totalChars;
    }

    public void setTotalChars(long totalChars) {
        this.totalChars = totalChars;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
