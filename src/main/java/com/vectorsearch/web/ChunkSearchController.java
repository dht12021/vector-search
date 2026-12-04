package com.vectorsearch.web;

import com.vectorsearch.common.ApiResult;
import com.vectorsearch.service.RetrievalService;
import com.vectorsearch.web.dto.SearchRequest;
import com.vectorsearch.web.dto.SearchResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 检索接口：三路召回 + RRF 融合。
 *
 * <pre>
 * curl -X POST http://localhost:8892/api/chunk/search \
 *      -H "Content-Type: application/json" \
 *      -d '{"query":"水平方向施工安装工艺","topK":5}'
 * </pre>
 */
@Slf4j
@RestController
@RequestMapping("/api/chunk")
public class ChunkSearchController {

    private final RetrievalService retrievalService;

    public ChunkSearchController(RetrievalService retrievalService) {
        this.retrievalService = retrievalService;
    }

    /**
     * 执行检索。
     *
     * <p>两种模式共用一个接口：</p>
     * <ul>
     *   <li>默认 single：一句话查询，query 必填；</li>
     *   <li>mode=outline：标书生成用的大纲检索，keywords（或 query）至少要有一个，
     *       outlinePath 可选，只做层级加权。</li>
     * </ul>
     *
     * @param request 查询条件：query 或 keywords、topK 默认 5、fileId 可空表示全库
     * @return 融合结果 + 各路召回统计
     */
    @PostMapping("/search")
    public ApiResult<SearchResponse> search(@RequestBody SearchRequest request) {
        if (request == null) {
            return ApiResult.fail("request 不能为空");
        }
        boolean outline = request.getMode() != null && "outline".equalsIgnoreCase(request.getMode().trim());
        try {
            if (outline) {
                boolean hasKeywords = request.getKeywords() != null && !request.getKeywords().trim().isEmpty();
                boolean hasQuery = request.getQuery() != null && !request.getQuery().trim().isEmpty();
                if (!hasKeywords && !hasQuery) {
                    return ApiResult.fail("大纲检索需要 keywords 或 query");
                }
                return ApiResult.ok(retrievalService.outlineSearch(request));
            }
            if (request.getQuery() == null || request.getQuery().trim().isEmpty()) {
                return ApiResult.fail("query 不能为空");
            }
            return ApiResult.ok(retrievalService.search(request));
        } catch (Exception e) {
            log.error("检索失败：{}", request.getQuery(), e);
            return ApiResult.fail("检索失败：" + e.getMessage());
        }
    }
}
