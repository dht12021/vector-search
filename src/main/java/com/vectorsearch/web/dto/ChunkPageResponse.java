package com.vectorsearch.web.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * 片段分页响应。
 */
public class ChunkPageResponse {

    /** 总行数 */
    private long total;

    /** 当前页码，从 1 开始 */
    private long page;

    /** 每页条数 */
    private long size;

    /** 总页数 */
    private long pages;

    /** 当前页数据 */
    private List<ChunkRow> records = new ArrayList<>();

    public long getTotal() {
        return total;
    }

    public void setTotal(long total) {
        this.total = total;
    }

    public long getPage() {
        return page;
    }

    public void setPage(long page) {
        this.page = page;
    }

    public long getSize() {
        return size;
    }

    public void setSize(long size) {
        this.size = size;
    }

    public long getPages() {
        return pages;
    }

    public void setPages(long pages) {
        this.pages = pages;
    }

    public List<ChunkRow> getRecords() {
        return records;
    }

    public void setRecords(List<ChunkRow> records) {
        this.records = records;
    }
}
