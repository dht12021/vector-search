package com.vectorsearch.util;

import java.util.List;

/**
 * 检索结果相关性得分：百分制，完全匹配 = 100。
 *
 * <p>与 RRF 的分工：RRF 只决定"谁排在前面"，本类只解释"这条有多相关"。
 * 两者不能互换 —— 用本类排序会让"标题词命中最多的长片段"永久霸榜，
 * 而 RRF 的 0.03~0.05 又完全没法给人看。</p>
 *
 * <p>三路子分：</p>
 * <table border="1">
 *   <caption>子分档位（2026-12 按实测余弦分布校准）</caption>
 *   <tr><th>路</th><th>条件</th><th>子分</th></tr>
 *   <tr><td>标题</td><td>query 原句连续出现</td><td>100</td></tr>
 *   <tr><td>标题</td><td>全部词命中</td><td>88</td></tr>
 *   <tr><td>标题</td><td>命中 ≥75% 的词</td><td>72</td></tr>
 *   <tr><td>标题</td><td>命中 ≥40% 的词</td><td>55</td></tr>
 *   <tr><td>标题</td><td>命中任意词</td><td>40</td></tr>
 *   <tr><td>全文</td><td>query 原句连续出现</td><td>100</td></tr>
 *   <tr><td>全文</td><td>query 里每个字都命中（未连成一句）</td><td>92</td></tr>
 *   <tr><td>全文</td><td>字覆盖 ≥80%</td><td>80</td></tr>
 *   <tr><td>全文</td><td>字覆盖 ≥50%</td><td>62</td></tr>
 *   <tr><td>全文</td><td>命中任意词</td><td>45</td></tr>
 *   <tr><td>向量</td><td>余弦 ≥0.90 / 0.85 / 0.80 / 0.74 / 0.68 / 0.62 / 0.56 / 0.50 / 0.42</td>
 *       <td>100 / 92 / 85 / 78 / 70 / 62 / 54 / 45 / 35</td></tr>
 * </table>
 *
 * <p>为什么余弦线抬到 0.90 才满分：实测中标书库的相关片段大多落在 0.56~0.87，
 * 原来 0.75 给满分的做法会让"只沾点边的语义相似"也拿到 90 分以上，阈值形同虚设。</p>
 *
 * <p>合成规则三条：</p>
 * <ol>
 *   <li>主分 = 三路最高分；另外几路也 ≥62 的每路 +5，最多 +10</li>
 *   <li>封顶：只有"标题原句 + 正文原句"才 100；标题原句但正文没提封 95；正文原句但标题没提封 92</li>
 *   <li>纯语义封顶 70：标题覆盖率 <60% 且正文覆盖率 <50% 时，即便余弦再高也压到 70，
 *       因为"词一个都没对上、只是向量说像"不该算匹配</li>
 * </ol>
 */
public final class RelevanceScore {

    /** 允许"原句命中"加分的最短查询长度：低于 4 个字，两个字的词会命中一大片，分数严重虚高 */
    private static final int MIN_QUERY_FOR_PHRASE = 4;

    /** 标题原句命中、正文没提时的封顶 */
    private static final int CAP_HEADING_ONLY = 95;
    /** 正文原句命中、标题不是这个名字时的封顶 */
    private static final int CAP_FULLTEXT_ONLY = 92;
    /** 纯语义相似（词几乎没对上）的封顶 */
    private static final int CAP_SEMANTIC_ONLY = 70;

    /** 单路达到这个分数算"这一路有实质贡献"，用于多路印证加成 */
    private static final int STRONG_LEVEL = 62;
    /** 每多一路印证追加 5 分 */
    private static final int BONUS_PER_CHANNEL = 5;
    /** 印证加成上限 */
    private static final int BONUS_CAP = 10;

    private RelevanceScore() {
    }

