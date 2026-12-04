package com.vectorsearch.web.dto;

import lombok.Data;

/**
 * 整章候选：大纲给的是章级节点（"第五章" / "5"）时，直接把这一棵子树汇总出来。
 *
 * <p>普通召回只能命中"片"，而大纲往往只写到章一级。搜"5"字面能碰到 5.1/5.2，
 * 但那是字符串包含的巧合，噪声大、也没有"整章"的语义。这里换个做法：
 * 先用章节点做一次 heading_path 前缀定位，再用前缀查询把整棵子树的片段按顺序取全。</p>
 */
@Data
public class WholeSection {

    /** 用来定位的标题段，如 "第五章" 或 "第五章 资格文件" */
    private String pattern;

    /** 定位到的完整标题路径（到章节点为止），展开整章用的就是它 */
    private String headingPath;

    /** 命中的文件ID */
    private Long fileId;

    /** 文件名 */
    private String fileName;

    /** 子树里的片段数 */
    private int chunkCount;

    /** 子树总字数 */
    private int totalChars;

    /** 第一个片段 id：前端调 /api/chunk/section 展开整章、或下载整章都用它 */
    private Long firstChunkId;
}
