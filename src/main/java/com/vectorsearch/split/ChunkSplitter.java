package com.vectorsearch.split;

import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.split.model.DocElement;
import lombok.extern.slf4j.Slf4j;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 核心切分器：标题树 + 字数约束。
 *
 * <p>流程：</p>
 * <ol>
 *   <li>用栈维护标题层级，遇到标题就把上一段正文收口成一个片段</li>
 *   <li>每个片段的 headingPath 是从根到当前节点的标题链，用于精确检索与出处展示</li>
 *   <li>过小片段并入前一片段</li>
 *   <li>过大片段<b>按元素重新打包</b>，而不是按字符硬切</li>
 * </ol>
 *
 * <p>第四步为什么必须按元素而不是按字符：片段要落成独立 docx，就得知道自己覆盖原文
 * 第几个到第几个 body 元素。按字符切只有一段文字，找不回位置；按元素打包则每个片段
 * 天然带着一段完整的元素引用，裁出来的文件和片段正文严格对应。</p>
 *
 * <p>重叠也改成元素级：上一片末尾若干个元素复制到下一片开头，直到累计字数接近
 * {@code overlap-chars}。这样重叠不只是文字重复，裁出来的两份 docx 也是真实的元素重叠，
 * 整节展开时按文本去重仍然有效。</p>
 */
@Slf4j
public class ChunkSplitter {

    private final SplitProperties properties;

    public ChunkSplitter(SplitProperties properties) {
        this.properties = properties;
    }

    /**
     * 切分。
     *
     * @param fileName 文件名，用于拼接路径根节点
     * @param elements 解析后的元素列表
     * @return 片段列表（已重排序号）
     */
    public List<ChunkDraft> split(String fileName, List<DocElement> elements) {
        List<ChunkDraft> raw = buildRawChunks(fileName, elements);
        List<ChunkDraft> merged = mergeSmallChunks(raw);

        List<ChunkDraft> result = new ArrayList<>();
        for (ChunkDraft chunk : merged) {
            if (chunk.getCharCount() > properties.getMaxChars()) {
                result.addAll(splitLargeChunk(chunk));
            } else {
                result.add(chunk);
            }
        }
        renumber(result);
        return result;
    }

    /**
     * 第一遍：按标题树收口。
     */
    private List<ChunkDraft> buildRawChunks(String fileName, List<DocElement> elements) {
        String rootTitle = properties.isIncludeFileName() ? stripExtension(fileName) : "";

        Deque<Section> stack = new ArrayDeque<>();
        stack.push(new Section(0, rootTitle, null));

        List<ChunkDraft> chunks = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        List<DocElement> collected = new ArrayList<>();

        // 标题先攒着，等这一节的第一段正文到了再一起进片段。
        // 直接塞进当前缓冲区的话，"标题下没有正文"的短节会被并进上一片，
        // 结果上一片末尾莫名其妙多出两个标题行，裁出来的文件也就带着这个尾巴。
        List<DocElement> pendingHeadings = new ArrayList<>();

        for (DocElement element : elements) {
            if (element.isHeading()) {
                flush(stack, body, collected, chunks);
                while (!stack.isEmpty() && stack.peek().getLevel() >= element.getHeadingLevel()) {
                    stack.pop();
                }
                stack.push(new Section(element.getHeadingLevel(), element.getText(), stack.peek()));
                pendingHeadings.add(element);
                continue;
            }
            // 这一节终于有内容了，标题链跟着一起进来
            for (DocElement heading : pendingHeadings) {
                appendElement(body, collected, heading);
            }
            pendingHeadings.clear();
            appendElement(body, collected, element);
        }
        flush(stack, body, collected, chunks);

        if (!pendingHeadings.isEmpty()) {
            // 文档以标题结尾，或整段内容被识别成一串标题、底下没有正文。
            // 以前这里直接丢掉，结果是文字凭空消失（实测一份文档这样丢了 614 字）。
            // 现在把剩下的标题文字自己拼成一片：宁可多一条短候选，也不能吞内容。
            for (DocElement heading : pendingHeadings) {
                appendElement(body, collected, heading);
            }
            pendingHeadings.clear();
            flush(stack, body, collected, chunks);
            log.debug("文档末尾的标题链已单独成片，不丢弃");
        }
        return chunks;
    }

