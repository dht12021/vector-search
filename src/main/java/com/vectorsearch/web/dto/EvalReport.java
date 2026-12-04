package com.vectorsearch.web.dto;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/**
 * 评估结果：一次运行产出每个模式的指标 + 明细 + badcase。
 *
 * <p>四个模式对应一次消融实验：三路全开、只标题、只全文、只向量。
 * 如果"三路全开"的 Recall@5 不高于单路最高值，说明融合反而在拖后腿。</p>
 */
@Data
public class EvalReport {

    /** 评估集路径 */
    private String path;
    /** 评估集名称 */
    private String name;
    /** 题目数 */
    private int total;
    /** 各模式指标 */
    private List<ModeReport> modes = new ArrayList<>();
    /** 明细（只对"三路全开"输出，够定位 badcase 了） */
    private List<ItemResult> details = new ArrayList<>();
    /** 整轮耗时 */
    private long costMs;
    /** 本次使用的调参组合，形如 "W_HEADING=1.2 · RRF_K=60"；调参网格对比时靠它区分两次运行 */
    private String tuning;

    /** 单个模式的指标 */
    @Data
    public static class ModeReport {
        /** 模式键：all / heading / fulltext / vector */
        private String mode;
        /** 展示名 */
        private String label;
        /** Recall@5，百分比 */
        private double recall5;
        /** MRR@10，0~1 */
        private double mrr10;
        /** 命中@1，百分比 */
        private double hit1;
        /** 平均单条耗时 */
        private long avgCostMs;
        /** 零命中题数 */
        private int missCount;

        public ModeReport(String mode, String label) {
            this.mode = mode;
            this.label = label;
        }
    }

    /** 单条题目的结果 */
    @Data
    public static class ItemResult {
        private String query;
        private String type;
        private List<Long> goldIds;
        /** 正确片段在结果里的名次，0 表示没进 topK */
        private int hitRank;
        /** 命中片段的标题路径 */
        private String hitHeading;
        /** Top1 的 chunkId 与标题，badcase 时用来对照"错在哪" */
        private Long top1Id;
        private String top1Heading;
        private long costMs;
        /** 分类：hit / ranked_low / miss —— 分别对应 命中、召回了但排得后、压根没召回 */
        private String verdict;
    }
}
