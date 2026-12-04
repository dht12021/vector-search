package com.vectorsearch.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.vectorsearch.config.EmbeddingProperties;
import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.domain.entity.MaterialFile;
import com.vectorsearch.domain.entity.MaterialImage;
import com.vectorsearch.infra.embedding.EmbeddingService;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.mapper.MaterialFileMapper;
import com.vectorsearch.mapper.MaterialImageMapper;
import com.vectorsearch.split.ChunkSplitService;
import com.vectorsearch.split.SplitProperties;
import com.vectorsearch.split.SplitResult;
import com.vectorsearch.split.model.ChunkDraft;
import com.vectorsearch.split.model.DocImage;
import com.vectorsearch.util.HashUtils;
import com.vectorsearch.util.TextTokenizer;
import com.vectorsearch.util.VectorUtils;
import com.vectorsearch.web.dto.IngestResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 片段入库服务：切分结果 → material_chunk + material_image + material_file。
 *
 * <p>一次入库 = 一个 fileId + 一个 version。重传同一 fileId 时版本号自动 +1，
 * 并把旧版本逻辑删除，保证"一个文件只有一份有效片段"，检索侧不用自己挑版本。</p>
 *
 * <p>相对老版本多做了三件事：</p>
 * <ol>
 *   <li><b>原文档留档</b>。没有原文档就裁不出片段，存一份到 {@code storage.root/source}。</li>
 *   <li><b>逐片裁文件</b>。按片段的元素区间把原文裁一份，落成独立 docx。
 *       裁片失败不阻断入库，只把 slicePath 留空并计数，文字照样进库。</li>
 *   <li><b>图片逐张建行</b>。一张片段里可能同时有公章和身份证，两张图要各自能被检索到，
 *       但返回的是同一个片段文件，所以图必须单独成行、单独打标签。</li>
 * </ol>
 *
 * <p>向量化是可选项：embedding.enabled=false 时片段照样入库，index_status 留 0，
 * 等网关就绪后跑补偿任务再补向量，正文和结构数据不会因此丢失。</p>
 */
@Slf4j
@Service
public class ChunkIngestService {

    /**
     * SQL Server 单条 INSERT 最多 2100 个参数。
     * 片段表每行现在是 21 个参数，80 行 = 1680，留出余量。
     */
    private static final int BATCH_SIZE = 80;

    /** 图片表每行 17 个参数，80 行 = 1360，同样安全 */
    private static final int IMAGE_BATCH_SIZE = 80;

    /** 送去向量化的文本上限，防止超长片段超过模型上下文 */
    private static final int MAX_EMBED_CHARS = 2000;

    /** 图片上下文的取字半径 */
    private static final int NEARBY_RADIUS = 200;

    private final ChunkSplitService chunkSplitService;

    private final MaterialChunkMapper materialChunkMapper;

    private final MaterialImageMapper materialImageMapper;

    private final MaterialFileMapper materialFileMapper;

    private final SliceStorageService sliceStorageService;

    private final EmbeddingService embeddingService;

    private final EmbeddingProperties embeddingProperties;

    private final ImageOcrService imageOcrService;

    private final ImageCaptionService imageCaptionService;

    public ChunkIngestService(ChunkSplitService chunkSplitService,
                              MaterialChunkMapper materialChunkMapper,
                              MaterialImageMapper materialImageMapper,
                              MaterialFileMapper materialFileMapper,
                              SliceStorageService sliceStorageService,
                              EmbeddingService embeddingService,
                              EmbeddingProperties embeddingProperties,
                              ImageOcrService imageOcrService,
                              ImageCaptionService imageCaptionService) {
        this.chunkSplitService = chunkSplitService;
        this.materialChunkMapper = materialChunkMapper;
        this.materialImageMapper = materialImageMapper;
        this.materialFileMapper = materialFileMapper;
        this.sliceStorageService = sliceStorageService;
        this.embeddingService = embeddingService;
        this.embeddingProperties = embeddingProperties;
        this.imageOcrService = imageOcrService;
        this.imageCaptionService = imageCaptionService;
    }