    /**
     * 把一个元素收进当前片段缓冲区。
     *
     * <p>元素必须无条件加入 {@code collected}（它是裁片的位置依据），
     * 但纯图段落和纯图表格没有文字，就不往正文里写占位符——
     * 否则用户复制片段正文时会看到一堆 "[图]"，还得手动删。</p>
     */
    private void appendElement(StringBuilder body, List<DocElement> collected, DocElement element) {
        collected.add(element);
        String text = element.getText();
        if (text == null || text.isEmpty()) {
            return;
        }
        if (element.isTable() || element.isImageAnchor()) {
            body.append(text).append("\n\n");
        } else {
            body.append(text).append('\n');
        }
    }

    /** 把缓冲区里累积的正文挂到当前最深标题上，产出一个片段 */
    private void flush(Deque<Section> stack, StringBuilder body, List<DocElement> collected,
                       List<ChunkDraft> chunks) {
        String text = body.toString().trim();
        body.setLength(0);
        // 只有图、没有文字的片段也要留：图本身是要用的素材，
        // 不能因为没字就把它当成空段丢掉。
        if (collected.isEmpty() || (text.isEmpty() && countImages(collected) == 0)) {
            collected.clear();
            return;
        }
        Section section = stack.peek();

        ChunkDraft chunk = new ChunkDraft();
        // 无标题的片段（文档开头那几段前言）不能留空标题，
        // 否则检索结果页只能显示文件名，用户看不出这条到底是什么内容。
        String title = section.getLevel() == 0 ? guessTitle(text) : section.getTitle();
        chunk.setHeadingTitle(title);
        // 补出来的标题也要进路径，否则结果页上这块只显示文件名，
        // 和标题字段对不上，看着像两条不同的东西。
        String path = section.getPath();
        chunk.setHeadingPath(title.isEmpty() || section.getLevel() > 0 ? path
                : (path.isEmpty() ? title : path + " > " + title));
        chunk.setHeadingLevel(section.getLevel());
        chunk.setContent(text);
        chunk.setSourceElements(new ArrayList<>(collected));
        chunk.setImageCount(countImages(collected));
        // 只有表格、没有文字时标记为表格片段，检索时可以单独调权重
        chunk.setChunkType(hasPlainText(collected) ? ChunkDraft.ChunkType.TEXT : ChunkDraft.ChunkType.TABLE);
        fillRange(chunk);
        chunks.add(chunk);

        collected.clear();
    }

    /**
     * 第二遍：碎片合并。
     *
     * <p>小的并进前一片，但<b>只在同一节内</b>。以前只判"小于 min"，
     * 跨节也照并没商量：一节只有一两句话时，它会被上一节的正文吞掉，
     * 而 headingPath 不跟着改，检索结果里"（1）售后服务"挂在"进度保证措施"下面，
     * 归属直接错位。跨节的小片宁可保留——它有自己的标题，检索能单独命中。</p>
     */
    private List<ChunkDraft> mergeSmallChunks(List<ChunkDraft> chunks) {
        List<ChunkDraft> result = new ArrayList<>();
        int min = properties.getMinChars();

        for (ChunkDraft chunk : chunks) {
            if (!result.isEmpty() && chunk.getCharCount() < min
                    && result.get(result.size() - 1).getChunkType() == ChunkDraft.ChunkType.TEXT
                    && sameSection(result.get(result.size() - 1), chunk)) {
                ChunkDraft previous = result.get(result.size() - 1);
                previous.setContent(previous.getContent() + "\n" + chunk.getContent());
                // 元素也要跟着合并，否则裁出来的区间会少掉后并入的这部分
                previous.getSourceElements().addAll(chunk.getSourceElements());
                previous.setImageCount(previous.getImageCount() + chunk.getImageCount());
                fillRange(previous);
                continue;
            }
            result.add(chunk);
        }

        // 文档开头若是一小段无标题前言，并入后面第一个片段
        if (result.size() > 1) {
            ChunkDraft first = result.get(0);
            if (first.getCharCount() < min && first.getHeadingTitle().isEmpty()) {
                ChunkDraft second = result.get(1);
                second.setContent(first.getContent() + "\n" + second.getContent());
                List<DocElement> merged = new ArrayList<>(first.getSourceElements());
                merged.addAll(second.getSourceElements());
                second.setSourceElements(merged);
                second.setImageCount(first.getImageCount() + second.getImageCount());
                fillRange(second);
                result.remove(0);
            }
        }
        return result;
    }

