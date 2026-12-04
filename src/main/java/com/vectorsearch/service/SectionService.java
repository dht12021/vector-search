package com.vectorsearch.service;

import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.split.SplitProperties;
import com.vectorsearch.web.dto.SectionResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 整节展开：把被切成多片的同一节拼回完整正文。
 *
 * <p>为什么要这一步：检索时为了避免 Top5 被同一节的碎片占满，候选已经按节归并了，
 * 用户看到的 "节 2 片 · 1877 字" 只是一条代表。真正复制进标书时需要完整的一节，
 * 所以这里按 (文件, 标题路径) 把同节片段全部取回并按 chunk_no 顺序拼接。</p>
 *
 * <p>拼接必须去重叠：切分时用 overlap-chars 让相邻片段共享一部分文字（防止关键句被切断），
 * 直接拼会出现重复段落。去重叠的做法是拿前一页的尾部与后一页的开头找最长公共部分并裁掉。</p>
 */
@Service
public class SectionService {

    private static final Logger log = LoggerFactory.getLogger(SectionService.class);

    /** 无重叠时的片段分隔符：宁可多一个空行，也不要两段粘成一句 */
    private static final String PARAGRAPH_SEPARATOR = "\n\n";

    private final MaterialChunkMapper materialChunkMapper;

    /** 重叠字数从切分配置读，不在代码里写死，改了配置拼接逻辑自动跟着变 */
    private final SplitProperties splitProperties;

    public SectionService(MaterialChunkMapper materialChunkMapper, SplitProperties splitProperties) {
        this.materialChunkMapper = materialChunkMapper;
        this.splitProperties = splitProperties;
    }

    /**
     * 按任一片段 id 展开整节。
     *
     * @param chunkId 锚点片段 id
     * @return 整节内容；片段不存在或标题路径为空时返回 null
     */
    public SectionResponse loadSection(Long chunkId) {
        if (chunkId == null) {
            return null;
        }
        List<MaterialChunk> anchorList =
                materialChunkMapper.selectBatchIds(java.util.Collections.singletonList(chunkId));
        if (anchorList == null || anchorList.isEmpty()) {
            return null;
        }
        MaterialChunk anchor = anchorList.get(0);

        String path = anchor.getHeadingPath();
        // 标题路径为空的片段没有"节"的概念，只能返回它自己
        if (path == null || path.isEmpty()) {
            return single(anchor);
        }

        List<MaterialChunk> allRows =
                materialChunkMapper.selectSection(anchor.getFileId(), path);
        if (allRows == null || allRows.isEmpty()) {
            return single(anchor);
        }

        // 关键：同一标题路径在文档里可能出现多次（模板重复、"目录+正文"并存）。
        // 实测库里 44 个多片段组中有 5 组 chunk_no 断号，那些其实是两处同名章节，
        // 直接全拼会把中间隔着别的章节的内容串在一起。所以只取锚点所在的那一段连续区间。
        List<MaterialChunk> rows = continuousSegment(allRows, chunkId);
        int occurrence = countOccurrences(allRows);

        return mergeRows(rows, chunkId, anchor.getFileId(), anchor.getFileName(), path,
                anchor.getHeadingTitle(), allRows.size(), occurrence);
    }

    /**
     * 按标题前缀展开"整章"：把这一章（含所有子节）的片段按顺序拼成一段正文。
     *
     * <p>和 {@link #loadSection} 的区别：整节只拼同一标题路径，整章要连子孙一起拼。
     * 大纲检索定位到章节点后，用户在结果页点"查看整章"走的就是这里。</p>
     *
     * @param fileId 文件ID
     * @param prefix 章节点完整路径，如 "文件名 > 第五章 资格文件"
     * @return 整章正文；定位不到返回 null
     */
    public SectionResponse loadByPrefix(Long fileId, String prefix) {
        if (fileId == null || prefix == null || prefix.isEmpty()) {
            return null;
        }
        List<MaterialChunk> rows = materialChunkMapper.selectByHeadingPrefix(fileId, prefix);
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        List<Long> ids = new ArrayList<Long>();
        for (MaterialChunk row : rows) {
            ids.add(row.getId());
        }
        // selectByHeadingPrefix 只带定位列，正文要单独再取一次
        List<MaterialChunk> full = materialChunkMapper.selectBatchIds(ids);
        if (full == null || full.isEmpty()) {
            return null;
        }
        List<MaterialChunk> sorted = new ArrayList<MaterialChunk>(full);
        sorted.sort((a, b) -> Integer.compare(
                a.getChunkNo() == null ? 0 : a.getChunkNo(),
                b.getChunkNo() == null ? 0 : b.getChunkNo()));

        MaterialChunk first = sorted.get(0);
        return mergeRows(sorted, first.getId(), fileId, first.getFileName(), prefix,
                first.getHeadingTitle(), sorted.size(), countOccurrences(sorted));
    }