    /**
     * 从文件入库：切分 + 留档 + 裁片 + 图片入库。
     *
     * <p>入库必须以"文件"为单位而不是流，因为裁片段要反复打开原文档；
     * 流形式的调用由 {@link #ingest(InputStream, String, Long, SplitProperties)}
     * 落到临时文件后转调这里。</p>
     *
     * @param sourceFile 原始 docx
     * @param fileName   文件名（展示用）
     * @param fileId     素材库文件ID；为空时用毫秒时间戳
     * @param override   切分参数覆盖，null 用默认
     * @return 入库结果
     * @throws IOException 读取或落盘失败
     */
    public IngestResult ingestFile(File sourceFile, String fileName, Long fileId,
                                   SplitProperties override) throws IOException {
        long start = System.currentTimeMillis();

        SplitResult splitResult = chunkSplitService.splitDocument(sourceFile, fileName, override);
        List<ChunkDraft> drafts = splitResult.getChunks();
        if (drafts.isEmpty()) {
            throw new IllegalStateException("没有切出任何片段，请检查文档内容");
        }

        long effectiveFileId = fileId != null ? fileId : System.currentTimeMillis();
        int version = materialChunkMapper.selectMaxVersion(effectiveFileId) + 1;

        // ---- 1. 原文档留档 ----
        String sourcePath = sliceStorageService.saveSource(sourceFile, effectiveFileId, version);
        Path storedSource = sliceStorageService.resolve(sourcePath);
        log.info("原文档已留档：{}", sourcePath);

        // ---- 2. 逐片裁文件 ----
        SliceStats sliceStats = sliceAll(drafts, storedSource, effectiveFileId, version);

        // ---- 3. 图片识别 + 实体化 + 向量化 ----
        // 图片得在实体化之前识别：识别出来的文字要并进 content_tokens，
        // 而 content_tokens 是入库时就定死的全文索引列，事后再补就漏了索引。
        ImageTextStats imageText = recognizeImages(splitResult, drafts);
        List<MaterialChunk> entities = buildEntities(drafts, effectiveFileId, fileName, version,
                sliceStats, imageText);
        EmbeddingStats embeddingStats = embed(entities);

        // ---- 4. 写库 ----
        int inserted = insertInBatches(entities);

        if (version > 1) {
            UpdateWrapper<MaterialChunk> wrapper = new UpdateWrapper<>();
            wrapper.eq("file_id", effectiveFileId).lt("version", version).set("deleted", 1);
            materialChunkMapper.update(null, wrapper);
            // 旧版本图片一起下线
            UpdateWrapper<MaterialImage> imageWrapper = new UpdateWrapper<>();
            imageWrapper.eq("file_id", effectiveFileId).lt("version", version).set("deleted", 1);
            materialImageMapper.update(null, imageWrapper);
            log.info("旧版本已逻辑删除，fileId={} 保留版本 {}", effectiveFileId, version);
        }

        // ---- 5. 图片入库 ----
        int imageCount = saveImages(splitResult, drafts, effectiveFileId, version, imageText);

        // ---- 6. 源文档记录 ----
        writeMaterialFile(sourceFile, fileName, effectiveFileId, version,
                splitResult, drafts.size(), sourcePath);

        IngestResult result = new IngestResult();
        result.setFileId(effectiveFileId);
        result.setVersion(version);
        result.setFileName(fileName);
        result.setTotalChunks(drafts.size());
        result.setInsertedRows(inserted);
        result.setTotalChars(splitResult.getReport().getTotalChars());
        result.setEmbeddingStatus(embeddingStats.status);
        result.setDimension(embeddingStats.dimension);
        result.setSourcePath(sourcePath);
        result.setSlicedFiles(sliceStats.sliced);
        result.setSliceFailures(sliceStats.failed);
        result.setSliceBytes(sliceStats.totalBytes);
        result.setImageCount(imageCount);
        result.setCostMs(System.currentTimeMillis() - start);

        log.info("入库完成：fileId={} version={} 片段={} 裁片={} 失败={} 图片={} 向量化={} 耗时={}ms",
                effectiveFileId, version, inserted, sliceStats.sliced, sliceStats.failed,
                imageCount, embeddingStats.status, result.getCostMs());
        return result;
    }