    /** 两片是否同属一节，按标题路径判断 */
    private boolean sameSection(ChunkDraft a, ChunkDraft b) {
        String pathA = a.getHeadingPath();
        String pathB = b.getHeadingPath();
        return pathA == null ? pathB == null : pathA.equals(pathB);
    }

    /**
     * 第三遍：超长片段按元素重新打包。
     *
     * <p>每个元素是原子的（一个段落或一张表），只在元素之间下刀，所以每一片都是
     * "完整的几个元素"，裁出来就是一个可以独立打开、格式完整的 docx。</p>
     *
     * <p>唯一的例外是单个元素本身就超过 maxChars（某些标书一个自然段能写三千字）。
     * 这种情况下只能在元素内部按句读切，该片标记 sliceExact=0，裁出来会连带整段，
     * 需要提示用户"这一片是长段落的一部分"。</p>
     *
     * <p>但表格是例外中的例外：markdown 表头与分隔行一断，下半片就成了没有列名的
     * 裸数据，裁出来的 docx 也是半张表。所以表格永远不做字符切分，宁可超长。</p>
     */
    private List<ChunkDraft> splitLargeChunk(ChunkDraft chunk) {
        List<DocElement> elements = chunk.getSourceElements();
        int max = properties.getMaxChars();
        int overlap = Math.min(properties.getOverlapChars(), max / 4);

        if (elements == null || elements.isEmpty()) {
            return splitByText(chunk);
        }

        List<ChunkDraft> parts = new ArrayList<>();
        int startIdx = 0;
        while (startIdx < elements.size()) {
            int endIdx = startIdx;
            int size = 0;
            while (endIdx < elements.size()) {
                int next = elements.get(endIdx).length() + 1;
                // 组里只有一个很短的元素（典型就是小节标题）且后面还有内容时不收口：
                // 否则"8 字标题"会独占一片，检索里是纯噪声，和下文也断了联系。
                boolean onlyOneShortElement = endIdx == startIdx + 1 && size < max / 2;
                if (size + next > max && endIdx > startIdx && !onlyOneShortElement) {
                    break;
                }
                size += next;
                endIdx++;
            }

            List<DocElement> group = elements.subList(startIdx, endIdx);
            DocElement last = group.get(group.size() - 1);
            if (last.length() > max) {
                if (last.isTable()) {
                    // 表格是原子：宁可这一片超长，也不能把 markdown 表和表头切开。
                    // 也不参与重叠回退——大表复制到下一片开头等于白算一遍字数。
                    log.warn("表格元素 {} 字，超过 max-chars {}，独占一片、不按字符切分",
                            last.length(), max);
                    parts.add(buildPart(chunk, group));
                    startIdx = endIdx;
                    continue;
                }
                // 超长元素前面的短元素（通常是标题）必须并进它的第一片：
                // 否则"8 字标题"会单独成一片，检索里是纯噪声，还和下文断了重叠。
                List<DocElement> prefix = new ArrayList<>(group.subList(0, group.size() - 1));
                parts.addAll(splitSingleLongElement(chunk, last, prefix));
            } else {
                parts.add(buildPart(chunk, group));
            }

            if (endIdx >= elements.size()) {
                break;
            }
            // 元素级重叠：从本片尾部回退若干元素，塞到下一片开头
            int backIdx = endIdx;
            int overlapChars = 0;
            while (backIdx > startIdx + 1 && overlapChars < overlap) {
                backIdx--;
                overlapChars += elements.get(backIdx).length() + 1;
            }
            startIdx = Math.max(backIdx, startIdx + 1);
        }
        return parts;
    }

    /**
     * 单个元素超长：按句读在元素内部切，标记为非精确区间。
     *
     * @param prefix 排在超长元素前面的短元素（标题、引言段），只并进第一片
     */
    private List<ChunkDraft> splitSingleLongElement(ChunkDraft parent, DocElement element,
                                                   List<DocElement> prefix) {
        List<ChunkDraft> parts = new ArrayList<>();
        String text = element.getText();
        String prefixText = joinElements(prefix);
        int max = properties.getMaxChars();
        // 第一片已经带了前缀字数，切点要相应前移，否则会超过 max
        int firstMax = Math.max(max - prefixText.length(), max / 2);
        int overlap = Math.min(properties.getOverlapChars(), max / 4);
        int start = 0;
        boolean firstPiece = true;

        while (start < text.length()) {
            int limit = firstPiece ? firstMax : max;
            int end = Math.min(start + limit, text.length());
            if (end < text.length()) {
                int boundary = findBoundary(text, start, end);
                if (boundary > start) {
                    end = boundary;
                }
            }
            String part = text.substring(start, end).trim();
            if (!part.isEmpty()) {
                ChunkDraft piece = newPiece(parent);
                List<DocElement> source = new ArrayList<>();
                if (firstPiece && !prefix.isEmpty()) {
                    piece.setContent((prefixText + part).trim());
                    source.addAll(prefix);
                } else {
                    piece.setContent(part);
                }
                source.add(element);
                piece.setSourceElements(source);
                piece.setImageCount(element.getImageCount() + (firstPiece ? countImages(prefix) : 0));
                piece.setSliceExact(0);
                fillRange(piece);
                parts.add(piece);
                firstPiece = false;
            }
            if (end >= text.length()) {
                break;
            }
            int nextStart = end - overlap;
            start = nextStart > start ? nextStart : end;
        }
        return parts;
    }

