package com.vectorsearch.util;

/**
 * 轻量分词器：为 SQL Server 全文索引准备 content_tokens。
 *
 * <p>背景：全文索引建在 content_tokens 上，用的是英文分词器（LANGUAGE 1033），
 * 按空格和标点切词。如果直接塞中文原文，整段中文会变成一个大 token，全文检索基本废掉。</p>
 *
 * <p>这里不引第三方分词器（IK/HanLP 会增加依赖和启动开销），改用中文二元组（bigram）：
 * "安装工艺" → "安装 装工 工艺"。检索时把查询做同样处理，再用 CONTAINS 的 AND 组合，
 * 长词仍能精确命中，召回也比单字好。等以后接 IK，只需替换本类实现，表结构不用动。</p>
 */
public final class TextTokenizer {

    /** 单次参与分词的字符上限，防止超长片段把 tokens 撑得比正文还大 */
    private static final int MAX_CHARS = 3000;

    /**
     * 字母数字串超过这个长度，除了整串再额外切二元组。
     *
     * <p>为什么要这样：身份证号、统一社会信用代码、电话、合同编号这类长串，
     * 用户几乎不可能输全。只存整串的话，输入前 17 位（少一位）就一个 token 都命中不了，
     * 实测 17 位的查询召回 0 条。多存一份二元组，短输入、以及 OCR 错一位都能命中。</p>
     *
     * <p>阈值取 6：型号 DN100、M20 这类短串仍按整串走，不产生多余噪声。</p>
     */
    private static final int ALNUM_BIGRAM_MIN = 6;

    private TextTokenizer() {
    }

    /**
     * 把正文转成空格分隔的检索词序列。
     *
     * <p>规则：连续中文按 2 字滑窗切分；连续的字母/数字整体保留，长度 ≥ 6 的再加一份二元组；
     * 其它符号（标点、空白、Markdown 表格竖线等）一律丢弃。</p>
     *
     * @param text 原文，可为 null
     * @return 空格分隔的词序列，无内容时返回空串
     */
    public static String toTokens(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int limit = Math.min(text.length(), MAX_CHARS);
        StringBuilder sb = new StringBuilder(limit * 2);
        int i = 0;
        while (i < limit) {
            char c = text.charAt(i);
            if (isCjk(c)) {
                // 连续中文段落，做 2 字滑窗；单字成段时保留单字
                int j = i;
                while (j < limit && isCjk(text.charAt(j))) {
                    j++;
                }
                if (j - i == 1) {
                    sb.append(c).append(' ');
                } else {
                    for (int k = i; k + 1 < j; k++) {
                        sb.append(text.charAt(k)).append(text.charAt(k + 1)).append(' ');
                    }
                }
                i = j;
            } else if (Character.isLetterOrDigit(c)) {
                // 英文、数字、型号（如 DN100、M20）整体保留
                int j = i;
                while (j < limit && Character.isLetterOrDigit(text.charAt(j))) {
                    j++;
                }
                String word = text.substring(i, j);
                sb.append(word).append(' ');
                // 长串额外切二元组，让"号码只输一半""OCR 错一位"也能命中
                if (word.length() >= ALNUM_BIGRAM_MIN) {
                    for (int k = 0; k + 1 < word.length(); k++) {
                        sb.append(word.charAt(k)).append(word.charAt(k + 1)).append(' ');
                    }
                }
                i = j;
            } else {
                i++;
            }
        }
        return sb.toString().trim();
    }

    /**
     * 判断是否为中文字符（CJK 统一表意文字基本区）。
     *
     * @param c 字符
     * @return true 表示中文
     */
    private static boolean isCjk(char c) {
        return c >= '\u4E00' && c <= '\u9FFF';
    }
}