    /**
     * 从输入流入库（兼容老接口）。
     *
     * <p>流读两遍不现实，先落到临时文件，再走文件版。临时文件在入库结束后删除。</p>
     *
     * @param in        docx 输入流
     * @param fileName  文件名
     * @param fileId    文件ID，可空
     * @param override  切分参数覆盖
     * @return 入库结果
     * @throws IOException 读取失败
     */
    public IngestResult ingest(InputStream in, String fileName, Long fileId, SplitProperties override)
            throws IOException {
        Path temp = Files.createTempFile("ingest-", ".docx");
        try {
            Files.copy(in, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return ingestFile(temp.toFile(), fileName, fileId, override);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException e) {
                log.warn("临时文件删除失败：{}", temp);
            }
        }
    }

    /**
     * 逐片裁文件。
     *
     * @param drafts     片段草稿
     * @param source     留档后的原文档
     * @param fileId     文件ID
     * @param version    版本号
     * @return 裁片统计，同时把结果挂在每个 draft 上供实体化使用
     */
    private SliceStats sliceAll(List<ChunkDraft> drafts, Path source, long fileId, int version) {
        SliceStats stats = new SliceStats();
        for (ChunkDraft draft : drafts) {
            if (!draft.isSliceable()) {
                stats.failed++;
                continue;
            }
            try {
                String path = sliceStorageService.saveSlice(source, fileId, version, draft.getChunkNo(),
                        draft.getElementStart(), draft.getElementEnd());
                if (path == null) {
                    stats.failed++;
                    continue;
                }
                long bytes = sliceStorageService.resolve(path).toFile().length();
                draft.setSlicePath(path);
                draft.setSliceBytes(bytes);
                stats.sliced++;
                stats.totalBytes += bytes;
            } catch (Exception e) {
                stats.failed++;
                log.warn("裁片失败 chunkNo={} 区间[{},{}]：{}", draft.getChunkNo(),
                        draft.getElementStart(), draft.getElementEnd(), e.getMessage());
            }
        }
        return stats;
    }

    /**
     * 草稿转实体，补齐 file_id、版本、分词、指纹、裁片路径等业务字段。
     *
     * @param drafts    片段草稿
     * @param fileId    文件ID
     * @param fileName  文件名
     * @param version   版本号
     * @param sliceStats 裁片统计
     * @param imageText 各片图片识别出来的文字（并进全文索引，正文不动）
     * @return 待入库实体
     */
    private List<MaterialChunk> buildEntities(List<ChunkDraft> drafts, long fileId,
                                              String fileName, int version, SliceStats sliceStats,
                                              ImageTextStats imageText) {
        List<MaterialChunk> entities = new ArrayList<>(drafts.size());
        for (ChunkDraft draft : drafts) {
            MaterialChunk entity = new MaterialChunk();
            entity.setFileId(fileId);
            entity.setFileName(fileName);
            entity.setChunkNo(draft.getChunkNo());
            entity.setHeadingPath(draft.getHeadingPath());
            entity.setHeadingTitle(draft.getHeadingTitle());
            entity.setHeadingLevel(draft.getHeadingLevel());
            entity.setContent(draft.getContent());
            // 二元组分词，给 SQL Server 全文索引使用。
            // 图片 OCR 出来的字、多模态的描述都并进来：身份证号、公章上的公司名、
            // "外墙脚手架搭设现场"这些正文里根本没有，只有落进 content_tokens 才能被
            // CONTAINS 检索到。content 本身保持干净，详情页展示的还是原文，
            // 不会突然冒出识别出来的碎片。
            String imagePart = imageText == null ? "" : imageText.textOf(draft.getChunkNo());
            entity.setContentTokens(TextTokenizer.toTokens(draft.getContent() + "\n" + imagePart));
            // 正文指纹，重传文档时可以做段落级增量比对
            entity.setContentHash(HashUtils.sha256Hex(draft.getContent()));
            entity.setCharCount(draft.getCharCount());
            entity.setElementStart(draft.getElementStart());
            entity.setElementEnd(draft.getElementEnd());
            entity.setSlicePath(draft.getSlicePath());
            entity.setSliceBytes(draft.getSliceBytes());
            entity.setImageCount(draft.getImageCount());
            entity.setSliceExact(draft.getSliceExact());
            entity.setIndexStatus(0);
            entity.setVersion(version);
            entity.setDeleted(0);
            entities.add(entity);
        }
        return entities;
    }