    /**
     * 把一组按顺序排列的片段拼成整段正文，并去掉切分重叠。
     *
     * <p>被 loadSection 和 loadByPrefix 共用，保证"整节"和"整章"口径一致：
     * 字数按库里 char_count 累计，重叠按配置上限逐级下探，同一套逻辑。</p>
     */
    private SectionResponse mergeRows(List<MaterialChunk> rows, Long chunkId, Long fileId,
                                      String fileName, String path, String title,
                                      int sectionTotal, int occurrence) {
        int overlapLimit = Math.min(splitProperties.getOverlapChars(),
                Math.max(1, splitProperties.getMaxChars() / 4));

        SectionResponse response = new SectionResponse();
        response.setChunkId(chunkId);
        response.setFileId(fileId);
        response.setFileName(fileName);
        response.setHeadingPath(path);
        response.setHeadingTitle(title);
        response.setChunkCount(rows.size());
        response.setOverlapLimit(overlapLimit);
        response.setSectionTotal(sectionTotal);
        response.setOccurrenceCount(occurrence);

        List<Long> ids = new ArrayList<Long>();
        List<Integer> trimmedPerChunk = new ArrayList<Integer>();
        StringBuilder merged = new StringBuilder();
        int rawChars = 0;
        int trimmedTotal = 0;

        for (int i = 0; i < rows.size(); i++) {
            MaterialChunk row = rows.get(i);
            String text = row.getContent() == null ? "" : row.getContent();
            ids.add(row.getId());
            // 用库里的真实字数，不重新数，保持与页面显示的口径一致
            rawChars += row.getCharCount() == null ? text.length() : row.getCharCount();

            if (i == 0) {
                merged.append(text);
                trimmedPerChunk.add(0);
                continue;
            }

            String prev = rows.get(i - 1).getContent() == null ? "" : rows.get(i - 1).getContent();
            int overlap = findOverlap(prev, text, overlapLimit);
            trimmedPerChunk.add(overlap);
            trimmedTotal += overlap;

            if (overlap > 0) {
                // 有重叠：裁掉重复开头，直接接上
                merged.append(text.substring(overlap));
            } else {
                // 没找到重叠：说明两片不是硬切出来的，中间加空行保段落
                if (merged.length() > 0 && !merged.toString().endsWith("\n")) {
                    merged.append(PARAGRAPH_SEPARATOR);
                }
                merged.append(text);
            }
        }

        response.setChunkIds(ids);
        response.setTrimmedPerChunk(trimmedPerChunk);
        response.setRawChars(rawChars);
        response.setTrimmedChars(trimmedTotal);
        response.setTotalChars(merged.length());
        response.setContent(merged.toString());
        // 篇幅明显偏薄：多半是"详见下节"这类过渡句，真正内容在相邻章节，
        // 而跨章节没有重叠保护也拼不过来，必须提醒人工确认
        response.setThinSection(merged.length() < splitProperties.getMinChars() * 2);

        log.info("整段合并：anchor={} path={} 片数={} 原始={}字 去重={}字 输出={}字",
                chunkId, path, rows.size(), rawChars, trimmedTotal, merged.length());
        return response;
    }

