package com.vectorsearch.web.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * 检索响应。
 */
public class SearchResponse {

    /** 原始查询 */
    private String query;

    /** 总耗时（毫秒） */
    private long costMs;

    /** 三路召回各自的运行情况 */
    private List<ChannelStat> channels = new ArrayList<>();

    /** 融合排序后的命中结果 */
    private List<SearchHit> results = new ArrayList<>();

    /**
     * 整章候选：大纲给的是章级节点时才有值，null 表示没定位到。
     *
     * <p>和 results 并列而不是塞进结果列表：它不是一个"候选片段"，
     * 而是"这一章的所有片段汇总"，前端单独一张卡片展示。</p>
     */
    private WholeSection wholeSection;

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public long getCostMs() {
        return costMs;
    }

    public void setCostMs(long costMs) {
        this.costMs = costMs;
    }

    public List<ChannelStat> getChannels() {
        return channels;
    }

    public void setChannels(List<ChannelStat> channels) {
        this.channels = channels;
    }

    public List<SearchHit> getResults() {
        return results;
    }

    public void setResults(List<SearchHit> results) {
        this.results = results;
    }

    public WholeSection getWholeSection() {
        return wholeSection;
    }

    public void setWholeSection(WholeSection wholeSection) {
        this.wholeSection = wholeSection;
    }
}