    /** 向量化结果 */
    private static class EmbeddingStats {

        private int status;

        private int dimension;
    }

    /**
     * 批量向量化。失败不阻断入库，只把状态标成 2 等补偿。
     */
    private EmbeddingStats embed(List<MaterialChunk> entities) {
        EmbeddingStats stats = new EmbeddingStats();
        if (!embeddingProperties.isEnabled()) {
            return stats;
        }
        try {
            List<String> texts = new ArrayList<>(entities.size());
            for (MaterialChunk entity : entities) {
                texts.add(toEmbedText(entity));
            }
            List<float[]> vectors = embeddingService.embedBatch(texts);
            for (int i = 0; i < entities.size(); i++) {
                MaterialChunk entity = entities.get(i);
                entity.setEmbedding(VectorUtils.toBytes(vectors.get(i)));
                entity.setEmbeddingDim(vectors.get(i).length);
                entity.setIndexStatus(1);
            }
            stats.status = 1;
            stats.dimension = embeddingService.dimension();
        } catch (Exception e) {
            log.warn("向量化失败，片段按待处理入库：{}", e.getMessage());
            for (MaterialChunk entity : entities) {
                entity.setIndexStatus(2);
            }
            stats.status = 2;
        }
        return stats;
    }

    /**
     * 图片识别：逐张跑 OCR + 多模态，并按片段归集。
     *
     * <p>同一张图可能同时落在相邻两片的区间里（元素级重叠），所以按图的唯一键缓存，
     * 只识别一次，两个片段共用结果。</p>
     *
     * <p>两件事的分工：OCR 把字读出来（身份证号、证书编号、条款原文，要精确匹配）；
     * 多模态判断这是什么图（公章、照片、流程图，OCR 完全无能为力）。
     * 两者产出的文字都并进片段的可检索文本，但落库时分开存，
     * 正文 {@code content} 始终保持干净。</p>
     *
     * @param splitResult 切分结果
     * @param drafts      片段草稿
     * @return 识别结果，含"每片文字""每图文字""每图描述"
     */
    private ImageTextStats recognizeImages(SplitResult splitResult, List<ChunkDraft> drafts) {
        ImageTextStats stats = new ImageTextStats();
        List<DocImage> images = splitResult.getImages();
        if (images == null || images.isEmpty()) {
            return stats;
        }
        int captionLimit = imageCaptionService.maxImagesPerFile();

        for (ChunkDraft draft : drafts) {
            if (!draft.isSliceable()) {
                continue;
            }
            StringBuilder text = new StringBuilder();
            for (DocImage image : images) {
                if (image.getBodyIndex() < draft.getElementStart()
                        || image.getBodyIndex() > draft.getElementEnd()) {
                    continue;
                }
                String key = image.getBodyIndex() + ":" + image.getMediaName();
                String ocr = stats.byImage.get(key);
                if (ocr == null) {
                    ocr = imageOcrService.recognize(image.getData(), image.getMediaName());
                    stats.byImage.put(key, ocr);
                    stats.total++;
                    if (!ocr.isEmpty()) {
                        stats.recognized++;
                    }
                    // 多模态按文件配额：大标书里几十张图全跑会把入库拖成十分钟级，
                    // 而其中大半是 logo、分隔线这种没有描述价值的装饰图
                    if (captionLimit <= 0 || stats.captionCalls < captionLimit) {
                        stats.captionCalls++;
                        ImageCaptionService.CaptionResult cap = imageCaptionService.describe(
                                image.getData(), image.getContentType(),
                                image.getWidth(), image.getHeight(), ocr);
                        stats.captionByImage.put(key, cap.getCaption());
                        stats.kindByImage.put(key, cap.getKind());
                        if (!cap.getCaption().isEmpty()) {
                            stats.captioned++;
                        }
                    }
                }
                if (!ocr.isEmpty()) {
                    text.append(ocr).append(' ');
                }
                String caption = stats.captionByImage.get(key);
                if (caption != null && !caption.isEmpty()) {
                    text.append(caption).append(' ');
                }
            }
            if (text.length() > 0) {
                stats.textByChunkNo.put(draft.getChunkNo(), text.toString().trim());
            }
        }

        log.info("图片识别完成：{} 张，OCR 出字 {} 张，生成描述 {} 张", stats.total, stats.recognized,
                stats.captioned);
        return stats;
    }

