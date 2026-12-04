package com.vectorsearch.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.web.dto.EvalGoldSet;
import com.vectorsearch.web.dto.EvalReport;
import com.vectorsearch.web.dto.SearchHit;
import com.vectorsearch.web.dto.SearchRequest;
import com.vectorsearch.web.dto.SearchResponse;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 评估服务：跑评估集，算 Recall@5 / MRR@10 / 命中@1，并做四组消融对比。
 *
 * <p>指标口径：
 * <ul>
 *   <li>Recall@5 —— 正确答案有没有进前 5，进就是 1；这是主指标，用户翻 5 条找不到就基本废了；</li>
 *   <li>MRR@10 —— 正确片段名次的倒数（第 1 名 1.0、第 2 名 0.5、第 10 名 0.1、没进 10 名 0），衡量"排得够不够前"；</li>
 *   <li>命中@1 —— Top1 就是正确答案的比例，衡量"首条可用率"。</li>
 * </ul>
 *
 * <p>四组模式依次跑同一批题目，用来判断融合是否真的比单路更强。</p>
 */
@Slf4j
@Service
public class EvalService {

    /** 默认评估集路径，相对项目根目录 */
    public static final String DEFAULT_PATH = "data/eval/gold.json";

    /** 评估并发度：单题要等一次 query 向量化（400~700ms），串行 40 题要两分钟，调参没法用；
     * 也不能太高，会把数据库连接池和 embedding 网关同时压满。 */
    private static final int EVAL_PARALLELISM = 6;

    private final RetrievalService retrievalService;
    private final MaterialChunkMapper materialChunkMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public EvalService(RetrievalService retrievalService, MaterialChunkMapper materialChunkMapper) {
        this.retrievalService = retrievalService;
        this.materialChunkMapper = materialChunkMapper;
    }

    /**
     * 读取评估集。
     *
     * @param path 文件路径，空则用默认
     * @return 评估集
     * @throws Exception 文件不存在或格式不对
     */
    public EvalGoldSet load(String path) throws Exception {
        File file = resolve(path);
        if (!file.exists()) {
            throw new IllegalStateException("评估集不存在：" + file.getAbsolutePath()
                    + "，可以先点「生成草稿评估集」");
        }
        EvalGoldSet set = objectMapper.readValue(file, EvalGoldSet.class);
        if (set.getItems() == null || set.getItems().isEmpty()) {
            throw new IllegalStateException("评估集里没有题目：" + file.getAbsolutePath());
        }
        return set;
    }

