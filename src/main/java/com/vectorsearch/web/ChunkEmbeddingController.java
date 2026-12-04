package com.vectorsearch.web;

import com.vectorsearch.common.ApiResult;
import com.vectorsearch.service.DashboardService;
import com.vectorsearch.service.EmbeddingBackfillService;
import com.vectorsearch.web.dto.DashboardData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运维类接口：向量补偿 + 数据大板。
 *
 * <pre>
 * 同步补偿：curl -X POST "http://localhost:8892/api/chunk/revectorize?limit=2000"
 * 异步补偿：curl -X POST "http://localhost:8892/api/chunk/revectorize/async"
 * 查进度：  curl "http://localhost:8892/api/chunk/revectorize/status"
 * 大板：    curl "http://localhost:8892/api/chunk/dashboard"
 * </pre>
 */
@Slf4j
@RestController
@RequestMapping("/api/chunk")
public class ChunkEmbeddingController {

    private final EmbeddingBackfillService embeddingBackfillService;
    private final DashboardService dashboardService;

    public ChunkEmbeddingController(EmbeddingBackfillService embeddingBackfillService,
                                    DashboardService dashboardService) {
        this.embeddingBackfillService = embeddingBackfillService;
        this.dashboardService = dashboardService;
    }

    /**
     * 同步补偿向量化（跑完才返回，1267 条约 100 秒，适合 curl / 定时任务）。
     *
     * @param limit 本次最多处理多少条，默认 2000
     * @return 扫描/成功/失败条数、维度、耗时
     */
    @PostMapping("/revectorize")
    public ApiResult<EmbeddingBackfillService.Progress> revectorize(
            @RequestParam(value = "limit", required = false, defaultValue = "2000") int limit) {
        try {
            return ApiResult.ok(embeddingBackfillService.backfill(limit));
        } catch (Exception e) {
            log.error("补偿向量化失败", e);
            return ApiResult.fail("补偿向量化失败：" + e.getMessage());
        }
    }

    /**
     * 异步补偿向量化（页面按钮用这个，立即返回，前端轮询 /revectorize/status）。
     *
     * @param limit 本次最多处理多少条，默认 2000
     * @return 是否启动成功；已有任务在跑时 started=false
     */
    @PostMapping("/revectorize/async")
    public ApiResult<Boolean> revectorizeAsync(
            @RequestParam(value = "limit", required = false, defaultValue = "2000") int limit) {
        try {
            boolean started = embeddingBackfillService.startAsync(limit);
            return ApiResult.ok(started);
        } catch (Exception e) {
            log.error("启动异步补偿失败", e);
            return ApiResult.fail("启动失败：" + e.getMessage());
        }
    }

    /**
     * 查询补偿进度。
     *
     * @return 运行状态、已扫描/成功/失败条数、百分比、剩余待处理数
     */
    @GetMapping("/revectorize/status")
    public ApiResult<EmbeddingBackfillService.Progress> revectorizeStatus() {
        return ApiResult.ok(embeddingBackfillService.progress());
    }

    /**
     * 数据大板：总量、向量化状态、字数分布、文件明细。
     *
     * @return 大板数据
     */
    @GetMapping("/dashboard")
    public ApiResult<DashboardData> dashboard() {
        return ApiResult.ok(dashboardService.load());
    }
}
