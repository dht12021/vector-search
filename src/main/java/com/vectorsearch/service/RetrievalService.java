package com.vectorsearch.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.vectorsearch.config.EmbeddingProperties;
import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.domain.entity.MaterialImage;
import com.vectorsearch.infra.embedding.EmbeddingService;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.mapper.MaterialImageMapper;
import com.vectorsearch.util.TextTokenizer;
import com.vectorsearch.util.RelevanceScore;
import com.vectorsearch.util.VectorUtils;
import com.vectorsearch.web.dto.ChannelStat;
import com.vectorsearch.web.dto.SearchHit;
import com.vectorsearch.web.dto.SearchRequest;
import com.vectorsearch.web.dto.SearchResponse;
import com.vectorsearch.web.dto.WholeSection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 检索服务：三路召回 + RRF 融合 + 命中证据。
 *
 * <p>为什么不是单一向量检索：标书场景里用户经常直接报章节名（"水平方向施工安装工艺"），
 * 标题是最强信号；同时正文里大量同义表述（安装工艺 / 施工工艺 / 作业指导）需要词法兜住；
 * 向量负责"意思相近但字面不同"的长尾。三路互补，再用 RRF 融合，避免某一路分数尺度偏大压过其他路。</p>
 *
 * <p>RRF（Reciprocal Rank Fusion）：每路按排名贡献 {@code 1/(k+rank)}，
 * k 取 60（业界经验值），只依赖排名不依赖分数，所以不必给三路分数做归一化。</p>
 */
@Slf4j
@Service
public class RetrievalService {

    /** 每路最多取多少候选，也是参与融合的上限 */
    private static final int CANDIDATE_LIMIT = 200;

    /** 向量路一次最多扫多少条向量（片段万级以内直接全扫） */
    private static final int VECTOR_SCAN_LIMIT = 5000;

    /** RRF 的平滑常数 */
    private static final int RRF_K = 60;

    /** 全文条件最多用几个词，太多会让 CONTAINS 过于严格 */
    private static final int MAX_TOKENS = 8;

    /** 返回正文字符上限 */
    private static final int MAX_CONTENT_LENGTH = 800;

    /** 标题路权重，略高于其他两路：标题命中基本就是用户想要的章节 */
    private static final double W_HEADING = 1.2D;

    /** 全文路权重 */
    private static final double W_FULLTEXT = 1.0D;

    /** 向量路权重 */
    private static final double W_VECTOR = 1.0D;

    private final MaterialChunkMapper materialChunkMapper;

    private final MaterialImageMapper materialImageMapper;

    private final EmbeddingService embeddingService;

    private final EmbeddingProperties embeddingProperties;

    public RetrievalService(MaterialChunkMapper materialChunkMapper,
                            MaterialImageMapper materialImageMapper,
                            EmbeddingService embeddingService,
                            EmbeddingProperties embeddingProperties) {
        this.materialChunkMapper = materialChunkMapper;
        this.materialImageMapper = materialImageMapper;
        this.embeddingService = embeddingService;
        this.embeddingProperties = embeddingProperties;
    }

    /**
     * 执行检索。
     *
     * @param request 查询条件
     * @return 融合结果与各路统计
     */
    public SearchResponse search(SearchRequest request) {
        long start = System.currentTimeMillis();
        String query = request.getQuery() == null ? "" : request.getQuery().trim();
        int topK = request.getTopK() <= 0 ? 5 : Math.min(50, request.getTopK());

        SearchResponse response = new SearchResponse();
        response.setQuery(query);
        if (query.isEmpty()) {
            response.setChannels(new ArrayList<ChannelStat>());
            response.setCostMs(System.currentTimeMillis() - start);
            return response;
        }

        Channels ch = retrieve(query, request);

        // 融合参数：只影响 RRF 合并，不影响召回
        double wHeading = request.getHeadingWeight() == null ? W_HEADING : request.getHeadingWeight();
        double wFulltext = request.getFulltextWeight() == null ? W_FULLTEXT : request.getFulltextWeight();
        double wVector = request.getVectorWeight() == null ? W_VECTOR : request.getVectorWeight();
        int rrfK = request.getRrfK() == null ? RRF_K : Math.max(1, request.getRrfK());

        // ---------- 融合 ----------
        Map<Long, Double> scores = new HashMap<Long, Double>();
        Map<Long, List<String>> matchedBy = new HashMap<Long, List<String>>();
        Map<Long, Map<String, Integer>> ranks = new HashMap<Long, Map<String, Integer>>();
        accumulate(ch.heading, "heading", wHeading, rrfK, scores, matchedBy, ranks);
        accumulate(ch.fulltext, "fulltext", wFulltext, rrfK, scores, matchedBy, ranks);
        accumulate(ch.vector, "vector", wVector, rrfK, scores, matchedBy, ranks);

        // ---------- 取详情 ----------
        List<Long> ids = new ArrayList<Long>(scores.keySet());
        if (request.getFileId() != null) {
            // 单文件内检索：先按 file_id 过滤候选
            ids = filterByFileId(ids, request.getFileId());
        }
        List<SearchHit> hits = loadHits(ids, scores, matchedBy, ranks, topK,
                ch.cos, headingTokens(query), fulltextTokens(query), query);

        response.setChannels(ch.stats);
        response.setResults(hits);
        response.setCostMs(System.currentTimeMillis() - start);
        log.info("检索完成：query={} 候选={} 输出={} 耗时={}ms",
                query, scores.size(), hits.size(), response.getCostMs());
        return response;
    }

