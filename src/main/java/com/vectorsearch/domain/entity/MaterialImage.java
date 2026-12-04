package com.vectorsearch.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 片段内的一张图片，对应表 material_image。
 *
 * <p>为什么一张图一行而不是把图存进片段表：一张片段可能同时有公章和身份证，
 * 检索"要盖公章的授权书"要命中公章那张，检索"身份证复印件"要命中身份证那张，
 * 两条命中的是同一个片段文件。只有逐张建行、逐张打标签，才能做到这一点。</p>
 *
 * <p>标签字段分三层，按成本从低到高：</p>
 * <ul>
 *   <li>{@link #nearbyText} 图所在段落及其前后各 200 字，纯文本，零成本，先顶上；</li>
 *   <li>{@link #ocrText} 图片里的文字（证照号码、印章上的公司名），OCR 免费；</li>
 *   <li>{@link #caption} 一句话说明（"居民身份证正反面""公司公章"），多模态免费。</li>
 * </ul>
 */
@Data
@TableName("material_image")
public class MaterialImage {

    /** 主键，数据库自增 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 所属片段ID，material_chunk.id；入库时片段还没主键，插入后回填 */
    private Long chunkId;

    /** 所属文件ID */
    private Long fileId;

    /** 所属片段序号，回填主键前用它对位 */
    private Integer chunkNo;

    /** 版本号，与 material_chunk.version 对齐，避免多版本图片串号 */
    private Integer version;

    /** 片段内第几张图，从 1 开始 */
    private Integer seq;

    /** 图所在的 body 元素下标 */
    private Integer bodyIndex;

    /** 包内媒体名，如 image1.png */
    private String mediaName;

    /** 导出后的图片相对路径 */
    private String imagePath;

    /** 内容类型，如 image/png */
    private String contentType;

    /** 图片字节数 */
    private Long bytes;

    /** 像素宽，读不出（EMF/WMF）时为 0 */
    private Integer width;

    /** 像素高 */
    private Integer height;

    /** 图所在段落的文字 */
    private String paragraphText;

    /** 图上下的上下文，200 字左右，用于免费兜底检索 */
    private String nearbyText;

    /** 多模态生成的图片说明 */
    private String caption;

    /** 图片类型：text 文字/seal 印章/photo 照片/diagram 流程图/table 表格/other/skip 装饰图/unsupported 无法解码 */
    private String imageKind;

    /** OCR 识别出的图片内文字 */
    private String ocrText;

    /** 逻辑删除标记 */
    @TableLogic
    private Integer deleted;

    /** 创建时间 */
    private LocalDateTime createTime;
}
