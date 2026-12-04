package com.vectorsearch.web.dto;

import com.vectorsearch.domain.entity.MaterialChunk;
import java.time.LocalDateTime;

/**
 * 浏览页列表里的一行。
 *
 * <p>不直接返回实体：实体里有 embedding 字节数组，序列化成 JSON 会变成一大串 base64，
 * 白白撑大响应。这里只挑展示需要的字段。</p>
 */
public class ChunkRow {

    /** 主键 */
    private Long id;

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

    /** 标题层级 */
    private Integer headingLevel;

    /** 正文字数 */
    private Integer charCount;

    /** 向量化状态：0 待处理 1 成功 2 失败 */
    private Integer indexStatus;

    /** 版本号 */
    private Integer version;

    /** 入库时间 */
    private LocalDateTime createTime;

    /** 正文 */
    private String content;

    /**
     * 实体转 DTO。
     *
     * @param entity 数据库实体
     * @return 列表行
     */
    public static ChunkRow from(MaterialChunk entity) {
        ChunkRow row = new ChunkRow();
        row.id = entity.getId();
        row.fileId = entity.getFileId();
        row.fileName = entity.getFileName();
        row.chunkNo = entity.getChunkNo();
        row.headingPath = entity.getHeadingPath();
        row.headingTitle = entity.getHeadingTitle();
        row.headingLevel = entity.getHeadingLevel();
        row.charCount = entity.getCharCount();
        row.indexStatus = entity.getIndexStatus();
        row.version = entity.getVersion();
        row.createTime = entity.getCreateTime();
        row.content = entity.getContent();
        return row;
    }

    public Long getId() {
        return id;
    }

    public Long getFileId() {
        return fileId;
    }

    public String getFileName() {
        return fileName;
    }

    public Integer getChunkNo() {
        return chunkNo;
    }

    public String getHeadingPath() {
        return headingPath;
    }

    public String getHeadingTitle() {
        return headingTitle;
    }

    public Integer getHeadingLevel() {
        return headingLevel;
    }

    public Integer getCharCount() {
        return charCount;
    }

    public Integer getIndexStatus() {
        return indexStatus;
    }

    public Integer getVersion() {
        return version;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public String getContent() {
        return content;
    }
}