    /**
     * 把页面提交的 JSON 存回文件，顺带校验能不能解析。
     *
     * @param path    文件路径
     * @param content JSON 内容
     * @return 题目数
     * @throws Exception 解析失败
     */
    public int save(String path, String content) throws Exception {
        EvalGoldSet set = objectMapper.readValue(content, EvalGoldSet.class);
        if (set.getItems() == null || set.getItems().isEmpty()) {
            throw new IllegalStateException("至少要有 1 条题目");
        }
        File file = resolve(path);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("无法创建目录：" + parent.getAbsolutePath());
        }
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        log.info("评估集已保存：{} 条题 → {}", set.getItems().size(), file.getAbsolutePath());
        return set.getItems().size();
    }

    /**
     * 生成草稿评估集：用末级标题当 query，片段自己当标准答案。
     *
     * <p>这批题目的指标最高（标题直查本来就该中），是用来"跑通链路 + 压测排序"的，
     * 不代表真实效果。真正要调参还得靠人工改写成口语化问法。</p>
     *
     * @param limit 生成多少条
     * @param path  保存路径，空则默认
     * @return 保存后的题目数
     * @throws Exception 写文件失败
     */
    public int generateDraft(int limit, String path) throws Exception {
        int want = limit <= 0 ? 40 : limit;
        List<MaterialChunk> rows = materialChunkMapper.selectDraftGroups();
        if (rows.isEmpty()) {
            throw new IllegalStateException("库里没有可用的已向量化片段，先入库再生成草稿");
        }

        // 按末级标题聚合成"一道题多个正确答案"。
        // LinkedHashMap 保证顺序稳定（标题短的先出，便于人工审阅时先看到主干章节）。
        Map<String, List<Long>> grouped = new LinkedHashMap<String, List<Long>>();
        for (MaterialChunk row : rows) {
            String title = row.getHeadingTitle();
            if (title == null || title.trim().isEmpty()) {
                continue;
            }
            title = title.trim();
            List<Long> ids = grouped.get(title);
            if (ids == null) {
                ids = new ArrayList<Long>(4);
                grouped.put(title, ids);
            }
            // 同一标题下超过 5 处就不再收（Top5 也放不下更多，继续收只会稀释判定）
            if (ids.size() < 5) {
                ids.add(row.getId());
            }
        }

        EvalGoldSet set = new EvalGoldSet();
        set.setName("自动草稿评估集");
        set.setNote("query 取末级标题（已按标题去重），goldIds 是同标题下的全部片段，命中任意一处即算对；"
                + "用于跑通链路，不代表真实效果");
        List<EvalGoldSet.Item> items = new ArrayList<EvalGoldSet.Item>(want);
        for (Map.Entry<String, List<Long>> entry : grouped.entrySet()) {
            if (items.size() >= want) {
                break;
            }
            EvalGoldSet.Item item = new EvalGoldSet.Item();
            item.setQuery(entry.getKey());
            item.setGoldIds(new ArrayList<Long>(entry.getValue()));
            item.setType("heading");
            item.setRemark("同标题片段共 " + entry.getValue().size() + " 处");
            items.add(item);
        }
        set.setItems(items);

        File file = resolve(path);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("无法创建目录：" + parent.getAbsolutePath());
        }
        String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(set);
        Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
        log.info("草稿评估集已生成：{} 条 → {}", items.size(), file.getAbsolutePath());
        return items.size();
    }

    /**
     * 跑评估：同一批题目依次过四种模式。
     *
     * @param path        评估集路径，空则默认
     * @param topK        命中判定的 topK，默认 5（MRR 固定按 10 算）
     * @param onlyAll     true 时只跑"三路融合"一组，调参时用这个快速试（省四分之三时间）
     * @param wHeading    标题路权重，null 走默认
     * @param wFulltext   全文路权重，null 走默认
     * @param wVector     向量路权重，null 走默认
     * @param rrfK        RRF 平滑常数，null 走默认
     * @return 四组指标 + 明细 + badcase
     * @throws Exception 评估集读取失败
     */
    public EvalReport run(String path, int topK, boolean onlyAll,
                          Double wHeading, Double wFulltext, Double wVector, Integer rrfK)
            throws Exception {
        long start = System.currentTimeMillis();
        EvalGoldSet set = load(path);
        int k = topK <= 0 ? 5 : Math.min(50, topK);
        Tuning tuning = new Tuning(wHeading, wFulltext, wVector, rrfK);

        EvalReport report = new EvalReport();
        report.setPath(resolve(path).getAbsolutePath());
        report.setName(set.getName());
        report.setTotal(set.getItems().size());
        // 回带本次使用的参数，页面历史对比才有据可查
        report.setTuning(tuning.toLabel());

        // 四种模式：三路全开作为基线，另外三个各关两路。
        // 明细直接由"三路全开"那一组顺手收集，不再为明细单独再跑 40 次检索。
        List<EvalReport.ItemResult> details = new ArrayList<EvalReport.ItemResult>(set.getItems().size());
        report.getModes().add(runMode(set, "all", "三路融合", null, null, null, k, tuning, details));
        if (!onlyAll) {
            report.getModes().add(runMode(set, "heading", "只标题", true, false, false, k, tuning, null));
            report.getModes().add(runMode(set, "fulltext", "只全文", false, true, false, k, tuning, null));
            report.getModes().add(runMode(set, "vector", "只向量", false, false, true, k, tuning, null));
        }

        report.setDetails(details);
        report.setCostMs(System.currentTimeMillis() - start);

        log.info("评估完成：{} 条题，融合 Recall@{}={}% MRR={}，参数 {}，耗时 {}ms",
                set.getItems().size(), k,
                String.format("%.1f", report.getModes().get(0).getRecall5()),
                String.format("%.3f", report.getModes().get(0).getMrr10()),
                tuning.toLabel(), report.getCostMs());
        return report;
    }

    /**
     * 跑一个模式：所有题目并发执行并统计指标；传入 detailsOut 时顺带收集逐题明细。
     *
     * <p>为什么要并发：单题检索里含 query 向量化（一次 400~700ms 的网络往返），
     * 40 题串行就是两分钟，调参时根本没法接着试第二组。并发度取 4~6 足够，
     * 再高只会把数据库连接池和 embedding 网关同时打满。</p>
     *
     * <p>为什么明细在这里顺手收：明细用的本来就是"三路全开"那一组，
     * 之前单独再跑一遍等于把最贵的一组重复执行了 40 次。</p>
     *
     * @param set        评估集
     * @param mode       模式键
     * @param label      展示名
     * @param heading    标题开关，null 表示走默认（全开）
     * @param fulltext   全文开关
     * @param vector     向量开关
     * @param k          topK
     * @param tuning     调参组合
     * @param detailsOut 非空时按题目原顺序填充明细
     * @return 模式指标
     */
    private EvalReport.ModeReport runMode(EvalGoldSet set, String mode, String label,
                                          Boolean heading, Boolean fulltext, Boolean vector,
                                          int k, Tuning tuning,
                                          List<EvalReport.ItemResult> detailsOut) {
        EvalReport.ModeReport mr = new EvalReport.ModeReport(mode, label);
        List<EvalGoldSet.Item> items = set.getItems();
        int total = items.size();
        if (total == 0) {
            return mr;
        }

        // 按题目下标回填结果：每个线程只写自己那格，天然不会有并发写冲突
        final int[] ranks = new int[total];
        final long[] costs = new long[total];
        final EvalReport.ItemResult[] detailArr =
                detailsOut == null ? null : new EvalReport.ItemResult[total];

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(EVAL_PARALLELISM, total));
        try {
            List<Future<?>> futures = new ArrayList<Future<?>>(total);
            for (int i = 0; i < total; i++) {
                final int idx = i;
                final EvalGoldSet.Item item = items.get(i);
                futures.add(pool.submit(new Runnable() {
                    @Override
                    public void run() {
                        SearchResponse resp = search(item.getQuery(), k, heading, fulltext, vector, tuning);
                        ranks[idx] = firstGoldRank(resp.getResults(), item.getGoldIds());
                        costs[idx] = resp.getCostMs();
                        if (detailArr != null) {
                            detailArr[idx] = buildDetail(item, resp, k);
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (Exception e) {
            // 单题失败不该让整轮评估归零：已跑完的题照常计入，失败的题按"没命中"处理
            log.warn("评估并发执行中断：{}", e.getMessage());
        } finally {
            pool.shutdown();
        }

        double recallSum = 0;
        double mrrSum = 0;
        double hit1Sum = 0;
        long costSum = 0;
        int miss = 0;
        for (int i = 0; i < total; i++) {
            costSum += costs[i];
            int rank = ranks[i];
            if (rank == 0) {
                miss++;
            } else {
                if (rank <= k) {
                    recallSum += 1;
                }
                if (rank <= 10) {
                    mrrSum += 1.0 / rank;
                }
                if (rank == 1) {
                    hit1Sum += 1;
                }
            }
        }

        mr.setRecall5(round1(recallSum / total * 100));
        mr.setMrr10(round3(mrrSum / total));
        mr.setHit1(round1(hit1Sum / total * 100));
        mr.setAvgCostMs(costSum / total);
        mr.setMissCount(miss);

        if (detailsOut != null) {
            for (EvalReport.ItemResult r : detailArr) {
                if (r != null) {
                    detailsOut.add(r);
                }
            }
        }
        return mr;
    }

    /**
     * 把一次检索响应整理成一行明细：命中名次、Top1 是谁、耗时、三类判定。
     *
     * @param item 评估题
     * @param resp 检索结果
     * @param k    topK
     * @return 单题明细
     */
    private EvalReport.ItemResult buildDetail(EvalGoldSet.Item item, SearchResponse resp, int k) {
        EvalReport.ItemResult r = new EvalReport.ItemResult();
        r.setQuery(item.getQuery());
        r.setType(item.getType());
        r.setGoldIds(item.getGoldIds());
        r.setCostMs(resp.getCostMs());

        List<SearchHit> hits = resp.getResults();
        if (hits != null && !hits.isEmpty()) {
            r.setTop1Id(hits.get(0).getChunkId());
            r.setTop1Heading(hits.get(0).getHeadingPath());
        }
        int rank = firstGoldRank(hits, item.getGoldIds());
        r.setHitRank(rank);
        if (hits != null && rank >= 1 && rank <= hits.size()) {
            r.setHitHeading(hits.get(rank - 1).getHeadingPath());
        }
        // 三类问题分开看：召回了排第一、召回了排太后、压根没召回
        r.setVerdict(rank == 1 ? "hit" : (rank > 1 && rank <= k ? "ranked_low" : "miss"));
        return r;
    }

    /**
     * 找出第一个正确答案在结果里的名次。
     *
     * @param hits    检索结果
     * @param goldIds 标准答案集合
     * @return 名次（从 1 开始），没命中返回 0
     */
    private int firstGoldRank(List<SearchHit> hits, List<Long> goldIds) {
        if (goldIds == null || goldIds.isEmpty() || hits == null) {
            return 0;
        }
        for (int i = 0; i < hits.size(); i++) {
            if (goldIds.contains(hits.get(i).getChunkId())) {
                return i + 1;
            }
        }
        return 0;
    }

    /** 组装检索请求并执行 */
    private SearchResponse search(String query, int k, Boolean heading, Boolean fulltext,
                                  Boolean vector, Tuning tuning) {
        SearchRequest req = new SearchRequest();
        req.setQuery(query);
        req.setTopK(k);
        if (heading != null) {
            req.setEnableHeading(heading);
            req.setEnableFulltext(fulltext);
            req.setEnableVector(vector);
        }
        // 只有显式传了参数才覆盖默认值，保证"不传时行为和不加参数的老接口完全一致"
        if (tuning != null) {
            if (tuning.wHeading != null) {
                req.setHeadingWeight(tuning.wHeading);
            }
            if (tuning.wFulltext != null) {
                req.setFulltextWeight(tuning.wFulltext);
            }
            if (tuning.wVector != null) {
                req.setVectorWeight(tuning.wVector);
            }
            if (tuning.rrfK != null) {
                req.setRrfK(tuning.rrfK);
            }
        }
        return retrievalService.search(req);
    }

    /**
     * 本次评估使用的调参组合。字段为 null 表示走 {@link RetrievalService} 里的默认常量。
     *
     * <p>做成一个不可变的小对象往下传，比在 Service 上挂成员变量安全 ——
     * Service 是单例，挂成员变量在并发跑评估时会互相串参数。</p>
     */
    private static final class Tuning {
        private final Double wHeading;
        private final Double wFulltext;
        private final Double wVector;
        private final Integer rrfK;

        Tuning(Double wHeading, Double wFulltext, Double wVector, Integer rrfK) {
            this.wHeading = wHeading;
            this.wFulltext = wFulltext;
            this.wVector = wVector;
            this.rrfK = rrfK;
        }

        /** 生成给页面看的参数标签，例：W_HEADING=1.2 · RRF_K=60 */
        String toLabel() {
            return "W_HEADING=" + (wHeading == null ? "默认" : wHeading)
                    + " · W_FULLTEXT=" + (wFulltext == null ? "默认" : wFulltext)
                    + " · W_VECTOR=" + (wVector == null ? "默认" : wVector)
                    + " · RRF_K=" + (rrfK == null ? "默认" : rrfK);
        }
    }

    /** 相对路径转绝对路径，默认路径兜底 */
    private File resolve(String path) {
        String p = (path == null || path.trim().isEmpty()) ? DEFAULT_PATH : path.trim();
        return new File(p).getAbsoluteFile();
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
