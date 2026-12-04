package com.vectorsearch.web;

import com.vectorsearch.common.ApiResult;
import com.vectorsearch.split.BatchSplitService;
import com.vectorsearch.split.ChunkSplitService;
import com.vectorsearch.split.SplitProperties;
import com.vectorsearch.split.SplitResult;
import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.web.dto.ChunkPreviewResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 切分效果预览接口（不落库，纯调试用）。
 *
 * <p>用法：Postman 或 curl 上传一份 docx，直接看切出来的片段和质量指标。</p>
 *
 * <pre>
 * curl -X POST http://localhost:8892/api/chunk/preview \
 *      -F "file=@D:/docs/售后服务方案.docx"
 * </pre>
 */
@Slf4j
@RestController
@RequestMapping("/api/chunk")
public class ChunkPreviewController {

    /** 单次返回的片段内容最大长度，防止大文档撑爆响应 */
    private static final int MAX_CONTENT_LENGTH = 2000;

    private final ChunkSplitService chunkSplitService;

    private final BatchSplitService batchSplitService;

    public ChunkPreviewController(ChunkSplitService chunkSplitService, BatchSplitService batchSplitService) {
        this.chunkSplitService = chunkSplitService;
        this.batchSplitService = batchSplitService;
    }

    /**
     * 批量切分一个目录下的所有 docx，生成 Markdown 报告。
     *
     * <p>用于拿一批真实文档做验收：跑完直接打开报告文件看，不用逐个上传。</p>
     *
     * @param directory   本地目录绝对路径
     * @param previewSize 每个文件展示几个片段
     * @return 报告文件路径
     */
    @PostMapping("/preview/batch")
    public ApiResult<String> previewBatch(@RequestParam("directory") String directory,
                                          @RequestParam(value = "previewSize", defaultValue = "3") int previewSize) {
        try {
            String reportPath = batchSplitService.reportDirectory(new java.io.File(directory), previewSize);
            return ApiResult.ok(reportPath);
        } catch (Exception e) {
            log.error("批量切分失败：{}", directory, e);
            return ApiResult.fail("批量切分失败：" + e.getMessage());
        }
    }

    /**
     * 预览一份 docx 的切分结果。
     *
     * @param file docx 文件
     * @return 片段明细 + 质量指标
     */
    @PostMapping("/preview")
    public ApiResult<ChunkPreviewResponse> preview(@RequestParam("file") MultipartFile file,
                                                   @RequestParam(value = "minChars", required = false) Integer minChars,
                                                   @RequestParam(value = "maxChars", required = false) Integer maxChars,
                                                   @RequestParam(value = "overlapChars", required = false) Integer overlapChars) {
        if (file == null || file.isEmpty()) {
            return ApiResult.fail("请上传 docx 文件");
        }
        String fileName = file.getOriginalFilename();
        if (fileName == null || !fileName.toLowerCase().endsWith(".docx")) {
            return ApiResult.fail("只支持 .docx；.doc 请先用 Word 另存为 docx，或用 LibreOffice 转换");
        }

        // 调试页面上改了阈值就临时覆盖，不影响配置文件
        SplitProperties override = chunkSplitService.copyDefaultProperties();
        if (minChars != null && minChars > 0) {
            override.setMinChars(minChars);
        }
        if (maxChars != null && maxChars > 0) {
            override.setMaxChars(maxChars);
        }
        if (overlapChars != null && overlapChars >= 0) {
            override.setOverlapChars(overlapChars);
        }

        try {
            SplitResult result = chunkSplitService.split(file.getInputStream(), fileName, override);
            ChunkPreviewResponse response = toResponse(result);
            response.setParamMinChars(override.getMinChars());
            response.setParamMaxChars(override.getMaxChars());
            response.setParamOverlapChars(override.getOverlapChars());
            return ApiResult.ok(response);
        } catch (IOException e) {
            log.error("解析 docx 失败：{}", fileName, e);
            return ApiResult.fail("文件解析失败：" + e.getMessage());
        } catch (Exception e) {
            log.error("切分失败：{}", fileName, e);
            return ApiResult.fail("切分失败：" + e.getMessage());
        }
    }

    /** 转成接口响应对象 */
    private ChunkPreviewResponse toResponse(SplitResult result) {
        ChunkPreviewResponse response = new ChunkPreviewResponse();
        response.fillReport(result.getReport());

        List<ChunkPreviewResponse.ChunkItem> items = new ArrayList<>();
        for (ChunkDraft chunk : result.getChunks()) {
            ChunkPreviewResponse.ChunkItem item = new ChunkPreviewResponse.ChunkItem();
            item.setChunkNo(chunk.getChunkNo());
            item.setHeadingPath(chunk.getHeadingPath());
            item.setHeadingTitle(chunk.getHeadingTitle());
            item.setHeadingLevel(chunk.getHeadingLevel());
            item.setChunkType(chunk.getChunkType().name());
            item.setCharCount(chunk.getCharCount());
            String content = chunk.getContent();
            item.setContent(content.length() > MAX_CONTENT_LENGTH
                    ? content.substring(0, MAX_CONTENT_LENGTH) + "..." : content);
            items.add(item);
        }
        response.setChunks(items);
        return response;
    }
}
