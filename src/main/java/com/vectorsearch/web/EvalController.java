package com.vectorsearch.web;

import com.vectorsearch.common.ApiResult;
import com.vectorsearch.service.EvalService;
import com.vectorsearch.web.dto.EvalGoldSet;
import com.vectorsearch.web.dto.EvalReport;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 评估接口：读/存评估集、生成草稿、跑消融评估。
 *
 * <pre>
 * 生成草稿：curl -X POST "http://localhost:8892/api/eval/draft?limit=40"
 * 跑评估：  curl -X POST "http://localhost:8892/api/eval/run?topK=5"
 * </pre>
 */
@Slf4j
@RestController
@RequestMapping("/api/eval")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    /**
     * 读取评估集内容，页面用 textarea 展示和编辑。
     *
     * @param path 文件路径，空则默认 data/eval/gold.json
     * @return 评估集对象 + 绝对路径
     */
    @GetMapping("/gold")
    public ApiResult<Map<String, Object>> gold(
            @RequestParam(value = "path", required = false) String path) {
        try {
            EvalGoldSet set = evalService.load(path);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("set", set);
            data.put("path", path == null || path.trim().isEmpty() ? EvalService.DEFAULT_PATH : path);
            return ApiResult.ok(data);
        } catch (Exception e) {
            return ApiResult.fail(e.getMessage());
        }
    }

    /**
     * 保存评估集（页面编辑后回写）。
     *
     * @param body {path, content}，content 是完整 JSON 文本
     * @return 题目条数
     */
    @PostMapping("/gold")
    public ApiResult<Integer> save(@RequestBody Map<String, String> body) {
        try {
            String path = body.get("path");
            String content = body.get("content");
            if (content == null || content.trim().isEmpty()) {
                return ApiResult.fail("content 不能为空");
            }
            return ApiResult.ok(evalService.save(path, content));
        } catch (Exception e) {
            log.warn("保存评估集失败：{}", e.getMessage());
            return ApiResult.fail("保存失败：" + e.getMessage());
        }
    }

    /**
     * 生成草稿评估集：末级标题当 query，片段自己当标准答案。
     *
     * @param limit 条数，默认 40
     * @param path  保存路径，默认 data/eval/gold.json
     * @return 生成条数 + 路径
     */
    @PostMapping("/draft")
    public ApiResult<Map<String, Object>> draft(
            @RequestParam(value = "limit", required = false, defaultValue = "40") int limit,
            @RequestParam(value = "path", required = false) String path) {
        try {
            int count = evalService.generateDraft(limit, path);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("count", count);
            data.put("path", path == null || path.trim().isEmpty() ? EvalService.DEFAULT_PATH : path);
            return ApiResult.ok(data);
        } catch (Exception e) {
            log.warn("生成草稿评估集失败：{}", e.getMessage());
            return ApiResult.fail("生成失败：" + e.getMessage());
        }
    }

    /**
     * 跑评估：四组模式依次执行（三路融合 / 只标题 / 只全文 / 只向量）。
     *
     * <p>新增的权重与 RRF 参数都可不传，不传即走 {@code RetrievalService} 里的默认常量，
     * 所以老调用方式完全不受影响。页面调参网格就是靠这几个参数做对比的。</p>
     *
     * @param path        评估集路径
     * @param topK        命中判定条数，默认 5
     * @param onlyAll     true 只跑"三路融合"，调参时用，省四分之三时间
     * @param headingWeight  标题路权重
     * @param fulltextWeight 全文路权重
     * @param vectorWeight   向量路权重
     * @param rrfK           RRF 平滑常数
     * @return 指标 + 明细
     */
    @PostMapping("/run")
    public ApiResult<EvalReport> run(
            @RequestParam(value = "path", required = false) String path,
            @RequestParam(value = "topK", required = false, defaultValue = "5") int topK,
            @RequestParam(value = "onlyAll", required = false, defaultValue = "false") boolean onlyAll,
            @RequestParam(value = "headingWeight", required = false) Double headingWeight,
            @RequestParam(value = "fulltextWeight", required = false) Double fulltextWeight,
            @RequestParam(value = "vectorWeight", required = false) Double vectorWeight,
            @RequestParam(value = "rrfK", required = false) Integer rrfK) {
        try {
            return ApiResult.ok(evalService.run(path, topK, onlyAll,
                    headingWeight, fulltextWeight, vectorWeight, rrfK));
        } catch (Exception e) {
            log.warn("评估失败：{}", e.getMessage());
            return ApiResult.fail("评估失败：" + e.getMessage());
        }
    }
}