    /**
     * 找前一页尾部与后一页开头的最长公共部分。
     *
     * <p>切分时 part 做过 trim()，所以实际重叠往往略小于配置的 120 字，
     * 因此从 overlapLimit 往下逐一尝试，取第一个能对上的长度。</p>
     *
     * @param prev    前一页正文
     * @param cur     后一页正文
     * @param overlap 重叠上限（来自配置）
     * @return 需要从 cur 开头裁掉的字数，0 表示没重叠
     */
    private int findOverlap(String prev, String cur, int overlap) {
        if (prev == null || cur == null || prev.isEmpty() || cur.isEmpty()) {
            return 0;
        }
        int max = Math.min(overlap, Math.min(prev.length(), cur.length()));
        // 从长到短试，找到最长的那一段，宁可少裁也不要裁多了内容
        for (int len = max; len >= 8; len--) {
            if (prev.regionMatches(prev.length() - len, cur, 0, len)) {
                return len;
            }
        }
        return 0;
    }

    /**
     * 取锚点所在的那一段 chunk_no 连续的片段。
     *
     * <p>入库时 chunk_no 是文件内全局递增的，所以"同一标题路径 + chunk_no 连续"
     * 才能证明这些片段是同一处正文被切开的。断号说明同名的另一处出现了，
     * 必须在那里断开，否则会把不相干的内容拼进来。</p>
     *
     * @param rows    同一标题路径下的全部片段（已按 chunk_no 升序）
     * @param chunkId 锚点片段 id
     * @return 锚点所在的连续区间
     */
    private List<MaterialChunk> continuousSegment(List<MaterialChunk> rows, Long chunkId) {
        int anchorIdx = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).getId() != null && rows.get(i).getId().equals(chunkId)) {
                anchorIdx = i;
                break;
            }
        }
        // 锚点不在这一组里（理论上不该发生），保守起见只返回它自己
        if (anchorIdx < 0) {
            List<MaterialChunk> only = new ArrayList<MaterialChunk>();
            only.add(rows.get(0));
            return only;
        }

        int left = anchorIdx;
        while (left > 0 && isConsecutive(rows.get(left - 1), rows.get(left))) {
            left--;
        }
        int right = anchorIdx;
        while (right < rows.size() - 1 && isConsecutive(rows.get(right), rows.get(right + 1))) {
            right++;
        }
        return new ArrayList<MaterialChunk>(rows.subList(left, right + 1));
    }

    /** 两条片段的 chunk_no 是否严格相邻（相差 1）；任一侧为 null 视为不相邻，宁可不合并 */
    private boolean isConsecutive(MaterialChunk a, MaterialChunk b) {
        if (a.getChunkNo() == null || b.getChunkNo() == null) {
            return false;
        }
        return b.getChunkNo() - a.getChunkNo() == 1;
    }

    /**
     * 统计这一节在文档里出现了几处（chunk_no 连续段的数量）。
     *
     * <p>大于 1 时前端可以提示"本节在文档中另有多处同名章节，这里只展开了当前这一处"，
     * 避免用户以为内容缺失。</p>
     */
    private int countOccurrences(List<MaterialChunk> rows) {
        if (rows.isEmpty()) {
            return 0;
        }
        int count = 1;
        for (int i = 1; i < rows.size(); i++) {
            if (!isConsecutive(rows.get(i - 1), rows.get(i))) {
                count++;
            }
        }
        return count;
    }

    /** 无法拼节时，把单条当成一节返回，保证接口行为一致 */
    private SectionResponse single(MaterialChunk chunk) {
        SectionResponse response = new SectionResponse();
        response.setChunkId(chunk.getId());
        response.setFileId(chunk.getFileId());
        response.setFileName(chunk.getFileName());
        response.setHeadingPath(chunk.getHeadingPath());
        response.setHeadingTitle(chunk.getHeadingTitle());
        response.setChunkCount(1);
        response.setOverlapLimit(0);
        String content = chunk.getContent() == null ? "" : chunk.getContent();
        response.setContent(content);
        response.setTotalChars(content.length());
        response.setRawChars(chunk.getCharCount() == null ? content.length() : chunk.getCharCount());
        response.setTrimmedChars(0);
        List<Long> ids = new ArrayList<Long>();
        ids.add(chunk.getId());
        response.setChunkIds(ids);
        List<Integer> trimmed = new ArrayList<Integer>();
        trimmed.add(0);
        response.setTrimmedPerChunk(trimmed);
        return response;
    }
}
