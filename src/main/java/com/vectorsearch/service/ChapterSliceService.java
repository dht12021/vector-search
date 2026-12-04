package com.vectorsearch.service;

import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.split.SplitProperties;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 整章交付：把检索命中的末级片段，向上合并成用户真正要用的"一节"。
 *
 * <p>为什么要这一层：检索按末级标题切（如"（1）供货流程规划"），这样命中精度最高；
 * 但用户看到结果时，脑子里想的是"供货方案"整章——他要的是（1）(2)(3) 全带上，
 * 不是其中三段话。直接给他末级那一片，他会觉得"内容少了"。</p>
 *
 * <p>合并规则：沿标题路径一级一级往上试，只要这一层及其所有子孙的总字数不超过
 * {@code split.chapter-max-chars}（默认 3000 字），就继续往上；一旦再加一层就超标，
 * 停在上一次的结果。所以最终交付的层级是"能一次拿走、又装得下"的最高一层。</p>
 *
 * <p>同名章节防串：文档里"（三）供货方案"可能出现在两处。按标题前缀查会把两处一起捞出来，
 * 这里只取锚点所在的那一段连续 chunk_no，另一处不碰。</p>
 */
@Slf4j
@Service
public class ChapterSliceService {

    /** 标题路径分隔符，必须与 ChunkSplitter.Section#getPath 保持一致 */
    private static final String PATH_SEPARATOR = " > ";

    private final MaterialChunkMapper materialChunkMapper;

    private final SplitProperties splitProperties;

    public ChapterSliceService(MaterialChunkMapper materialChunkMapper,
                               SplitProperties splitProperties) {
        this.materialChunkMapper = materialChunkMapper;
        this.splitProperties = splitProperties;
    }

    /**
     * 为一个片段计算整章交付区间。
     *
     * @param anchor 命中的片段（需带 id / fileId / chunkNo / headingPath）
     * @return 交付计划；标题路径缺失时退化为单片
     */
    public ChapterPlan plan(MaterialChunk anchor) {
        ChapterPlan single = ChapterPlan.single(anchor);
        String path = anchor.getHeadingPath();
        if (path == null || path.isEmpty()) {
            return single;
        }

        String[] parts = path.split(java.util.regex.Pattern.quote(PATH_SEPARATOR));
        // 从最深一层往上试；至少保留"文件名 > 一级标题"两层
        ChapterPlan best = null;
        for (int depth = parts.length; depth >= 2; depth--) {
            String prefix = join(parts, depth);
            List<MaterialChunk> rows = materialChunkMapper.selectByHeadingPrefix(anchor.getFileId(), prefix);
            List<MaterialChunk> segment = continuousSegment(rows, anchor.getChunkNo());
            if (segment.isEmpty()) {
                continue;
            }
            int chars = 0;
            int start = Integer.MAX_VALUE;
            int end = -1;
            for (MaterialChunk row : segment) {
                chars += row.getCharCount() == null ? 0 : row.getCharCount();
                if (row.getElementStart() != null && row.getElementStart() < start) {
                    start = row.getElementStart();
                }
                if (row.getElementEnd() != null && row.getElementEnd() > end) {
                    end = row.getElementEnd();
                }
            }
            if (chars > splitProperties.getChapterMaxChars()) {
                // 再往上只会更大，没必要继续
                break;
            }
            best = new ChapterPlan();
            best.setHeadingPath(prefix);
            best.setElementStart(start);
            best.setElementEnd(end);
            best.setCharCount(chars);
            best.setChunkCount(segment.size());
            best.setDepth(depth);
        }
        return best == null ? single : best;
    }

    /**
     * 取锚点所在的那一段连续 chunk_no。
     *
     * <p>文档里同名章节出现两次时，两次的片段 chunk_no 中间隔着别的章节。
     * 按标题前缀查会把它们一起捞出来，直接取 min/max 会把中间无关的内容也装进去。</p>
     *
     * @param rows   按 chunk_no 升序的候选片段
     * @param anchor 锚点片段序号
     * @return 锚点所在连续段
     */
    private List<MaterialChunk> continuousSegment(List<MaterialChunk> rows, int anchor) {
        int startIdx = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).getChunkNo() != null && rows.get(i).getChunkNo() == anchor) {
                startIdx = i;
                break;
            }
        }
        if (startIdx < 0) {
            return rows;
        }
        // 向前扩：chunk_no 逐 1 递减才连续
        int from = startIdx;
        while (from > 0) {
            Integer cur = rows.get(from).getChunkNo();
            Integer prev = rows.get(from - 1).getChunkNo();
            if (cur != null && prev != null && prev == cur - 1) {
                from--;
            } else {
                break;
            }
        }
        // 向后扩：chunk_no 逐 1 递增才连续
        int to = startIdx;
        while (to < rows.size() - 1) {
            Integer cur = rows.get(to).getChunkNo();
            Integer next = rows.get(to + 1).getChunkNo();
            if (cur != null && next != null && next == cur + 1) {
                to++;
            } else {
                break;
            }
        }
        return rows.subList(from, to + 1);
    }

    private String join(String[] parts, int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) {
            if (i > 0) {
                sb.append(PATH_SEPARATOR);
            }
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    /** 交付计划：要裁哪一段、覆盖多少字、由几片合成 */
    public static class ChapterPlan {

        /** 交付层级对应的标题路径 */
        private String headingPath;

        /** 起始 body 元素下标 */
        private int elementStart = -1;

        /** 结束 body 元素下标（含） */
        private int elementEnd = -1;

        /** 覆盖字数 */
        private int charCount;

        /** 由几个片段合成 */
        private int chunkCount;

        /** 标题路径的层数，用来判断合并到了第几级 */
        private int depth;

        static ChapterPlan single(MaterialChunk anchor) {
            ChapterPlan plan = new ChapterPlan();
            plan.setHeadingPath(anchor.getHeadingPath());
            plan.setElementStart(anchor.getElementStart() == null ? -1 : anchor.getElementStart());
            plan.setElementEnd(anchor.getElementEnd() == null ? -1 : anchor.getElementEnd());
            plan.setCharCount(anchor.getCharCount() == null ? 0 : anchor.getCharCount());
            plan.setChunkCount(1);
            plan.setDepth(anchor.getHeadingPath() == null ? 0
                    : anchor.getHeadingPath().split(java.util.regex.Pattern.quote(PATH_SEPARATOR)).length);
            return plan;
        }

        public boolean isSliceable() {
            return elementStart >= 0 && elementEnd >= elementStart;
        }

        /** 是否合并了多片（用于前端提示"整章 · N 片"） */
        public boolean isMerged() {
            return chunkCount > 1;
        }

        public String getHeadingPath() {
            return headingPath;
        }

        public void setHeadingPath(String headingPath) {
            this.headingPath = headingPath;
        }

        public int getElementStart() {
            return elementStart;
        }

        public void setElementStart(int elementStart) {
            this.elementStart = elementStart;
        }

        public int getElementEnd() {
            return elementEnd;
        }

        public void setElementEnd(int elementEnd) {
            this.elementEnd = elementEnd;
        }

        public int getCharCount() {
            return charCount;
        }

        public void setCharCount(int charCount) {
            this.charCount = charCount;
        }

        public int getChunkCount() {
            return chunkCount;
        }

        public void setChunkCount(int chunkCount) {
            this.chunkCount = chunkCount;
        }

        public int getDepth() {
            return depth;
        }

        public void setDepth(int depth) {
            this.depth = depth;
        }
    }
}
