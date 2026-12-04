package com.vectorsearch.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 源文档留档记录，对应表 material_file。
 *
 * <p>一个文件一个版本一行。片段表里只有文字，光凭片段没法还原成"原格式的一份"，
 * 所以原文档必须留着；裁片段时打开的是这里的文件。</p>
 */
@Data
@TableName("material_file")
public class MaterialFile {

    /** 主键 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 业务文件ID，与 material_chunk.file_id 对应 */
    private Long fileId;

    /** 文件名 */
    private String fileName;

    /** 原文档相对路径，如 source/1796/v1.docx */
    private String sourcePath;

    /** 文件字节数 */
    private Long fileSize;

    /** 文件 SHA-256，重传时判断内容是否真的变了 */
    private String fileHash;

    /** body 元素总数，裁片段的边界上限 */
    private Integer bodyElements;

    /** 文档内图片总数 */
    private Integer imageCount;

    /** 切出的片段数 */
    private Integer chunkCount;

    /** 版本号 */
    private Integer version;

    /** 逻辑删除 */
    @TableLogic
    private Integer deleted;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