    /**
     * 大纲检索：标书生成场景，输入是"大纲节点 + 一组关键词"而不是一句话。
     *
     * <p>和 {@link #search} 的区别只有三处，召回逻辑完全复用：</p>
     * <ol>
     *   <li><b>拆子查询</b>：每个关键词独立走三路召回，各自做 RRF。整串拼起来
     *       既不是任何真实标题（标题整句匹配必然 0 命中），分词后又会被"措施""计划"
     *       这类高频词稀释，排在最前的往往是"出现'措施'最多的片段"。</li>
     *   <li><b>跨关键词覆盖</b>：同时命中 3 个关键词的片段，比只命中 1 个的更像目标节。
     *       这比单 query 内的"命中词覆盖率"稳，因为它按"每个关键词是否整体沾边"计数。</li>
     *   <li><b>大纲路径先验</b>：候选 heading_path 与 outlinePath 公共前缀越长越靠前。
     *       生成要的是"这一章别人怎么写"，不是"这个词在全库哪里出现过"。</li>
     * </ol>
     *
     * <p>排序分 = 各关键词 RRF 累加 × (1 + 0.30 × 路径重叠率 + 0.20 × 关键词命中率)。
     * 先验只做加权不做硬过滤：大纲措辞和素材标题经常差一两个字
     * （"供货方案" vs "供货服务方案"），硬过滤会直接漏掉正确答案。</p>
     *
     * @param request 关键词、大纲路径、topK 等
     * @return 融合结果，每条附带命中的关键词与路径重叠率
     */
    public SearchResponse outlineSearch(SearchRequest request) {
        long start = System.currentTimeMillis();
        SearchResponse response = new SearchResponse();

        List<String> keywords = splitKeywords(request);
        List<String> outlineSegs = splitOutlinePath(request.getOutlinePath());
        response.setQuery(String.join(" ", keywords));
        if (keywords.isEmpty()) {
            response.setChannels(new ArrayList<ChannelStat>());
            response.setCostMs(System.currentTimeMillis() - start);
            return response;
        }

        int topK = request.getTopK() <= 0 ? 5 : Math.min(50, request.getTopK());
        double wHeading = request.getHeadingWeight() == null ? W_HEADING : request.getHeadingWeight();
        double wFulltext = request.getFulltextWeight() == null ? W_FULLTEXT : request.getFulltextWeight();
        double wVector = request.getVectorWeight() == null ? W_VECTOR : request.getVectorWeight();
        int rrfK = request.getRrfK() == null ? RRF_K : Math.max(1, request.getRrfK());

        // 每个关键词的融合分累加表；rank 信息按 "kw:关键词" 记，前端能看出是哪个词把它捞出来的
        Map<Long, Double> scores = new HashMap<Long, Double>();
        Map<Long, List<String>> matchedBy = new HashMap<Long, List<String>>();
        Map<Long, Map<String, Integer>> ranks = new HashMap<Long, Map<String, Integer>>();
        // 每个候选命中了几个关键词，以及命中词名单
        Map<Long, Integer> kwHitCount = new HashMap<Long, Integer>();
        Map<Long, List<String>> hitKeywords = new HashMap<Long, List<String>>();
        // 各关键词的向量余弦取最大值，作为相关度得分的语义依据
        Map<Long, Double> bestCos = new HashMap<Long, Double>();
        List<ChannelStat> channels = new ArrayList<ChannelStat>();

        int effectiveKw = 0;
        for (String kw : keywords) {
            long t0 = System.currentTimeMillis();
            Channels ch;
            try {
                ch = retrieve(kw, request);
            } catch (Exception e) {
                log.warn("大纲关键词召回失败：kw={}，{}", kw, e.getMessage());
                channels.add(new ChannelStat("kw:" + kw, 0, "error", e.getMessage(),
                        System.currentTimeMillis() - t0));
                continue;
            }

            // 这个关键词内部的 RRF：三路名次合成一个分数，候选数少时也不会被别的词压过
            Map<Long, Double> local = new HashMap<Long, Double>();
            Map<Long, List<String>> localMatched = new HashMap<Long, List<String>>();
            Map<Long, Map<String, Integer>> localRanks = new HashMap<Long, Map<String, Integer>>();
            accumulate(ch.heading, "heading", wHeading, rrfK, local, localMatched, localRanks);
            accumulate(ch.fulltext, "fulltext", wFulltext, rrfK, local, localMatched, localRanks);
            accumulate(ch.vector, "vector", wVector, rrfK, local, localMatched, localRanks);

            if (!local.isEmpty()) {
                effectiveKw++;
            }
            for (Map.Entry<Long, Double> entry : local.entrySet()) {
                Long id = entry.getKey();
                scores.put(id, scores.getOrDefault(id, 0.0D) + entry.getValue());
                kwHitCount.put(id, kwHitCount.getOrDefault(id, 0) + 1);
                List<String> kws = hitKeywords.get(id);
                if (kws == null) {
                    kws = new ArrayList<String>();
                    hitKeywords.put(id, kws);
                }
                kws.add(kw);

                List<String> sources = matchedBy.get(id);
                if (sources == null) {
                    sources = new ArrayList<String>();
                    matchedBy.put(id, sources);
                }
                for (String m : localMatched.get(id)) {
                    String tag = m + "@" + kw;
                    if (!sources.contains(tag)) {
                        sources.add(tag);
                    }
                }
                // 排名也带上关键词前缀，便于定位"是哪个子查询排第几"
                Map<String, Integer> rankMap = ranks.get(id);
                if (rankMap == null) {
                    rankMap = new LinkedHashMap<String, Integer>();
                    ranks.put(id, rankMap);
                }
                Map<String, Integer> kwRanks = localRanks.get(id);
                for (Map.Entry<String, Integer> r : kwRanks.entrySet()) {
                    rankMap.put(r.getKey() + "@" + kw, r.getValue());
                }

                Double cos = ch.cos.get(id);
                if (cos != null) {
                    Double old = bestCos.get(id);
                    if (old == null || cos > old) {
                        bestCos.put(id, cos);
                    }
                }
            }

            channels.add(new ChannelStat("kw:" + kw, local.size(), "ok",
                    "标题 " + ch.heading.size() + " / 全文 " + ch.fulltext.size()
                            + " / 向量 " + ch.vector.size() + "，融合后 " + local.size() + " 个候选",
                    System.currentTimeMillis() - t0));
        }

        List<Long> ids = new ArrayList<Long>(scores.keySet());
        if (request.getFileId() != null) {
            ids = filterByFileId(ids, request.getFileId());
        }

        // ---------- 大纲路径先验 + 节厚度 ----------
        // 生成场景要的是"能直接改写的一节"，不是"提到关键词的几行字"：
        // 路径重叠决定"位置对不对"，字数决定"这一节有没有料"，两个都要进加权。
        Map<Long, Double> overlapById = new HashMap<Long, Double>();
        Map<Long, Integer> charsById = new HashMap<Long, Integer>();
        if (!ids.isEmpty()) {
            try {
                List<MaterialChunk> rows = materialChunkMapper.selectBatchIds(ids);
                for (MaterialChunk row : rows) {
                    charsById.put(row.getId(), row.getCharCount() == null ? 0 : row.getCharCount());
                    if (!outlineSegs.isEmpty()) {
                        overlapById.put(row.getId(),
                                outlineMatchRatio(splitHeadingPath(row.getHeadingPath()), outlineSegs));
                    }
                }
            } catch (Exception e) {
                // 先验只是加权，查不到不该让整个检索失败
                log.warn("大纲路径先验计算失败：{}", e.getMessage());
            }
        }

        int kwBase = effectiveKw <= 0 ? 1 : effectiveKw;
        for (Map.Entry<Long, Double> entry : scores.entrySet()) {
            Long id = entry.getKey();
            double overlap = overlapById.getOrDefault(id, 0.0D);
            double hitRate = kwHitCount.getOrDefault(id, 0) * 1.0D / kwBase;
            // 600 字算"一节有实质内容"，再长也不额外加分，避免大表片段靠字数霸榜
            double thickness = Math.min(1.0D, charsById.getOrDefault(id, 0) / 600.0D);
            double boost = 1.0D + 0.30D * overlap + 0.20D * hitRate + 0.10D * thickness;
            entry.setValue(entry.getValue() * boost);
        }

        // 相关度得分的词用关键词本身，别再用整串拼接结果去分词
        List<String> headingTk = keywords.size() > 4 ? keywords.subList(0, 4) : keywords;
        List<SearchHit> hits = loadHits(ids, scores, matchedBy, ranks, topK,
                bestCos, headingTk, keywords, String.join(" ", keywords));

        // 回填大纲相关证据
        for (SearchHit hit : hits) {
            Long id = hit.getChunkId();
            hit.setHitKeywords(hitKeywords.getOrDefault(id, new ArrayList<String>()));
            hit.setKeywordHitCount(kwHitCount.getOrDefault(id, 0));
            hit.setKeywordTotal(kwBase);
            hit.setPathOverlap(overlapById.getOrDefault(id, 0.0D));
        }

        response.setChannels(channels);
        response.setResults(hits);
        // 整章候选：大纲写到章一级（"第五章"/"5"）时，顺手把这棵子树定位出来
        try {
            response.setWholeSection(locateWholeSection(outlineSegs, keywords));
        } catch (Exception e) {
            log.warn("整章定位失败：{}", e.getMessage());
        }
        response.setCostMs(System.currentTimeMillis() - start);
        log.info("大纲检索完成：keywords={} 大纲段={} 候选={} 输出={} 耗时={}ms",
                keywords, outlineSegs.size(), scores.size(), hits.size(), response.getCostMs());
        return response;
    }

