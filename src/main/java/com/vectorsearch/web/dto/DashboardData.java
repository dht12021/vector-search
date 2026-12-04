package com.vectorsearch.web.dto;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/**
 * 数据大板的聚合结构：一次请求返回页面要的全部数字，前端不再零碎拼接口。
 *
 * <p>分成四块：总量、向量化状态、字数分布、文件明细；
 * 覆盖率、占用大小这类派生指标在 Java 里算，避免前端各写一套公式。</p>
 */
@Data
public class DashboardData {

    /** 总量指标 */
    private Overview overview;
    /** 向量化状态 */
    private VectorInfo vector;
    /** 图片资产 */
    private ImageInfo images;
    /** 图片类型分布（text/seal/photo/table/other） */
    private List<ImageKind> imageKinds = new ArrayList<>();
    /** 字数分布（已带区间标签，前端直接画条） */
    private List<Bucket> buckets = new ArrayList<>();
    /** 文件明细 */
    private List<FileItem> files = new ArrayList<>();
    /** 逻辑删除的历史版本条数 */
    private long deletedHistory;
    /** 生成时间戳（毫秒），前端显示"刷新于 xx:xx" */
    private long generatedAt;

    /** 总量指标 */
    @Data
    public static class Overview {
        /** 片段总数 */
        private long chunkCount;
        /** 文件数 */
        private long fileCount;
        /** 总字数 */
        private long totalChars;
        /** 平均片段字数 */
        private double avgChars;
        /** 最长片段字数 */
        private int maxChars;
        /** 最短片段字数 */
        private int minChars;
        /** 不同标题路径数（约等于章节数） */
        private long headingCount;
    }

    /** 向量化状态 */
    @Data
    public static class VectorInfo {
        /** 已向量化 */
        private long done;
        /** 待处理 */
        private long pending;
        /** 失败 */
        private long failed;
        /** 向量维度 */
        private int dimension;
        /** 向量总字节 */
        private long embeddingBytes;
        /** 覆盖率 0~100，Java 这边算好 */
        private double coverage;
        /** 单条向量字节（=维度×4），前端提示容量时用 */
        private int bytesPerVector;
    }

    /** SQL 里分桶的原始计数，由 Service 转成 Bucket 列表 */
    @Data
    public static class BucketCounts {
        private long b0;
        private long b1;
        private long b2;
        private long b3;
        private long b4;
        private long b5;
    }

    /** 字数区间分桶结果 */
    @Data
    public static class Bucket {
        /** 区间标签，如 "200~400" */
        private String label;
        /** 片段数 */
        private long count;

        public Bucket(String label, long count) {
            this.label = label;
            this.count = count;
        }
    }

    /**
     * 图片资产总览。
     *
     * <p>图片不是独立召回通道，但它是"图里的字"的唯一来源：OCR 文本和 caption
     * 都会并进片段的 content_tokens。所以大板上要能看到"多少张图、多少张读出了字、
     * 多少张被模型描述过"，否则检索命中图内文字时没法解释来源。</p>
     */
    @Data
    public static class ImageInfo {
        /** 图片总数（未逻辑删除） */
        private long total;
        /** 至少有 1 张图的片段数 */
        private long chunkCovered;
        /** OCR 读出文字的图片数 */
        private long ocrDone;
        /** 多模态生成过描述的图片数 */
        private long captionDone;
        /** 两个都没拿到的图片数（装饰图或接口失败） */
        private long emptyCount;
        /** 图片二进制总字节 */
        private long totalBytes;
        /** OCR 覆盖率 0~100，Java 算好 */
        private double ocrCoverage;
        /** 多模态覆盖率 0~100 */
        private double captionCoverage;
        /** 平均每张图字节 */
        private long avgBytes;
    }

    /** 图片类型分布：text=文字型，seal=印章，photo=照片，table=表格截图，other=其他/未判定 */
    @Data
    public static class ImageKind {
        private String kind;
        private String label;
        private long count;

        public ImageKind(String kind, String label, long count) {
            this.kind = kind;
            this.label = label;
            this.count = count;
        }
    }

    /** SQL 分组结果的原样承载（列名 kind / cnt），由 Service 转成 ImageKind */
    @Data
    public static class ImageKindRow {
        private String kind;
        private long cnt;
    }

    /** 按文件统计的图片数，Service 用它回填到 FileItem */
    @Data
    public static class ImageFileCount {
        private Long fileId;
        private long imageCount;
    }

    /** 文件明细行 */
    @Data
    public static class FileItem {
        private Long fileId;
        private String fileName;
        private long chunkCount;
        private long totalChars;
        private double avgChars;
        private int maxChars;
        /** 已向量化条数 */
        private long vectorCount;
        /** 该文件的图片数 */
        private long imageCount;
        private int version;
        private java.util.Date createTime;
    }
}