    /** 图片识别结果：按图、按片两种视角 */
    private static class ImageTextStats {

        /** 图唯一键（bodyIndex:mediaName）→ OCR 文本 */
        private final Map<String, String> byImage = new HashMap<>();

        /** 图唯一键 → 多模态描述 */
        private final Map<String, String> captionByImage = new HashMap<>();

        /** 图唯一键 → 图片类型（text/seal/photo/diagram/table/other/skip/unsupported） */
        private final Map<String, String> kindByImage = new HashMap<>();

        /** 片段号 → 该片所有图的 OCR + 描述文本（并进全文索引用） */
        private final Map<Integer, String> textByChunkNo = new HashMap<>();

        /** 图片总数 */
        private int total;

        /** 识别出文字的图片数 */
        private int recognized;

        /** 生成了描述的图片数 */
        private int captioned;

        /** 已占用多少多模态配额 */
        private int captionCalls;

        String textOf(Integer chunkNo) {
            String text = textByChunkNo.get(chunkNo);
            return text == null ? "" : text;
        }

        String ocrOf(DocImage image) {
            String text = byImage.get(image.getBodyIndex() + ":" + image.getMediaName());
            return text == null ? "" : text;
        }

        String captionOf(DocImage image) {
            String text = captionByImage.get(image.getBodyIndex() + ":" + image.getMediaName());
            return text == null ? "" : text;
        }

        String kindOf(DocImage image) {
            String kind = kindByImage.get(image.getBodyIndex() + ":" + image.getMediaName());
            return kind == null ? "" : kind;
        }
    }

    /**
     * 图片导出 + 入库。
     *
     * <p>归属规则：图片的 bodyIndex 落在某个片段的 [elementStart, elementEnd] 内，
     * 就算这个片段里的图。片段之间可能有元素级重叠，一张图出现在相邻两片里是正常的，
     * 两份文件都会带上它。</p>
     *
     * @param splitResult 切分结果（带图片）
     * @param drafts      片段草稿
     * @param fileId      文件ID
     * @param version     版本号
     * @return 写入的图片行数
     */
    private int saveImages(SplitResult splitResult, List<ChunkDraft> drafts, long fileId, int version,
                           ImageTextStats imageText) {
        List<DocImage> images = splitResult.getImages();
        if (images == null || images.isEmpty()) {
            return 0;
        }

        // 片段主键要回查：批量插入拿不到逐行主键
        Map<Integer, Long> chunkIdByNo = loadChunkIds(fileId, version);

        List<MaterialImage> rows = new ArrayList<>();
        for (ChunkDraft draft : drafts) {
            if (!draft.isSliceable()) {
                continue;
            }
            int seq = 0;
            for (DocImage image : images) {
                if (image.getBodyIndex() < draft.getElementStart()
                        || image.getBodyIndex() > draft.getElementEnd()) {
                    continue;
                }
                seq++;
                MaterialImage row = new MaterialImage();
                row.setChunkId(chunkIdByNo.get(draft.getChunkNo()));
                row.setFileId(fileId);
                row.setVersion(version);
                row.setChunkNo(draft.getChunkNo());
                row.setSeq(seq);
                row.setBodyIndex(image.getBodyIndex());
                row.setMediaName(image.getMediaName());
                row.setContentType(image.getContentType());
                row.setBytes(image.getBytes());
                row.setWidth(image.getWidth());
                row.setHeight(image.getHeight());
                row.setParagraphText(truncate(image.getParagraphText(), 2000));
                row.setNearbyText(truncate(buildNearbyText(draft, image), 2000));
                // 图里的字（身份证号、公章上的公司名），前面已经识别好了，这里直接取
                row.setOcrText(truncate(imageText == null ? "" : imageText.ocrOf(image), 2000));
                // 多模态的"这是什么图"描述，和 OCR 文本互补：公章没有字，只有它能说清公司名
                row.setCaption(truncate(imageText == null ? "" : imageText.captionOf(image), 500));
                row.setImageKind(imageText == null ? null : imageText.kindOf(image));
                row.setDeleted(0);

                // 图片落盘失败不影响记录，只是没有独立文件可预览
                try {
                    row.setImagePath(sliceStorageService.saveImage(image.getData(), fileId, version,
                            draft.getChunkNo(), seq, image.getExtension()));
                } catch (IOException e) {
                    log.warn("图片导出失败 chunkNo={} seq={}：{}", draft.getChunkNo(), seq, e.getMessage());
                }
                rows.add(row);
            }
        }

        int written = 0;
        for (int i = 0; i < rows.size(); i += IMAGE_BATCH_SIZE) {
            int end = Math.min(i + IMAGE_BATCH_SIZE, rows.size());
            written += materialImageMapper.batchInsert(rows.subList(i, end));
        }
        return written;
    }