    /**
     * 把关键词串切成子查询列表。
     *
     * <p>支持空格、中文顿号、半/全角逗号、分号、斜杠、竖线分隔；
     * 单字丢掉（"的""和"这种当关键词没意义），重复的去掉，最多取 8 个，
     * 避免一次上百个词把数据库打出上百条 CONTAINS。</p>
     *
     * <p>keywords 为空时用 query 兜底，这样前端只传一个输入框也不会出错。</p>
     *
     * @param request 检索请求
     * @return 去重后的关键词列表
     */
    private List<String> splitKeywords(SearchRequest request) {
        List<String> result = new ArrayList<String>();
        String src = request.getKeywords();
        if (src == null || src.trim().isEmpty()) {
            src = request.getQuery();
        }
        if (src == null || src.trim().isEmpty()) {
            return result;
        }
        for (String part : src.split("[\\s,，、;；/｜|]+")) {
            String token = part.trim();
            if (token.length() < 2 || token.length() > 40) {
                continue;
            }
            if (!result.contains(token)) {
                result.add(token);
            }
            if (result.size() >= 8) {
                break;
            }
        }
        return result;
    }

    /**
     * 切大纲节点路径。
     *
     * <p>兼容 " > "、">"、"＞"、" / " 几种写法，都按层级分隔处理；
     * 空段丢掉，避免 "第五章 > > 供货方案" 这种手误把前缀计算带偏。</p>
     *
     * @param outlinePath 大纲路径原文
     * @return 由粗到细的大纲节点列表
     */
    private List<String> splitOutlinePath(String outlinePath) {
        List<String> result = new ArrayList<String>();
        if (outlinePath == null || outlinePath.trim().isEmpty()) {
            return result;
        }
        for (String part : outlinePath.split("[>＞/／]+")) {
            String seg = part.trim();
            if (!seg.isEmpty()) {
                result.add(seg);
            }
        }
        return result;
    }

    /** 把库里的 heading_path 按 " > " 切成层级列表 */
    private List<String> splitHeadingPath(String headingPath) {
        List<String> result = new ArrayList<String>();
        if (headingPath == null || headingPath.trim().isEmpty()) {
            return result;
        }
        for (String part : headingPath.split(">")) {
            String seg = part.trim();
            if (!seg.isEmpty()) {
                result.add(seg);
            }
        }
        return result;
    }

    /**
     * 计算大纲路径在素材标题路径里的"顺序覆盖率" 0~1。
     *
     * <p>为什么不是从根算公共前缀：素材的 heading_path 前面挂着文档名、甚至作者误套标题样式
     * 的正文句（那份真实标书就有"3.投标应答栏中应当注明…（页码）。"这种根节点），
     * 而大纲通常从"第X章"才开始写。从 index 0 比，第一段就对不上，覆盖率永远是 0，
     * 先验等于没加。</p>
     *
     * <p>改成滑动对齐：按顺序在大纲里逐段往下找，每段在素材路径里"从上次匹配位置往后"
     * 找第一个包含匹配的段，找到就推进游标。这样"第四节 培训方案"能对上素材里的同名节点，
     * 而不受前面脏节点影响。段内做双向包含，容忍"供货方案"/"供货服务方案"这种一两个字的差异。</p>
     *
     * @param heading 素材的标题层级
     * @param outline 大纲的标题层级
     * @return 匹配段数 / 大纲有效段数
     */
    private double outlineMatchRatio(List<String> heading, List<String> outline) {
        if (heading.isEmpty() || outline.isEmpty()) {
            return 0.0D;
        }
        int total = 0;
        int matched = 0;
        int cursor = 0;
        for (String seg : outline) {
            String target = normalizeSeg(seg);
            if (target.isEmpty()) {
                continue;
            }
            total++;
            for (int i = cursor; i < heading.size(); i++) {
                String hs = normalizeSeg(heading.get(i));
                if (!hs.isEmpty() && (hs.contains(target) || target.contains(hs))) {
                    matched++;
                    cursor = i + 1;
                    break;
                }
            }
        }
        return total == 0 ? 0.0D : (double) matched / total;
    }