    /**
     * 算一条检索结果的相关度总分。
     *
     * @param headingPath   标题路径（含末级标题），可为空
     * @param content       正文，可为空
     * @param headingTokens 标题比对用的词（去跨词噪声，通常 4 个），可为空
     * @param fullTokens    正文比对用的词（通常 6 个），可为空
     * @param query         原始 query，可为空
     * @param cosine        该片段与 query 的余弦相似度；未走向量路或未命中时传 0
     * @return 0~100 的相关度
     */
    public static int score(String headingPath, String content,
                            List<String> headingTokens, List<String> fullTokens,
                            String query, double cosine) {
        int sHeading = headingLevel(headingPath, headingTokens, query);
        int sFulltext = fulltextLevel(content, fullTokens, query);
        int sVector = vectorLevel(cosine);

        int primary = Math.max(sHeading, Math.max(sFulltext, sVector));

        // 多路印证加成：两路以上都命中，说明这条靠谱
        int strong = 0;
        if (sHeading >= STRONG_LEVEL) {
            strong++;
        }
        if (sFulltext >= STRONG_LEVEL) {
            strong++;
        }
        if (sVector >= STRONG_LEVEL) {
            strong++;
        }
        int bonus = strong >= 2 ? Math.min(BONUS_CAP, BONUS_PER_CHANNEL * (strong - 1)) : 0;

        int total = Math.min(100, primary + bonus);

        // 纯语义封顶：词没怎么对上，只是向量说像，不该给高分
        double headingCover = coverage(headingPath, headingTokens, query);
        double fullCover = coverage(content, fullTokens, query);
        if (headingCover < 0.6D && fullCover < 0.5D && total > CAP_SEMANTIC_ONLY) {
            total = CAP_SEMANTIC_ONLY;
        }

        // 完全匹配封顶：只有标题原句 + 正文原句同时命中才配 100
        if (sHeading == 100 && sFulltext < 100 && total > CAP_HEADING_ONLY) {
            total = CAP_HEADING_ONLY;
        }
        if (sFulltext == 100 && sHeading < 100 && total > CAP_FULLTEXT_ONLY) {
            total = CAP_FULLTEXT_ONLY;
        }
        return total;
    }

    /**
     * 一句话说明，页面展示在徽章旁，让人知道这个分是怎么来的。
     *
     * @param headingPath   标题路径
     * @param content       正文
     * @param headingTokens 标题比对用词
     * @param fullTokens    正文比对用词
     * @param query         原始 query
     * @param cosine        余弦值
     * @return 说明文字
     */
    public static String reason(String headingPath, String content,
                                List<String> headingTokens, List<String> fullTokens,
                                String query, double cosine) {
        boolean headingPhrase = canUsePhrase(query) && contains(headingPath, query);
        boolean fullPhrase = canUsePhrase(query) && contains(content, query);
        if (headingPhrase && fullPhrase) {
            return "标题与正文均完整命中";
        }
        if (headingPhrase) {
            return "标题完整命中";
        }
        if (fullPhrase) {
            return "正文完整命中";
        }

        int sHeading = headingLevel(headingPath, headingTokens, query);
        int sFulltext = fulltextLevel(content, fullTokens, query);

        // 报"真正加分的那一路"，否则会出现"标题只命中 33% 却给 90 分"这种对不上的说明
        if (sHeading >= sFulltext && sHeading > 0) {
            return "标题命中 " + Math.round(coverage(headingPath, headingTokens, query) * 100) + "% 的字";
        }
        if (sFulltext > 0) {
            return "正文命中 " + Math.round(coverage(content, fullTokens, query) * 100) + "% 的字";
        }
        if (cosine > 0) {
            return String.format("语义相似（余弦 %.2f）", cosine);
        }
        return "弱匹配";
    }