    /** 把一组元素按正文排版规则拼成字符串：表格和纯图段落后留空行 */
    private String joinElements(List<DocElement> elements) {
        StringBuilder sb = new StringBuilder();
        for (DocElement element : elements) {
            String text = element.getText();
            if (text == null || text.isEmpty()) {
                continue;
            }
            sb.append(text).append(element.isTable() || element.isImageAnchor() ? "\n\n" : "\n");
        }
        return sb.toString();
    }

    /** 没有元素信息的兜底：整段按文本切 */
    private List<ChunkDraft> splitByText(ChunkDraft chunk) {
        List<ChunkDraft> parts = new ArrayList<>();
        String text = chunk.getContent();
        int max = properties.getMaxChars();
        int overlap = Math.min(properties.getOverlapChars(), max / 4);
        int start = 0;

        while (start < text.length()) {
            int end = Math.min(start + max, text.length());
            if (end < text.length()) {
                int boundary = findBoundary(text, start, end);
                if (boundary > start) {
                    end = boundary;
                }
            }
            String part = text.substring(start, end).trim();
            if (!part.isEmpty()) {
                ChunkDraft piece = newPiece(chunk);
                piece.setContent(part);
                piece.setSliceExact(0);
                parts.add(piece);
            }
            if (end >= text.length()) {
                break;
            }
            int nextStart = end - overlap;
            start = nextStart > start ? nextStart : end;
        }
        return parts;
    }

    /** 用一组连续元素构造一个子片段 */
    private ChunkDraft buildPart(ChunkDraft parent, List<DocElement> group) {
        ChunkDraft piece = newPiece(parent);
        StringBuilder sb = new StringBuilder();
        for (DocElement element : group) {
            String text = element.getText();
            if (text == null || text.isEmpty()) {
                continue;
            }
            if (element.isTable() || element.isImageAnchor()) {
                sb.append(text).append("\n\n");
            } else {
                sb.append(text).append('\n');
            }
        }
        piece.setContent(sb.toString().trim());
        piece.setSourceElements(new ArrayList<>(group));
        piece.setImageCount(countImages(group));
        fillRange(piece);
        return piece;
    }

    private ChunkDraft newPiece(ChunkDraft parent) {
        ChunkDraft piece = new ChunkDraft();
        piece.setHeadingPath(parent.getHeadingPath());
        piece.setHeadingTitle(parent.getHeadingTitle());
        piece.setHeadingLevel(parent.getHeadingLevel());
        piece.setChunkType(parent.getChunkType());
        return piece;
    }

    /** 用元素首尾的 bodyIndex 回填区间 */
    private void fillRange(ChunkDraft chunk) {
        List<DocElement> elements = chunk.getSourceElements();
        if (elements == null || elements.isEmpty()) {
            chunk.setElementStart(-1);
            chunk.setElementEnd(-1);
            return;
        }
        chunk.setElementStart(elements.get(0).getBodyIndex());
        chunk.setElementEnd(elements.get(elements.size() - 1).getBodyIndex());
    }

    private int countImages(List<DocElement> elements) {
        int count = 0;
        for (DocElement element : elements) {
            count += element.getImageCount();
        }
        return count;
    }

