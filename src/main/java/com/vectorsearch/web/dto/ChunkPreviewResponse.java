package com.vectorsearch.web.dto;

import com.vectorsearch.split.SplitReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 切分预览接口的响应体。
 *
 * <p>只用于调试切分效果，不落库，所以字段都按“人眼能看”的方式给全。</p>
 */
public class ChunkPreviewResponse {

    /** 文件名 */
    private String fileName;

    /** 片段总数 */
    private int totalChunks;

    /** 总字数 */
    private int totalChars;

    /** 最短片段字数 */
    private int minChars;

    /** 最长片段字数 */
    private int maxChars;

    /** 平均片段字数 */
    private int avgChars;

    /** 标题覆盖率（百分比） */
    private int headingCoveragePercent;

    /** 表格片段数 */
    private int tableChunks;

    /** 字数分布 */
    private Map<String, Integer> distribution;

    /** 本次使用的 minChars 阈值 */
    private int paramMinChars;

    /** 本次使用的 maxChars 阈值 */
    private int paramMaxChars;

    /** 本次使用的 overlapChars 阈值 */
    private int paramOverlapChars;

    /** 片段明细 */
    private List<ChunkItem> chunks = new ArrayList<>();

    /**
     * 从切分报告填充统计字段。
     *
     * @param report 报告
     */
    public void fillReport(SplitReport report) {
        this.fileName = report.getFileName();
        this.totalChunks = report.getTotalChunks();
        this.totalChars = report.getTotalChars();
        this.minChars = report.getMinChars();
        this.maxChars = report.getMaxChars();
        this.avgChars = report.getAvgChars();
        this.headingCoveragePercent = report.getHeadingCoveragePercent();
        this.tableChunks = report.getTableChunks();
        this.distribution = report.getDistribution();
    }

    /** 单个片段 */
    public static class ChunkItem {

        private int chunkNo;

        private String headingPath;

        private String headingTitle;

        private int headingLevel;

        private String chunkType;

        private int charCount;

        private String content;

        public int getChunkNo() {
            return chunkNo;
        }

        public void setChunkNo(int chunkNo) {
            this.chunkNo = chunkNo;
        }

        public String getHeadingPath() {
            return headingPath;
        }

        public void setHeadingPath(String headingPath) {
            this.headingPath = headingPath;
        }

        public String getHeadingTitle() {
            return headingTitle;
        }

        public void setHeadingTitle(String headingTitle) {
            this.headingTitle = headingTitle;
        }

        public int getHeadingLevel() {
            return headingLevel;
        }

        public void setHeadingLevel(int headingLevel) {
            this.headingLevel = headingLevel;
        }

        public String getChunkType() {
            return chunkType;
        }

        public void setChunkType(String chunkType) {
            this.chunkType = chunkType;
        }

        public int getCharCount() {
            return charCount;
        }

        public void setCharCount(int charCount) {
            this.charCount = charCount;
        }

        public String getContent() {
            return content;
        }

        public void setContent(String content) {
            this.content = content;
        }
    }

    public String getFileName() {
        return fileName;
    }

    public int getTotalChunks() {
        return totalChunks;
    }

    public int getTotalChars() {
        return totalChars;
    }

    public int getMinChars() {
        return minChars;
    }

    public int getMaxChars() {
        return maxChars;
    }

    public int getAvgChars() {
        return avgChars;
    }

    public int getHeadingCoveragePercent() {
        return headingCoveragePercent;
    }

    public int getTableChunks() {
        return tableChunks;
    }

    public Map<String, Integer> getDistribution() {
        return distribution;
    }

    public int getParamMinChars() {
        return paramMinChars;
    }

    public void setParamMinChars(int paramMinChars) {
        this.paramMinChars = paramMinChars;
    }

    public int getParamMaxChars() {
        return paramMaxChars;
    }

    public void setParamMaxChars(int paramMaxChars) {
        this.paramMaxChars = paramMaxChars;
    }

    public int getParamOverlapChars() {
        return paramOverlapChars;
    }

    public void setParamOverlapChars(int paramOverlapChars) {
        this.paramOverlapChars = paramOverlapChars;
    }

    public List<ChunkItem> getChunks() {
        return chunks;
    }

    public void setChunks(List<ChunkItem> chunks) {
        this.chunks = chunks;
    }
}
