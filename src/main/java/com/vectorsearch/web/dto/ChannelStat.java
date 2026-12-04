package com.vectorsearch.web.dto;

/**
 * 单路召回的运行情况，检索调试页用来展示"哪一路出了多少条、花了多久、为什么跳过"。
 */
public class ChannelStat {

    /** 通道名：heading / fulltext / vector */
    private String name;

    /** 召回条数 */
    private int hitCount;

    /** 状态：ok / skipped / error */
    private String status;

    /** 补充说明，比如跳过原因、异常信息 */
    private String detail;

    /** 耗时（毫秒） */
    private long costMs;

    public ChannelStat() {
    }

    public ChannelStat(String name, int hitCount, String status, String detail, long costMs) {
        this.name = name;
        this.hitCount = hitCount;
        this.status = status;
        this.detail = detail;
        this.costMs = costMs;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getHitCount() {
        return hitCount;
    }

    public void setHitCount(int hitCount) {
        this.hitCount = hitCount;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public long getCostMs() {
        return costMs;
    }

    public void setCostMs(long costMs) {
        this.costMs = costMs;
    }
}