    /**
     * 片段里是否有正文文字（决定片段类型 TEXT / TABLE）。
     *
     * <p>标题不算正文：一个"标题 + 表格"的片段本质上是表格素材，
     * 把标题算进来会让它退化成 TEXT，表格片段在检索里的独立权重也就没了。</p>
     */
    private boolean hasPlainText(List<DocElement> elements) {
        for (DocElement element : elements) {
            if (element.isHeading()) {
                continue;
            }
            if (!element.isTable() && element.getText() != null && !element.getText().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** 从 end 往前找合适的切点：先找换行，再找句读，找不到就原位硬切 */
    private int findBoundary(String text, int start, int end) {
        double ratio = 0.4D;
        int lowerBound = Math.max(start + 1, (int) (start + (end - start) * (1 - ratio)));

        for (int i = end - 1; i > lowerBound; i--) {
            if (text.charAt(i) == '\n') {
                return i;
            }
        }
        for (int i = end - 1; i > lowerBound; i--) {
            char c = text.charAt(i);
            if (c == '。' || c == '；' || c == '！' || c == '？' || c == '.' || c == ';') {
                return i + 1;
            }
        }
        return end;
    }

    /** 重排 chunkNo，从 1 开始连续编号 */
    private void renumber(List<ChunkDraft> chunks) {
        int no = 1;
        for (ChunkDraft chunk : chunks) {
            chunk.setChunkNo(no++);
        }
    }

    private static String stripExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /**
     * 给没有标题的片段猜一个标题：取正文第一行。
     *
     * <p>投标文件开头常把材料名（"法定代表人身份证明书"）写成加粗正文而不是标题样式，
     * 识别不出层级，整段就落在"无标题"这一节里。这时拿第一行当标题，至少结果页上
     * 能看出这条是什么材料。只有"短且不像句子"才采用，避免把半句话当标题。</p>
     *
     * @param text 片段正文
     * @return 猜出来的标题；猜不出来返回空串
     */
    private static String guessTitle(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int cut = text.indexOf('\n');
        String first = (cut >= 0 ? text.substring(0, cut) : text).trim();
        if (first.isEmpty() || first.length() > 25) {
            return "";
        }
        for (String mark : new String[]{"，", "。", "：", "；", "！", "？", ",", ":"}) {
            if (first.contains(mark)) {
                return "";
            }
        }
        return first;
    }

    /** 标题树节点 */
    private static class Section {

        private final int level;

        private final String title;

        private final Section parent;

        Section(int level, String title, Section parent) {
            this.level = level;
            this.title = title;
            this.parent = parent;
        }

        int getLevel() {
            return level;
        }

        String getTitle() {
            return title;
        }

        /** 从根到当前节点的标题链，用 " > " 连接；相邻重复的标题会被去掉 */
        String getPath() {
            Deque<String> titles = new ArrayDeque<>();
            Section cursor = this;
            while (cursor != null) {
                String title = cursor.title;
                if (!title.isEmpty()) {
                    // 原文常见“（三）供货方案”下面又写一个 Heading4“供货方案”，
                    // 逐字比较不算重复，路径就成了“（三）供货方案 > 供货方案 > （1）…”。
                    // 只有内层是不带编号的纯文字、且和外层去掉编号后同名，才认定是冗余标题，
                    // 合并后留外层那个——它带编号，更像真正的章节名。
                    // 反过来“质量控制措施 > （2）质量控制措施”这种撞名是父节和子节，
                    // 内层带编号，不能合并，否则两个子节会落到同一条路径上。
                    if (!titles.isEmpty()) {
                        String inner = titles.peekFirst();
                        if (!hasNumbering(inner) && stripNumbering(inner).equals(stripNumbering(title))) {
                            titles.removeFirst();
                        }
                    }
                    titles.addFirst(title);
                }
                cursor = cursor.parent;
            }
            return String.join(" > ", titles);
        }

        /** 标题是否以编号开头 */
        private static boolean hasNumbering(String title) {
            return title != null && NUMBERING.matcher(title).find();
        }

        /** 去掉标题开头的编号：（）/()被括数字、一、二、、1、1.2、① */
        private static String stripNumbering(String title) {
            if (title == null) {
                return "";
            }
            return NUMBERING.matcher(title).replaceFirst("").replaceAll("\\s+", "").trim();
        }
    }

    /** 标题开头的编号部分 */
    private static final java.util.regex.Pattern NUMBERING = java.util.regex.Pattern.compile(
            "^\\s*(?:[（(][一二三四五六七八九十0-9]{1,4}[）)]"
            + "|[一二三四五六七八九十]{1,4}[、.．]"
            + "|\\d{1,2}(?:[.．]\\d{1,2})*[、.．]?"
            + "|[\u2460-\u2473])\\s*");
}