    /**
     * 生成图片的上下文文字：图所在段落 + 前后各 200 字。
     *
     * <p>这是零成本的兜底：标书里图片很少孤零零存在，"如下图所示营业执照复印件"
     * 这类说明就在图附近，靠这段文字就能让图片被检索到，不必先花钱做 OCR。</p>
     */
    private String buildNearbyText(ChunkDraft draft, DocImage image) {
        String content = draft.getContent() == null ? "" : draft.getContent();
        String paragraph = image.getParagraphText();
        if (paragraph != null && !paragraph.isEmpty()) {
            int index = content.indexOf(paragraph);
            if (index >= 0) {
                int from = Math.max(0, index - NEARBY_RADIUS);
                int to = Math.min(content.length(), index + paragraph.length() + NEARBY_RADIUS);
                return content.substring(from, to);
            }
        }
        return content.length() <= NEARBY_RADIUS * 2 ? content : content.substring(0, NEARBY_RADIUS * 2);
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 按 (file_id, version) 回查片段主键 */
    private Map<Integer, Long> loadChunkIds(long fileId, int version) {
        Map<Integer, Long> map = new HashMap<>();
        List<MaterialChunk> rows = materialChunkMapper.selectIdsByVersion(fileId, version);
        for (MaterialChunk row : rows) {
            map.put(row.getChunkNo(), row.getId());
        }
        return map;
    }

    /** 写源文档记录 */
    private void writeMaterialFile(File sourceFile, String fileName, long fileId, int version,
                                   SplitResult splitResult, int chunkCount, String sourcePath) {
        MaterialFile file = new MaterialFile();
        file.setFileId(fileId);
        file.setFileName(fileName);
        file.setSourcePath(sourcePath);
        file.setFileSize(sourceFile.length());
        try {
            file.setFileHash(HashUtils.sha256Hex(sourceFile));
        } catch (IOException e) {
            log.warn("计算文件摘要失败：{}", fileName, e);
        }
        file.setBodyElements(splitResult.getBodyElementCount());
        file.setImageCount(splitResult.getImages() == null ? 0 : splitResult.getImages().size());
        file.setChunkCount(chunkCount);
        file.setVersion(version);
        file.setDeleted(0);
        materialFileMapper.insert(file);
    }

    /**
     * 拼向量化输入：标题路径 + 正文。
     *
     * <p>带上标题路径的原因：检索时用户经常直接报章节名（"水平方向施工安装工艺"），
     * 标题信息进入向量后，这类查询才能靠语义命中。</p>
     */
    private String toEmbedText(MaterialChunk entity) {
        String text = (entity.getHeadingPath() == null ? "" : entity.getHeadingPath())
                + "\n" + entity.getContent();
        return text.length() > MAX_EMBED_CHARS ? text.substring(0, MAX_EMBED_CHARS) : text;
    }

    /**
     * 分批插入。
     *
     * @param entities 实体列表
     * @return 实际插入行数
     */
    private int insertInBatches(List<MaterialChunk> entities) {
        int inserted = 0;
        for (int i = 0; i < entities.size(); i += BATCH_SIZE) {
            int end = Math.min(i + BATCH_SIZE, entities.size());
            inserted += materialChunkMapper.batchInsert(entities.subList(i, end));
        }
        return inserted;
    }

    /** 裁片统计 */
    private static class SliceStats {

        private int sliced;

        private int failed;

        private long totalBytes;
    }
}
