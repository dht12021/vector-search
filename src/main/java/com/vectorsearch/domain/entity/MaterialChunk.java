package com.vectorsearch.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 文档片段实体，对应表 material_chunk。
 *
 * <p>字段说明见建表脚本 02_add_column_comments.sql。实体字段统一用驼峰，
 * 由 mybatis-plus.configuration.map-underscore-to-camel-case 自动映射下划线列名。</p>
 */
@Data
@TableName("material_chunk")
public class MaterialChunk {

    /** 主键，数据库自增 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 所属文件ID，关联素材库文件表 */
    private Long fileId;

    /** 冗余文件名，检索结果直接带出 */
    private String fileName;

    /** 片段在文档内的顺序号，从 1 开始 */
    private Integer chunkNo;

    /** 标题全路径，如 "服务质量保证 > 1、服务期限" */
    private String headingPath;

    /** 末级标题，精确匹配用 */
    private String headingTitle;

    /** 标题层级 1~9，0 表示无标题 */
    private Integer headingLevel;

    /** 片段正文 */
    private String content;

    /** IK 分词结果，词间空格分隔，全文索引建在此列 */
    private String contentTokens;

    /** 正文 SHA-256，重传文档时做段落级增量比对 */
    private String contentHash;

    /** 正文字数 */
    private Integer charCount;

    /** 起始 body 元素下标（含），用于从原文档裁出这个片段 */
    private Integer elementStart;

    /** 结束 body 元素下标（含） */
    private Integer elementEnd;

    /** 裁好的片段 docx 相对路径，如 slices/1796/v1/3.docx；为空表示没裁成功 */
    private String slicePath;

    /** 片段文件字节数，便于统计存储占用 */
    private Long sliceBytes;

    /** 片段内图片张数 */
    private Integer imageCount;

    /** 区间是否精确：1 精确，0 只是超长段落的一部分（裁出来会连带整段） */
    private Integer sliceExact;

    /** 向量：float32 小端序列，未向量化时为 null */
    private byte[] embedding;

    /** 向量维度 */
    private Integer embeddingDim;

    /** 向量化状态：0 待处理 1 成功 2 失败 */
    private Integer indexStatus;

    /** 文件版本号，重传文档时递增 */
    private Integer version;

    /** 逻辑删除标记：0 正常 1 已删，MyBatis-Plus 自动处理 */
    @TableLogic
    private Integer deleted;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