    /**
     * 定位"整章"：大纲只写到章一级时，把这一棵子树找出来。
     *
     * <p>分三步：</p>
     * <ol>
     *   <li>把大纲末段规范成可查的标题段（"5" → "第五章"，"第五章 资格文件" → "第五章"）；</li>
     *   <li>用包含查询反查完整前缀——库里的真实路径是"文件名 > 脏根节点 > 第五章 资格文件"，
     *       必须先知道前缀才能取全子树；多份文件都有同名章时，取片段最多的那一本；</li>
     *   <li>按前缀取全部子孙片段，汇总片数与字数，第一个片段 id 留给前端展开整章。</li>
     * </ol>
     *
     * @param outlineSegs 大纲节点列表
     * @return 整章候选；定位不到返回 null
     */
    private WholeSection locateWholeSection(List<String> outlineSegs, List<String> keywords) {
        // 章节点优先取大纲末段；大纲没填时退回到最长的关键词——
        // 用户常常直接在关键词里填章名（"线上平台整合方案"），这时候也该给整章
        String seg = null;
        if (!outlineSegs.isEmpty()) {
            seg = outlineSegs.get(outlineSegs.size() - 1);
        } else if (keywords != null) {
            for (String kw : keywords) {
                if (kw != null && kw.length() >= 6 && (seg == null || kw.length() > seg.length())) {
                    seg = kw;
                }
            }
        }
        if (seg == null) {
            return null;
        }
        String pattern = resolveSectionPattern(seg);
        if (pattern.isEmpty()) {
            return null;
        }

        List<MaterialChunk> rows = materialChunkMapper.selectByHeadingPathLike(pattern, 300);
        if (rows.isEmpty()) {
            return null;
        }

        // 多份标书都有"第五章"时，先给样本最多的那本——它更可能是用户想参考的
        Map<Long, Integer> countByFile = new HashMap<Long, Integer>();
        for (MaterialChunk row : rows) {
            Long fid = row.getFileId();
            if (fid == null) {
                continue;
            }
            countByFile.put(fid, countByFile.getOrDefault(fid, 0) + 1);
        }
        Long fileId = null;
        int best = 0;
        for (Map.Entry<Long, Integer> entry : countByFile.entrySet()) {
            if (entry.getValue() > best) {
                best = entry.getValue();
                fileId = entry.getKey();
            }
        }
        if (fileId == null) {
            return null;
        }

        // 同一文件里可能有多条同名路径（手打目录页导致的重复），也可能有多个同名旁支
        //（"第三章 商务文件 > 第四节 企业实力" vs "第四章 培训方案 > 第四节 培训方案"）。
        // 按前缀分组计数，取片段最多的那一个——那才是一棵有内容的子树，不是一句过渡标题。
        Map<String, Integer> countByPrefix = new HashMap<String, Integer>();
        Map<String, String> fileNameByPrefix = new HashMap<String, String>();
        for (MaterialChunk row : rows) {
            if (!fileId.equals(row.getFileId())) {
                continue;
            }
            List<String> segs = splitHeadingPath(row.getHeadingPath());
            int idx = indexOfMatchingSeg(segs, pattern);
            if (idx < 0) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i <= idx; i++) {
                if (sb.length() > 0) {
                    sb.append(" > ");
                }
                sb.append(segs.get(i));
            }
            String candidate = sb.toString();
            countByPrefix.put(candidate, countByPrefix.getOrDefault(candidate, 0) + 1);
            fileNameByPrefix.put(candidate, row.getFileName());
        }
        String prefix = null;
        int bestPrefixCount = 0;
        for (Map.Entry<String, Integer> entry : countByPrefix.entrySet()) {
            if (entry.getValue() > bestPrefixCount) {
                bestPrefixCount = entry.getValue();
                prefix = entry.getKey();
            }
        }
        if (prefix == null) {
            return null;
        }
        String fileName = fileNameByPrefix.get(prefix);

        List<MaterialChunk> all = materialChunkMapper.selectByHeadingPrefix(fileId, prefix);
        if (all.isEmpty()) {
            return null;
        }

