package com.vectorsearch.web.dto;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/**
 * 评估集文件结构：{@code data/eval/gold.json}。
 *
 * <p>每条 item 是"一个问题 + 正确答案"。goldIds 里任意一个出现在 TopK 就算命中，
 * 命中位置用来算 MRR。type 只是给人看的分类标签，不参与计算。</p>
 */
@Data
public class EvalGoldSet {

    /** 评估集名称，页面显示用 */
    private String name;

    /** 说明，比如"人工标注 / 自动草稿" */
    private String note;

    /** 题目列表 */
    private List<Item> items = new ArrayList<>();

    /** 单条题目 */
    @Data
    public static class Item {
        /** 用户会怎么问 */
        private String query;
        /** 正确答案的 chunkId，可以多个（同一节的多个片段都算对） */
        private List<Long> goldIds = new ArrayList<>();
        /** 类型标签：heading / term / paraphrase / confuse / cross，仅用于分组统计 */
        private String type;
        /** 备注，写为什么这条是对答案 */
        private String remark;
    }
}
