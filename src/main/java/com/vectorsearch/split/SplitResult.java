package com.vectorsearch.split;

import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.split.model.DocImage;
import java.util.ArrayList;
import java.util.List;

/**
 * 一次切分的结果：片段列表 + 质量报告 + 原文的图片与 body 元素数。
 *
 * <p>图片和 body 元素数虽然不属于"切分"，但入库时要用它们落盘和定位，
 * 而它们又必须和元素列表来自同一次解析（两次打开文件可能对不上），
 * 所以跟着结果一起带出来。</p>
 */
public class SplitResult {

    private final String fileName;

    private final List<ChunkDraft> chunks;

    private final SplitReport report;

    /** 原文 body 元素总数 */
    private int bodyElementCount;

    /** 原文所有图片 */
    private List<DocImage> images = new ArrayList<>();

    public SplitResult(String fileName, List<ChunkDraft> chunks) {
        this.fileName = fileName;
        this.chunks = chunks;
        this.report = SplitReport.of(fileName, chunks);
    }

    public String getFileName() {
        return fileName;
    }

    public List<ChunkDraft> getChunks() {
        return chunks;
    }

    public SplitReport getReport() {
        return report;
    }

    public int getBodyElementCount() {
        return bodyElementCount;
    }

    public void setBodyElementCount(int bodyElementCount) {
        this.bodyElementCount = bodyElementCount;
    }

    public List<DocImage> getImages() {
        return images;
    }

    public void setImages(List<DocImage> images) {
        this.images = images;
    }
}
