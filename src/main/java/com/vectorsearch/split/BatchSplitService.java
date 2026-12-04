package com.vectorsearch.split;

import com.vectorsearch.split.model.ChunkDraft;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 批量切分 + 生成 Markdown 报告，用于拿一批真实文档做效果验收。
 *
 * <p>报告里既有汇总指标，也有每个文件前几个片段的内容预览，
 * 直接看就能判断“切得对不对”，不需要写代码。</p>
 */
@Slf4j
@Service
public class BatchSplitService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final ChunkSplitService chunkSplitService;

    public BatchSplitService(ChunkSplitService chunkSplitService) {
        this.chunkSplitService = chunkSplitService;
    }

    /**
     * 扫描目录下的所有 docx，逐个切分并生成报告文件。
     *
     * @param directory   目录
     * @param previewSize 每个文件在报告里展示几个片段
     * @return 报告文件的绝对路径
     * @throws IOException 读写失败
     */
    public String reportDirectory(File directory, int previewSize) throws IOException {
        if (directory == null || !directory.isDirectory()) {
            throw new IllegalArgumentException("目录不存在：" + (directory == null ? "null" : directory.getAbsolutePath()));
        }
        File[] files = directory.listFiles((dir, name) -> name.toLowerCase().endsWith(".docx"));
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("目录下没有 docx 文件：" + directory.getAbsolutePath());
        }
        Arrays.sort(files, Comparator.comparing(File::getName));

        StringBuilder md = new StringBuilder();
        md.append("# 切分质量报告\n\n");
        md.append("- 目录：`").append(directory.getAbsolutePath()).append("`\n");
        md.append("- 生成时间：").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))).append("\n");
        md.append("- 文件数：").append(files.length).append("\n\n");
        md.append("| 文件 | 片段数 | 总字数 | 最短 | 最长 | 平均 | 标题覆盖 | 表格片段 |\n");
        md.append("| --- | --- | --- | --- | --- | --- | --- | --- |\n");

        List<String> details = new ArrayList<>();
        int failed = 0;

        for (File file : files) {
            try {
                SplitResult result = chunkSplitService.split(file);
                SplitReport report = result.getReport();
                md.append("| ").append(file.getName())
                        .append(" | ").append(report.getTotalChunks())
                        .append(" | ").append(report.getTotalChars())
                        .append(" | ").append(report.getMinChars())
                        .append(" | ").append(report.getMaxChars())
                        .append(" | ").append(report.getAvgChars())
                        .append(" | ").append(report.getHeadingCoveragePercent()).append("%")
                        .append(" | ").append(report.getTableChunks())
                        .append(" |\n");
                details.add(buildDetail(file.getName(), result.getChunks(), previewSize));
            } catch (Exception e) {
                failed++;
                log.warn("切分失败：{}，原因：{}", file.getName(), e.getMessage());
                md.append("| ").append(file.getName()).append(" | 解析失败 | - | - | - | - | - | - |\n");
            }
        }

        md.append("\n失败文件数：").append(failed).append("\n\n");
        md.append("---\n\n");
        for (String detail : details) {
            md.append(detail).append("\n");
        }

        String reportName = "split-report-" + LocalDateTime.now().format(TS) + ".md";
        File reportFile = new File(directory, reportName);
        Files.write(reportFile.toPath(), md.toString().getBytes(StandardCharsets.UTF_8));
        log.info("切分报告已生成：{}", reportFile.getAbsolutePath());
        return reportFile.getAbsolutePath();
    }

    /** 每个文件的详情：前 N 个片段的结构与内容预览 */
    private String buildDetail(String fileName, List<ChunkDraft> chunks, int previewSize) {
        StringBuilder sb = new StringBuilder();
        sb.append("## ").append(fileName).append("\n\n");

        int limit = Math.min(previewSize, chunks.size());
        for (int i = 0; i < limit; i++) {
            ChunkDraft chunk = chunks.get(i);
            sb.append("**#").append(chunk.getChunkNo()).append(" · ")
                    .append(chunk.getChunkType()).append(" · ")
                    .append(chunk.getCharCount()).append(" 字**\n\n");
            sb.append("- 路径：`").append(chunk.getHeadingPath()).append("`\n");
            sb.append("- 内容：\n\n```\n")
                    .append(abbreviate(chunk.getContent(), 200))
                    .append("\n```\n\n");
        }
        if (chunks.size() > limit) {
            sb.append("> 其余 ").append(chunks.size() - limit).append(" 个片段略\n\n");
        }
        return sb.toString();
    }

    private String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        String flat = text.replace("\r", "");
        return flat.length() <= max ? flat : flat.substring(0, max) + "\n...(截断)";
    }
}