    /** 标题路子分 */
    private static int headingLevel(String text, List<String> tokens, String query) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        if (canUsePhrase(query) && text.contains(query.trim())) {
            return 100;
        }
        double cover = coverage(text, tokens, query);
        if (cover >= 0.999) {
            return 88;
        }
        if (cover >= 0.75) {
            return 72;
        }
        if (cover >= 0.4) {
            return 55;
        }
        if (cover > 0) {
            return 40;
        }
        return 0;
    }

    /** 全文路子分 */
    private static int fulltextLevel(String text, List<String> tokens, String query) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        if (canUsePhrase(query) && text.contains(query.trim())) {
            return 100;
        }
        double cover = coverage(text, tokens, query);
        // 查询里的每个字都在正文出现，等于"所有概念都对上了"，只是没连成一整句。
        // 这种给 92：标书正文里人名、证件名往往被别的字隔开（"名陆扬 性男…公民身份号码"），
        // 要求连成一句是不现实的，但不该因此掉到 62 档。
        if (cover >= 0.999) {
            return 92;
        }
        if (cover >= 0.8) {
            return 80;
        }
        if (cover >= 0.5) {
            return 62;
        }
        if (cover > 0) {
            return 45;
        }
        return 0;
    }

    /**
     * 向量路子分：按余弦绝对值查表，保证跨查询可比（不像 RRF 只在单个查询内有效）。
     *
     * <p>分档线来自 2026-12 实测：标书库相关片段余弦多在 0.56~0.87，
     * 因此 0.90 才给满分、0.68 只给 70 分，避免"沾点边"的片段虚高。</p>
     */
    private static int vectorLevel(double cos) {
        if (cos >= 0.90) {
            return 100;
        }
        if (cos >= 0.85) {
            return 92;
        }
        if (cos >= 0.80) {
            return 85;
        }
        if (cos >= 0.74) {
            return 78;
        }
        if (cos >= 0.68) {
            return 70;
        }
        if (cos >= 0.62) {
            return 62;
        }
        if (cos >= 0.56) {
            return 54;
        }
        if (cos >= 0.50) {
            return 45;
        }
        if (cos >= 0.42) {
            return 35;
        }
        return cos > 0 ? 25 : 0;
    }

    /**
     * 命中词覆盖率。
     *
     * <p>优先按"query 里有多少个字被覆盖"来算，而不是数命中词个数。原因：
     * "陆扬身份证" 会被二元组切成 陆扬 / 扬身 / 身份 / 份证，其中"扬身"是跨词拼出来的假词，
     * 正文里永远不存在。按词个数算就是 3/4 = 75%，只能拿 62 分——但正文里
     * 陆、扬、身、份、证 五个字其实全都在，用户看到的是一次完整的命中，不该被一个假词拖累。</p>
     *
     * <p>按字符算：每个命中词把它在 query 中占的字符标为已覆盖，最后算覆盖比例。
     * 假词覆盖的字符天然被真词覆盖，不影响结果。query 为空时退回按词个数算。</p>
     */
    private static double coverage(String text, List<String> tokens, String query) {
        if (text == null || text.isEmpty() || tokens == null || tokens.isEmpty()) {
            return 0.0D;
        }
        if (query != null && !query.trim().isEmpty()) {
            return charCoverage(text, tokens, query.trim());
        }
        int hit = 0;
        for (String token : tokens) {
            if (token != null && !token.isEmpty() && text.contains(token)) {
                hit++;
            }
        }
        return (double) hit / tokens.size();
    }

    /**
     * 按字符覆盖比例算命中率。
     *
     * @param text   比对文本（标题路径或正文）
     * @param tokens 查询切出的词
     * @param q      查询原句（已 trim）
     * @return 0~1 的覆盖比例
     */
    private static double charCoverage(String text, List<String> tokens, String q) {
        int n = q.length();
        boolean[] covered = new boolean[n];
        for (String token : tokens) {
            if (token == null || token.isEmpty()) {
                continue;
            }
            if (!text.contains(token)) {
                continue;
            }
            int from = q.indexOf(token);
            while (from >= 0) {
                for (int k = from; k < from + token.length() && k < n; k++) {
                    covered[k] = true;
                }
                from = q.indexOf(token, from + 1);
            }
        }
        int total = 0;
        int hit = 0;
        for (int i = 0; i < n; i++) {
            char c = q.charAt(i);
            // 标点、空白不参与分母，否则"张三，身份证"这类输入会凭空拉低分数
            if (c == ' ' || c == '\t' || c == '，' || c == ',' || c == '、' || c == '。' || c == '.'
                    || c == '；' || c == ';' || c == '：' || c == ':') {
                continue;
            }
            total++;
            if (covered[i]) {
                hit++;
            }
        }
        return total == 0 ? 0.0D : (double) hit / total;
    }

    /** 查询是否长到可以启用"原句连续出现"的判断 */
    private static boolean canUsePhrase(String query) {
        if (query == null) {
            return false;
        }
        return query.trim().length() >= MIN_QUERY_FOR_PHRASE;
    }

    private static boolean contains(String text, String query) {
        return text != null && query != null && text.contains(query.trim());
    }
}
