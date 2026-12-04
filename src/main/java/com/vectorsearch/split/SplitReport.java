package com.vectorsearch.split;

import com.vectorsearch.split.model.ChunkDraft;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 切分质量报告。
 *
 * <p>拿到真实文档后先看这几个数，比“感觉切得还行”可靠得多：</p>
 * <ul>
 *   <li>空片段数：大于 0 说明有标题下没内容，需要合并</li>
 *   <li>最短片段：如果只有个位数，说明碎片化严重</li>
 *   <li>标题覆盖率：低于 70% 说明标题识别没生效</li>
 *   <li>字数分布：集中在最小桶说明切得太碎</li>
 * </ul>
 */
public class SplitReport {

    private String fileName;

    private int totalChunks;

    private int totalChars;

    private int minChars;

    private int maxChars;

    private int avgChars;

    /** 有标题路径的片段数 */
    private int headingCoveredChunks;

    /** 表格片段数 */
    private int tableChunks;

    /** 字数分布，桶 -> 片段数 */
    private Map<String, Integer> distribution = new LinkedHashMap<>();

    /**
     * 由片段列表生成报告。
     *
     * @param fileName 文件名
     * @param chunks   片段列表
     * @return 报告
     */
    public static SplitReport of(String fileName, List<ChunkDraft> chunks) {
        SplitReport report = new SplitReport();
        report.fileName = fileName;
        report.totalChunks = chunks.size();

        if (chunks.isEmpty()) {
            report.distribution.put("<80", 0);
            report.distribution.put("80-300", 0);
            report.distribution.put("300-600", 0);
            report.distribution.put("600-1200", 0);
            report.distribution.put(">1200", 0);
            return report;
        }

        int sum = 0;
        report.minChars = Integer.MAX_VALUE;
        report.maxChars = 0;
        for (ChunkDraft chunk : chunks) {
            int len = chunk.getCharCount();
            sum += len;
            report.minChars = Math.min(report.minChars, len);
            report.maxChars = Math.max(report.maxChars, len);
            if (chunk.getHeadingTitle() != null && !chunk.getHeadingTitle().isEmpty()) {
                report.headingCoveredChunks++;
            }
            if (chunk.getChunkType() == ChunkDraft.ChunkType.TABLE) {
                report.tableChunks++;
            }
            report.bucket(len);
        }
        report.totalChars = sum;
        report.avgChars = sum / chunks.size();

        // 固定桶顺序，方便日志里一眼对比
        Map<String, Integer> ordered = new LinkedHashMap<>();
        ordered.put("<80", report.distribution.getOrDefault("<80", 0));
        ordered.put("80-300", report.distribution.getOrDefault("80-300", 0));
        ordered.put("300-600", report.distribution.getOrDefault("300-600", 0));
        ordered.put("600-1200", report.distribution.getOrDefault("600-1200", 0));
        ordered.put(">1200", report.distribution.getOrDefault(">1200", 0));
        report.distribution = ordered;
        return report;
    }

    private void bucket(int len) {
        String key;
        if (len < 80) {
            key = "<80";
        } else if (len < 300) {
            key = "80-300";
        } else if (len < 600) {
            key = "300-600";
        } else if (len <= 1200) {
            key = "600-1200";
        } else {
            key = ">1200";
        }
        distribution.put(key, distribution.getOrDefault(key, 0) + 1);
    }

    /** 标题覆盖率百分比 */
    public int getHeadingCoveragePercent() {
        return totalChunks == 0 ? 0 : (int) (headingCoveredChunks * 100L / totalChunks);
    }

    /** 日志友好的一行摘要 */
    public String summary() {
        return "文件[" + fileName + "] 片段数=" + totalChunks
                + " 总字数=" + totalChars
                + " 最短=" + minChars + " 最长=" + maxChars + " 平均=" + avgChars
                + " 标题覆盖=" + getHeadingCoveragePercent() + "%"
                + " 表格片段=" + tableChunks
                + " 分布=" + distribution;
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

    public int getHeadingCoveredChunks() {
        return headingCoveredChunks;
    }

    public int getTableChunks() {
        return tableChunks;
    }

    public Map<String, Integer> getDistribution() {
        return distribution;
    }
}