        WholeSection section = new WholeSection();
        section.setPattern(pattern);
        section.setHeadingPath(prefix);
        section.setFileId(fileId);
        section.setFileName(fileName);
        section.setChunkCount(all.size());
        int totalChars = 0;
        for (MaterialChunk chunk : all) {
            totalChars += chunk.getCharCount() == null ? 0 : chunk.getCharCount();
        }
        section.setTotalChars(totalChars);
        section.setFirstChunkId(all.get(0).getId());
        return section;
    }

    /**
     * 把大纲节点规范成可查的标题段。
     *
     * <ul>
     *   <li>"5" / "5.1" / "5.2.3" → "第五章"（当前只做到章一级，二阶以下靠子树覆盖）</li>
     *   <li>"第5章 xxx" → "第五章"</li>
     *   <li>"第五章 资格文件" → "第五章"；没有章号时取前 6 个字兜底</li>
     * </ul>
     *
     * @param seg 大纲末段
     * @return 用于 LIKE 的标题段
     */
    private String resolveSectionPattern(String seg) {
        if (seg == null) {
            return "";
        }
        String compact = seg.replaceAll("[\\s\\u3000]+", "");
        if (compact.isEmpty()) {
            return "";
        }

        // 纯数字（含 5.1 这种）：只按主号定位到章
        if (compact.matches("[0-9]+(\\.[0-9]+)*")) {
            int major = Integer.parseInt(compact.split("\\.")[0]);
            return "第" + chineseNumber(major) + "章";
        }

        // "第5章" → "第五章"
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^第([0-9]{1,3})([章节篇])").matcher(compact);
        if (m.find()) {
            return "第" + chineseNumber(Integer.parseInt(m.group(1))) + m.group(2);
        }

        // 已经是中文章号，取"第X章"这一段
        m = java.util.regex.Pattern.compile("^(第[一二三四五六七八九十]{1,3}[章节篇])").matcher(compact);
        if (m.find()) {
            return m.group(1);
        }

        // 前面没有章号：按原文字面查，太长截 6 字，避免 LIKE 过于严格
        return compact.length() > 6 ? compact.substring(0, 6) : compact;
    }

    /** 1~99 转中文数字，用于"第5章"→"第五章" */
    private String chineseNumber(int n) {
        String[] digits = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
        if (n <= 0 || n >= 100) {
            return String.valueOf(n);
        }
        if (n <= 9) {
            return digits[n];
        }
        if (n == 10) {
            return "十";
        }
        if (n < 20) {
            return "十" + digits[n % 10];
        }
        int tens = n / 10;
        int ones = n % 10;
        return digits[tens] + "十" + (ones == 0 ? "" : digits[ones]);
    }

    /** 在标题层级里找第一个"包含该标题段"的下标，找不到返回 -1 */
    private int indexOfMatchingSeg(List<String> segs, String pattern) {
        String p = pattern.replaceAll("[\\s\\u3000]+", "");
        for (int i = 0; i < segs.size(); i++) {
            String s = segs.get(i).replaceAll("[\\s\\u3000]+", "");
            if (!s.isEmpty() && (s.contains(p) || p.contains(s))) {
                return i;
            }
        }
        return -1;
    }

    /** 去掉标题段里的空白与常见序号前缀，便于做包含判断 */
    private String normalizeSeg(String seg) {
        if (seg == null) {
            return "";
        }
        String s = seg.replaceAll("[\\s\\u3000]+", "");
        // 去掉 "第五章""第四节""第四部分""一、""（一）""1." 这类前缀，只留下语义主体
        return s.replaceAll("^(第[一二三四五六七八九十百零0-9]{1,8}(章节篇讲|部分)|"
                + "[一二三四五六七八九十]+[、.]|（[一二三四五六七八九十0-9]+）|\\([0-9]+\\)|[0-9]+[、.])", "");
    }


    /**
     * 一次检索的召回集合：三路候选、向量余弦、各路统计。
     *
     * <p>抽出来是为了让单 query 检索和大纲检索（多个子查询）共用同一套召回逻辑，
     * 避免两边各写一份、后面调一路忘另一路。</p>
     */
    private static class Channels {
        private final List<Long> heading = new ArrayList<Long>();
        private final List<Long> fulltext = new ArrayList<Long>();
        private final List<Long> vector = new ArrayList<Long>();
        private final Map<Long, Double> cos = new HashMap<Long, Double>();
        private final List<ChannelStat> stats = new ArrayList<ChannelStat>();
    }

    /**
     * 对单个查询跑三路召回。
     *
     * @param query   查询语句
     * @param request 原始请求，取各路的开关与候选池大小
     * @return 三路候选 + 余弦 + 统计
     */
    private Channels retrieve(String query, SearchRequest request) {
        Channels ch = new Channels();
        int candidateLimit = request.getCandidateLimit() == null ? CANDIDATE_LIMIT
                : Math.max(20, Math.min(500, request.getCandidateLimit()));

        // 调参用的运行时参数：不传就走默认值，业务调用不受影响
        boolean eh = request.getEnableHeading() == null || request.getEnableHeading();
        boolean ef = request.getEnableFulltext() == null || request.getEnableFulltext();
        boolean ev = request.getEnableVector() == null || request.getEnableVector();

        // ---------- 路径一：标题结构 ----------
        long t0 = System.currentTimeMillis();
        if (!eh) {
            ch.stats.add(new ChannelStat("heading", 0, "skipped", "enableHeading=false，本轮关闭", 0));
        } else {
            try {
                // 先按整句做子串匹配，精确但严格
                ch.heading.addAll(materialChunkMapper.selectIdsByHeading(query, candidateLimit));
                String detail = "标题整句匹配";
                if (ch.heading.isEmpty()) {
                    List<String> tokens = headingTokens(query);
                    // 第二层：所有分词都出现在【末级标题】里，等价于"章节名基本对上了"。
                    // 换成只做 OR 的话，"质量目标分解" 会被一堆只含"质量"的片段稀释，
                    // 精确命中的"质量管理目标分解 > 目标分解"反而排到后面（实测踩过）。
                    if (!tokens.isEmpty()) {
                        ch.heading.addAll(materialChunkMapper.selectIdsByHeadingTitleAll(tokens, candidateLimit));
                        if (!ch.heading.isEmpty()) {
                            detail = "标题词全命中 " + tokens;
                        }
                    }
                    // 第三层：整句和全命中都不行，退化成分词 OR 匹配
                    if (ch.heading.isEmpty() && !tokens.isEmpty()) {
                        ch.heading.addAll(materialChunkMapper.selectIdsByHeadingTokens(tokens, candidateLimit));
                        detail = "整句无命中，按分词 " + tokens + " 兜底";
                    }
                }
                ch.stats.add(new ChannelStat("heading", ch.heading.size(), "ok",
                        detail, System.currentTimeMillis() - t0));
            } catch (Exception e) {
                log.warn("标题路召回失败：{}", e.getMessage());
                ch.stats.add(new ChannelStat("heading", 0, "error", e.getMessage(),
                        System.currentTimeMillis() - t0));
            }
        }

        // ---------- 路径二：全文索引 ----------
        t0 = System.currentTimeMillis();
        String contains = ef ? buildContains(query) : "";
        if (!ef) {
            ch.stats.add(new ChannelStat("fulltext", 0, "skipped", "enableFulltext=false，本轮关闭", 0));
        } else if (contains.isEmpty()) {
            ch.stats.add(new ChannelStat("fulltext", 0, "skipped", "查询里没有可用分词结果", 0));
        } else {
            try {
                // 第一层：整句短语命中（"验收要求"四个字原样出现）。这一层最可信，
                // 因为投标人常常直接报章节名，短语命中说明正文确实在讲这件事。
                List<Long> phraseIds = new ArrayList<Long>();
                String q = query == null ? "" : query.trim();
                if (q.length() >= 2 && q.length() <= 40) {
                    phraseIds = materialChunkMapper.selectIdsByFulltext("\"" + q + "\"", candidateLimit);
                }

                // 第二层：分词 OR 取候选，再在应用侧按"命中词覆盖率"重排。
                // 只靠 SQL 的 RANK 排序会被单个高频词（"要求""施工"）霸榜，
                // 同时命中"验收+要求"的片段反而挤不进前 200。
                List<MaterialChunk> candidates =
                        materialChunkMapper.selectFulltextCandidates(contains, Math.max(candidateLimit, 200));
                // 重排也要看图里的字：否则搜"印章"能召回、搜"投标人员"时片1 明明图里有这词，
                // 却因为正文没有而排到末位、被 topK 截掉
                List<Long> candidateIds = new ArrayList<Long>(candidates.size());
                for (MaterialChunk candidate : candidates) {
                    candidateIds.add(candidate.getId());
                }
                Map<Long, String> candidateImageText = loadImageText(candidateIds);
                ch.fulltext.addAll(orderFulltextCandidates(candidates, phraseIds,
                        fulltextTokens(query), q, candidateLimit, candidateImageText));
                ch.stats.add(new ChannelStat("fulltext", ch.fulltext.size(), "ok",
                        "短语命中 " + phraseIds.size() + " 条；OR 候选 " + candidates.size()
                                + " 条按命中词覆盖率重排", System.currentTimeMillis() - t0));
            } catch (Exception e) {
                log.warn("全文路召回失败：{}", e.getMessage());
                ch.stats.add(new ChannelStat("fulltext", 0, "error", e.getMessage(),
                        System.currentTimeMillis() - t0));
            }
        }

        // ---------- 路径三：向量 ----------
        t0 = System.currentTimeMillis();
        if (!ev) {
            ch.stats.add(new ChannelStat("vector", 0, "skipped", "enableVector=false，本轮关闭", 0));
        } else if (!embeddingProperties.isEnabled()) {
            ch.stats.add(new ChannelStat("vector", 0, "skipped",
                    "embedding.enabled=false，向量路未启用（片段 index_status 仍为 0）", 0));
        } else {
            try {
                List<MaterialChunk> rows = materialChunkMapper.selectVectors(VECTOR_SCAN_LIMIT);
                if (rows.isEmpty()) {
                    ch.stats.add(new ChannelStat("vector", 0, "skipped",
                            "库里暂无已向量化片段（index_status=1 为空）", 0));
                } else {
                    float[] queryVector = embeddingService.embed(query);
                    ch.vector.addAll(rankByCosine(queryVector, rows, candidateLimit, ch.cos));
                    ch.stats.add(new ChannelStat("vector", ch.vector.size(), "ok",
                            "扫描 " + rows.size() + " 条向量，按余弦倒序", System.currentTimeMillis() - t0));
                }
            } catch (Exception e) {
                log.warn("向量路召回失败：{}", e.getMessage());
                ch.stats.add(new ChannelStat("vector", 0, "error", e.getMessage(),
                        System.currentTimeMillis() - t0));
            }
        }

        return ch;
    }

    /**
     * 把查询转成 CONTAINS 条件：分词后用 OR 连接，每个词加双引号。
     *
     * <p>用 OR 不用 AND 的原因：AND 要求每个二元组都出现，"水平方向施工安装工艺" 会被拆成
     * 8 个词，只要库里少一个字就整条零召回；OR 保证召回，命中词多的片段 RANK 自然更高，
     * 排序交给 CONTAINSTABLE 的 RANK 和后面的 RRF 就够。</p>
     *
     * @param query 查询语句
     * @return CONTAINS 条件，无法分词时返回空串
     */
    private String buildContains(String query) {
        String tokens = TextTokenizer.toTokens(query);
        if (tokens.isEmpty()) {
            return "";
        }
        String[] parts = tokens.split(" ");
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < parts.length && used < MAX_TOKENS; i++) {
            if (parts[i].isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" OR ");
            }
            sb.append('"').append(parts[i]).append('"');
            used++;
        }
        return sb.toString();
    }

    /**
     * 全文路打分用的词：比分标题路宽松一些（最多 6 个），因为正文措辞比标题多变，
     * 词太少会漏掉真正的目标片段；但仍要剔除单字，避免"的""和"这类噪声词进场。
     *
     * @param query 查询语句
     * @return 用来判断覆盖率的词列表
     */
    private List<String> fulltextTokens(String query) {
        List<String> result = new ArrayList<String>();
        String tokens = TextTokenizer.toTokens(query);
        if (tokens.isEmpty()) {
            return result;
        }
        for (String part : tokens.split(" ")) {
            if (part.length() >= 2 && result.size() < 6) {
                result.add(part);
            }
        }
        return result;
    }

    /**
     * 全文路候选二次排序：不再信 SQL 的 RANK，改成"命中词覆盖得越全越靠前"。
     *
     * <p>打分规则（满分 7 分，各项可叠加）：</p>
     * <ul>
     *   <li>+3：出现在整句短语的命中集合里（CONTAINS 短语层召回到的）</li>
     *   <li>+2：标题路径或正文里出现了 query 原文（四个字连着出现，最强信号）</li>
     *   <li>+2 ×（命中词数 / 总词数）：分词覆盖率，命中 4 个词比只命中 1 个词高得多</li>
     * </ul>
     *
     * <p>同分时按 id 升序，保证结果稳定可复现（评估跑批要能对比两次改动）。</p>
     *
     * @param rows       OR 召回的候选（已带标题与正文前 800 字）
     * @param phraseIds  整句短语命中的片段 id
     * @param tokens     用于算覆盖率的词
     * @param query      原始查询
     * @param limit      最多保留多少条
     * @return 重排后的片段 id 列表
     */
    private List<Long> orderFulltextCandidates(List<MaterialChunk> rows, List<Long> phraseIds,
                                               List<String> tokens, String query, int limit,
                                               Map<Long, String> imageTextById) {
        if (rows == null || rows.isEmpty()) {
            return new ArrayList<Long>();
        }
        final Set<Long> phraseSet = new HashSet<Long>();
        if (phraseIds != null) {
            phraseSet.addAll(phraseIds);
        }
        final int tokenCount = tokens == null ? 0 : tokens.size();
        final String q = query == null ? "" : query.trim();

        // 先把每条候选的分数算出来，避免排序比较时重复做字符串匹配
        final Map<Long, Double> scoreMap = new HashMap<Long, Double>();
        for (MaterialChunk row : rows) {
            String text = (row.getHeadingPath() == null ? "" : row.getHeadingPath())
                    + " " + (row.getHeadingTitle() == null ? "" : row.getHeadingTitle())
                    + " " + (row.getContent() == null ? "" : row.getContent())
                    + " " + (imageTextById == null ? ""
                            : imageTextById.getOrDefault(row.getId(), ""));
            double score = 0.0D;
            if (phraseSet.contains(row.getId())) {
                score += 3.0D;
            }
            if (!q.isEmpty() && text.indexOf(q) >= 0) {
                score += 2.0D;
            }
            if (tokenCount > 0) {
                int hit = 0;
                for (String token : tokens) {
                    if (text.indexOf(token) >= 0) {
                        hit++;
                    }
                }
                score += 2.0D * hit / tokenCount;
            }
            scoreMap.put(row.getId(), score);
        }

        List<MaterialChunk> sorted = new ArrayList<MaterialChunk>(rows);
        Collections.sort(sorted, new Comparator<MaterialChunk>() {
            @Override
            public int compare(MaterialChunk a, MaterialChunk b) {
                Double sa = scoreMap.get(a.getId());
                Double sb = scoreMap.get(b.getId());
                int cmp = Double.compare(sb == null ? 0.0D : sb, sa == null ? 0.0D : sa);
                if (cmp != 0) {
                    return cmp;
                }
                return Long.compare(a.getId(), b.getId());
            }
        });

        List<Long> ids = new ArrayList<Long>();
        for (MaterialChunk row : sorted) {
            if (ids.size() >= limit) {
                break;
            }
            ids.add(row.getId());
        }
        return ids;
    }

    /**
     * 取用于标题兜底匹配的词。
     *
     * <p>中文二元组会切出"向施""工安"这类跨词边界的噪声，所以只取每 3 个里的一两个，
     * 并限制在 4 个以内，宁可少召回也不要让标题路过宽。</p>
     *
     * @param query 查询语句
     * @return 关键词列表
     */
    private List<String> headingTokens(String query) {
        String tokens = TextTokenizer.toTokens(query);
        List<String> result = new ArrayList<String>();
        if (tokens.isEmpty()) {
            return result;
        }
        String[] parts = tokens.split(" ");
        // 隔一个取一个：保留 水平、方向、施工、装工 这种首字起头的词，跳过跨边界的
        for (int i = 0; i < parts.length && result.size() < 4; i += 2) {
            if (!parts[i].isEmpty()) {
                result.add(parts[i]);
            }
        }
        return result;
    }

    /**
     * 按余弦相似度排序并取前若干条。
     *
     * @param queryVector 查询向量
     * @param rows        库里已有的向量
     * @return 按相似度倒序的片段 id
     */
    private List<Long> rankByCosine(float[] queryVector, List<MaterialChunk> rows, int limit,
                                    Map<Long, Double> cosOut) {
        List<Map.Entry<Long, Double>> scored = new ArrayList<Map.Entry<Long, Double>>();
        for (MaterialChunk row : rows) {
            float[] vector;
            try {
                vector = VectorUtils.toVector(row.getEmbedding());
            } catch (Exception e) {
                continue;
            }
            if (vector == null || vector.length != queryVector.length) {
                // 维度不一致说明模型换过了，这条向量不可用
                continue;
            }
            double cosine;
            try {
                cosine = VectorUtils.cosine(queryVector, vector);
            } catch (Exception e) {
                continue;
            }
            if (cosine <= 0) {
                continue;
            }
            // 余弦值全部留下来（不只是 Top N），相关度得分要用它给命中片段打分
            if (cosOut != null) {
                cosOut.put(row.getId(), cosine);
            }
            scored.add(new java.util.AbstractMap.SimpleEntry<Long, Double>(row.getId(), cosine));
        }
        scored.sort(new Comparator<Map.Entry<Long, Double>>() {
            @Override
            public int compare(Map.Entry<Long, Double> a, Map.Entry<Long, Double> b) {
                return Double.compare(b.getValue(), a.getValue());
            }
        });

        List<Long> ids = new ArrayList<Long>();
        for (int i = 0; i < scored.size() && i < limit; i++) {
            ids.add(scored.get(i).getKey());
        }
        return ids;
    }

    /**
     * 累加某一路的 RRF 分数与排名信息。
     *
     * @param ids       该路召回的 id（按排名）
     * @param channel   通道名
     * @param weight    权重
     * @param scores    分数累积表
     * @param matchedBy 命中来源累积表
     * @param ranks     排名累积表
     */
    private void accumulate(List<Long> ids, String channel, double weight, int rrfK,
                           Map<Long, Double> scores, Map<Long, List<String>> matchedBy,
                           Map<Long, Map<String, Integer>> ranks) {
        for (int i = 0; i < ids.size(); i++) {
            Long id = ids.get(i);
            int rank = i + 1;
            double contribution = weight * (1.0D / (rrfK + rank));
            Double old = scores.get(id);
            scores.put(id, old == null ? contribution : old + contribution);

            List<String> sources = matchedBy.get(id);
            if (sources == null) {
                sources = new ArrayList<String>();
                matchedBy.put(id, sources);
            }
            if (!sources.contains(channel)) {
                sources.add(channel);
            }

            Map<String, Integer> rankMap = ranks.get(id);
            if (rankMap == null) {
                rankMap = new LinkedHashMap<String, Integer>();
                ranks.put(id, rankMap);
            }
            rankMap.put(channel, rank);
        }
    }

    /**
     * 按 file_id 过滤候选 id。
     *
     * @param ids    候选 id
     * @param fileId 文件ID
     * @return 属于该文件的 id
     */
    private List<Long> filterByFileId(List<Long> ids, Long fileId) {
        if (ids.isEmpty()) {
            return ids;
        }
        List<MaterialChunk> rows = materialChunkMapper.selectBatchIds(ids);
        List<Long> kept = new ArrayList<Long>();
        for (MaterialChunk row : rows) {
            if (fileId.equals(row.getFileId())) {
                kept.add(row.getId());
            }
        }
        return kept;
    }

    /**
     * 批量取片段内所有图片的文字（OCR 原文 + 多模态描述），拼成一段。
     *
     * <p>用途只有一个：相关度打分时把图和正文一起看。召回路用的是 content_tokens
     * （已经并入了这两类文字），如果打分只看正文，就会出现"搜'印章'能召回到、
     * 相关度却是 0"这种自相矛盾的结果。</p>
     *
     * @param chunkIds 片段主键列表
     * @return 片段ID → 图内文字
     */
    private Map<Long, String> loadImageText(List<Long> chunkIds) {
        Map<Long, String> map = new HashMap<Long, String>();
        if (chunkIds == null || chunkIds.isEmpty()) {
            return map;
        }
        QueryWrapper<MaterialImage> wrapper = new QueryWrapper<MaterialImage>();
        wrapper.in("chunk_id", chunkIds).select("chunk_id", "ocr_text", "caption");
        List<MaterialImage> images = materialImageMapper.selectList(wrapper);
        for (MaterialImage image : images) {
            StringBuilder sb = new StringBuilder();
            if (image.getOcrText() != null && !image.getOcrText().isEmpty()) {
                sb.append(image.getOcrText()).append(' ');
            }
            if (image.getCaption() != null && !image.getCaption().isEmpty()) {
                sb.append(image.getCaption());
            }
            if (sb.length() == 0) {
                continue;
            }
            Long chunkId = image.getChunkId();
            if (chunkId == null) {
                continue;
            }
            String old = map.get(chunkId);
            map.put(chunkId, old == null ? sb.toString() : old + " " + sb);
        }
        return map;
    }

    /**
     * 取详情并按分数排序输出。
     *
     * @param ids       候选 id（已过滤）
     * @param scores    融合分数
     * @param matchedBy 命中来源
     * @param ranks     各路排名
     * @param topK      输出条数
     * @return 命中列表
     */
    private List<SearchHit> loadHits(List<Long> ids, Map<Long, Double> scores,
                                     Map<Long, List<String>> matchedBy,
                                     Map<Long, Map<String, Integer>> ranks, int topK,
                                     Map<Long, Double> coss, List<String> headingTk,
                                     List<String> fullTk, String query) {
        if (ids.isEmpty()) {
            return new ArrayList<SearchHit>();
        }
        List<MaterialChunk> rows = materialChunkMapper.selectBatchIds(ids);
        Map<Long, MaterialChunk> byId = new HashMap<Long, MaterialChunk>();
        for (MaterialChunk row : rows) {
            byId.put(row.getId(), row);
        }
        // 图里的字（OCR 文本、多模态描述）也要参与相关度打分。
        // 否则会出现很难理解的现象：搜"印章"能召回这条（content_tokens 里有），
        // 相关度却是 0——因为打分只看了正文，而"印章"两个字根本不在正文里。
        Map<Long, String> imageTextById = loadImageText(ids);

        List<SearchHit> hits = new ArrayList<SearchHit>();
        for (Map.Entry<Long, Double> entry : scores.entrySet()) {
            MaterialChunk entity = byId.get(entry.getKey());
            if (entity == null) {
                continue;
            }
            SearchHit hit = new SearchHit();
            hit.setChunkId(entity.getId());
            hit.setFileId(entity.getFileId());
            hit.setFileName(entity.getFileName());
            hit.setChunkNo(entity.getChunkNo());
            hit.setHeadingPath(entity.getHeadingPath());
            hit.setHeadingTitle(entity.getHeadingTitle());
            hit.setCharCount(entity.getCharCount());
            hit.setScore(entry.getValue());
            hit.setMatchedBy(matchedBy.get(entity.getId()));
            hit.setRanks(ranks.get(entity.getId()));
            String content = entity.getContent();
            hit.setContent(content.length() > MAX_CONTENT_LENGTH
                    ? content.substring(0, MAX_CONTENT_LENGTH) + "..." : content);
            // 相关度得分：另算一套口径，完全不参与排序（排序看上面的 RRF 分）
            Double cos = coss == null ? null : coss.get(entity.getId());
            double cosine = cos == null ? 0.0D : cos;
            hit.setCosine(cosine);
            // 打分用的文本 = 正文 + 该片内所有图的文字/描述，和召回口径保持一致
            String imageText = imageTextById.get(entity.getId());
            String scoreText = imageText == null || imageText.isEmpty()
                    ? content : content + "\n" + imageText;
            hit.setRelevance(RelevanceScore.score(entity.getHeadingPath(), scoreText,
                    headingTk, fullTk, query, cosine));
            hit.setRelevanceReason(RelevanceScore.reason(entity.getHeadingPath(), scoreText,
                    headingTk, fullTk, query, cosine));
            hits.add(hit);
        }

        hits.sort(new Comparator<SearchHit>() {
            @Override
            public int compare(SearchHit a, SearchHit b) {
                return Double.compare(b.getScore(), a.getScore());
            }
        });

        // 按"节"归并：同一份文档的同一个标题路径只占一个候选位。
        // 不做这一步，Top5 会被同一节的相邻片段占满，用户看似 5 个选项实际只有 1 个。
        List<SearchHit> merged = mergeBySection(hits, topK);
        fillSectionInfo(merged);
        return merged;
    }

    /**
     * 候选按节归并：同一 (fileId, headingPath) 只保留分数最高的一条作为代表。
     *
     * <p>标书场景下，一节正文常被切成 3~5 片，这些片段的正文高度重叠、向量也接近，
     * 在 RRF 排序里会连着占满 Top5。但用户要的是"几个候选让我挑"——同一节的 5 片
     * 等于只有一个选项，所以必须按节归并，把名额让给别的节、别的文档。</p>
     *
     * <p>归并后如果候选不足 topK（库里节数本来就少），按分数从高到低用被合并的
     * 次优片段补位，但同一节最多补 1 条（即每节最多出现 2 条），保住多样性。</p>
     *
     * @param sorted 已按 RRF 分降序排好的命中列表
     * @param topK   需要输出多少条
     * @return 归并后的命中列表（仍按分数降序）
     */
    private List<SearchHit> mergeBySection(List<SearchHit> sorted, int topK) {
        List<SearchHit> result = new ArrayList<SearchHit>();
        if (sorted == null || sorted.isEmpty()) {
            return result;
        }

        // 分组键：文件 + 标题路径。sorted 本身有序，所以每组第一个天然是组内最高分
        Map<String, List<SearchHit>> groups = new LinkedHashMap<String, List<SearchHit>>();
        for (SearchHit hit : sorted) {
            String key = hit.getFileId() + "#"
                    + (hit.getHeadingPath() == null ? "" : hit.getHeadingPath());
            List<SearchHit> group = groups.get(key);
            if (group == null) {
                group = new ArrayList<SearchHit>();
                groups.put(key, group);
            }
            group.add(hit);
        }

        // 每组的第一条是代表；其余进"补位池"
        List<SearchHit> reps = new ArrayList<SearchHit>();
        List<SearchHit> extras = new ArrayList<SearchHit>();
        for (List<SearchHit> group : groups.values()) {
            reps.add(group.get(0));
            for (int i = 1; i < group.size(); i++) {
                extras.add(group.get(i));
            }
        }

        // 代表数够 topK：各节按分数取前 topK，这时候拿到的就是"来源各不相同"的候选
        reps.sort(new Comparator<SearchHit>() {
            @Override
            public int compare(SearchHit a, SearchHit b) {
                return Double.compare(b.getScore(), a.getScore());
            }
        });
        if (reps.size() >= topK) {
            for (int i = 0; i < topK; i++) {
                reps.get(i).setMergedCount(groups.get(groupKey(reps.get(i))).size() - 1);
                result.add(reps.get(i));
            }
            return result;
        }

        // 代表数不足：全收，再用补位池填满，同一节最多补 1 条
        Map<String, Integer> filled = new HashMap<String, Integer>();
        for (SearchHit rep : reps) {
            String key = groupKey(rep);
            rep.setMergedCount(groups.get(key).size() - 1);
            result.add(rep);
            filled.put(key, 0);
        }
        extras.sort(new Comparator<SearchHit>() {
            @Override
            public int compare(SearchHit a, SearchHit b) {
                return Double.compare(b.getScore(), a.getScore());
            }
        });
        for (SearchHit extra : extras) {
            if (result.size() >= topK) {
                break;
            }
            String key = groupKey(extra);
            Integer used = filled.get(key);
            if (used != null && used >= 1) {
                continue;
            }
            filled.put(key, (used == null ? 0 : used) + 1);
            result.add(extra);
        }

        result.sort(new Comparator<SearchHit>() {
            @Override
            public int compare(SearchHit a, SearchHit b) {
                return Double.compare(b.getScore(), a.getScore());
            }
        });
        return result;
    }

    /** 归并分组的键，与 mergeBySection 里的构造保持一致 */
    private String groupKey(SearchHit hit) {
        return hit.getFileId() + "#" + (hit.getHeadingPath() == null ? "" : hit.getHeadingPath());
    }

    /**
     * 给每条候选补上"这一节有多厚"的信息：同节共几片、总字数、兄弟片段 id。
     *
     * <p>一次 SQL 按标题路径批量查回，避免每条候选各查一次。</p>
     *
     * @param hits 归并后的命中列表
     */
    private void fillSectionInfo(List<SearchHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return;
        }
        List<String> paths = new ArrayList<String>();
        for (SearchHit hit : hits) {
            String path = hit.getHeadingPath();
            if (path != null && !path.isEmpty() && !paths.contains(path)) {
                paths.add(path);
            }
        }
        if (paths.isEmpty()) {
            return;
        }

        List<MaterialChunk> rows;
        try {
            rows = materialChunkMapper.selectByHeadingPaths(paths);
        } catch (Exception e) {
            // 这层信息只是辅助展示，查不到不该让整个检索失败
            log.warn("按节批量查询失败：{}", e.getMessage());
            return;
        }

        // 按 (fileId, headingPath) 归拢，同一个标题路径在不同文件里是不同的节
        Map<String, List<MaterialChunk>> bySection = new HashMap<String, List<MaterialChunk>>();
        for (MaterialChunk row : rows) {
            if (row.getHeadingPath() == null) {
                continue;
            }
            String key = row.getFileId() + "#" + row.getHeadingPath();
            List<MaterialChunk> list = bySection.get(key);
            if (list == null) {
                list = new ArrayList<MaterialChunk>();
                bySection.put(key, list);
            }
            list.add(row);
        }

        for (SearchHit hit : hits) {
            String key = groupKey(hit);
            List<MaterialChunk> section = bySection.get(key);
            if (section == null || section.isEmpty()) {
                hit.setSectionChunkCount(1);
                hit.setSectionChars(hit.getCharCount() == null ? 0 : hit.getCharCount());
                hit.setSectionSiblingIds(new ArrayList<Long>());
                continue;
            }
            section.sort(new Comparator<MaterialChunk>() {
                @Override
                public int compare(MaterialChunk a, MaterialChunk b) {
                    Integer na = a.getChunkNo();
                    Integer nb = b.getChunkNo();
                    if (na == null || nb == null) {
                        return Long.compare(a.getId(), b.getId());
                    }
                    return Integer.compare(na, nb);
                }
            });
            int chars = 0;
            List<Long> siblings = new ArrayList<Long>();
            for (MaterialChunk row : section) {
                chars += row.getCharCount() == null ? 0 : row.getCharCount();
                if (row.getId() != null && !row.getId().equals(hit.getChunkId())) {
                    siblings.add(row.getId());
                }
            }
            hit.setSectionChunkCount(section.size());
            hit.setSectionChars(chars);
            hit.setSectionSiblingIds(siblings);
        }
    }
}
