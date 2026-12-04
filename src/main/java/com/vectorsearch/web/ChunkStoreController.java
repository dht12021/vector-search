package com.vectorsearch.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vectorsearch.common.ApiResult;
import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.domain.entity.MaterialFile;
import com.vectorsearch.domain.entity.MaterialImage;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.mapper.MaterialFileMapper;
import com.vectorsearch.service.ChapterSliceService;
import com.vectorsearch.service.ChunkIngestService;
import com.vectorsearch.service.SliceStorageService;
import com.vectorsearch.split.ChunkSplitService;
import com.vectorsearch.split.DocxSliceService;
import com.vectorsearch.split.SplitProperties;
import com.vectorsearch.web.dto.IngestResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 片段入库接口：上传 docx，切分后写库，并把每个片段裁成独立 docx。
 *
 * <pre>
 * curl -X POST http://localhost:8892/api/chunk/ingest \
 *      -F "file=@D:/docs/售后服务方案.docx"
 * </pre>
 *
 * <p>不传 fileId 时服务端用毫秒时间戳生成；同一个 fileId 再次入库会版本 +1，
 * 并把旧版本逻辑删除，所以重传文件等价于"更新这一版"。</p>
 *
 * <p>切片取用有两条路，两条都支持：</p>
 * <ul>
 *   <li>{@code GET /api/chunk/slice/{chunkId}} —— 取入库时已经裁好的文件，最快；</li>
 *   <li>{@code GET /api/chunk/slice/{chunkId}/extract} —— 从原文档按区间现裁一份，
 *       用于老数据补片、或存盘文件丢失时兜底。</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/api/chunk")
public class ChunkStoreController {

    private final ChunkIngestService chunkIngestService;

    private final ChunkSplitService chunkSplitService;

    private final MaterialChunkMapper materialChunkMapper;

    private final MaterialFileMapper materialFileMapper;

    private final SliceStorageService sliceStorageService;

    private final ChapterSliceService chapterSliceService;

    private final com.vectorsearch.mapper.MaterialImageMapper materialImageMapper;

    public ChunkStoreController(ChunkIngestService chunkIngestService,
                                ChunkSplitService chunkSplitService,
                                MaterialChunkMapper materialChunkMapper,
                                MaterialFileMapper materialFileMapper,
                                SliceStorageService sliceStorageService,
                                ChapterSliceService chapterSliceService,
                                com.vectorsearch.mapper.MaterialImageMapper materialImageMapper) {
        this.chunkIngestService = chunkIngestService;
        this.chunkSplitService = chunkSplitService;
        this.materialChunkMapper = materialChunkMapper;
        this.materialFileMapper = materialFileMapper;
        this.sliceStorageService = sliceStorageService;
        this.chapterSliceService = chapterSliceService;
        this.materialImageMapper = materialImageMapper;
    }

    /**
     * 切分并入库。
     *
     * @param file         docx 文件
     * @param fileId       素材库文件ID，可空
     * @param minChars     最小片段字数，可空，用于临时调参
     * @param maxChars     最大片段字数，可空
     * @param overlapChars 重叠字数，可空
     * @return 入库结果
     */
    @PostMapping("/ingest")
    public ApiResult<IngestResult> ingest(@RequestParam("file") MultipartFile file,
                                          @RequestParam(value = "fileId", required = false) Long fileId,
                                          @RequestParam(value = "minChars", required = false) Integer minChars,
                                          @RequestParam(value = "maxChars", required = false) Integer maxChars,
                                          @RequestParam(value = "overlapChars", required = false) Integer overlapChars) {
        if (file == null || file.isEmpty()) {
            return ApiResult.fail("请上传 docx 文件");
        }
        String fileName = file.getOriginalFilename();
        if (fileName == null || !fileName.toLowerCase().endsWith(".docx")) {
            return ApiResult.fail("只支持 .docx；.doc 请先用 Word 另存为 docx");
        }

        // 调参可以临时覆盖，不入库进配置
        SplitProperties override = chunkSplitService.copyDefaultProperties();
        if (minChars != null && minChars > 0) {
            override.setMinChars(minChars);
        }
        if (maxChars != null && maxChars > 0) {
            override.setMaxChars(maxChars);
        }
        if (overlapChars != null && overlapChars >= 0) {
            override.setOverlapChars(overlapChars);
        }

        // 裁片段要反复打开原文档，必须落到本地文件；上传完就删
        Path temp = null;
        try {
            temp = Files.createTempFile("upload-", ".docx");
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            IngestResult result = chunkIngestService.ingestFile(temp.toFile(), fileName, fileId, override);
            return ApiResult.ok(result);
        } catch (IOException e) {
            log.error("读取 docx 失败：{}", fileName, e);
            return ApiResult.fail("文件读取失败：" + e.getMessage());
        } catch (Exception e) {
            log.error("入库失败：{}", fileName, e);
            return ApiResult.fail("入库失败：" + e.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    log.warn("临时文件删除失败：{}", temp);
                }
            }
        }
    }

    /**
     * 片段里有哪些图。
     *
     * <p>命中一个片段后，前端要先知道"这篇里有没有图、几张、多大"再决定怎么摆，
     * 所以这里只回清单不回图片本体，图片走 {@link #image(Long)} 单独取。</p>
     *
     * @param chunkId 片段主键
     * @return 图片清单，按片内顺序
     */
    @GetMapping("/images/{chunkId}")
    public ApiResult<List<Map<String, Object>>> listImages(@PathVariable("chunkId") Long chunkId) {
        List<MaterialImage> rows = materialImageMapper.selectList(
                new LambdaQueryWrapper<MaterialImage>()
                        .eq(MaterialImage::getChunkId, chunkId)
                        .eq(MaterialImage::getDeleted, 0)
                        .orderByAsc(MaterialImage::getSeq));
        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        for (MaterialImage row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("imageId", row.getId());
            item.put("seq", row.getSeq());
            item.put("mediaName", row.getMediaName());
            item.put("contentType", row.getContentType());
            item.put("width", row.getWidth());
            item.put("height", row.getHeight());
            item.put("bytes", row.getBytes());
            item.put("ocrText", row.getOcrText());
            item.put("caption", row.getCaption());
            item.put("imageKind", row.getImageKind());
            item.put("url", "/api/chunk/image/" + row.getId());
            list.add(item);
        }
        return ApiResult.ok(list);
    }

    /**
     * 取一张图的原始字节，前端可直接当预览图用。
     *
     * @param imageId 图片主键（来自 {@link #listImages(Long)}）
     * @return 图片流
     */
    @GetMapping("/image/{imageId}")
    public ResponseEntity<Resource> image(@PathVariable("imageId") Long imageId) {
        MaterialImage row = materialImageMapper.selectById(imageId);
        if (row == null || row.getImagePath() == null || row.getImagePath().isEmpty()) {
            return notFound("图片不存在");
        }
        Path path = sliceStorageService.resolve(row.getImagePath());
        if (path == null || !Files.exists(path)) {
            return notFound("图片文件已丢失");
        }
        String type = row.getContentType();
        if (type == null || type.isEmpty()) {
            type = "image/png";
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(type))
                .body(new FileSystemResource(path));
    }

    /**
     * 下载片段文件。
     *
     * <p>两种粒度，默认给单片：</p>
     * <ul>
     *   <li>{@code scope=chunk}（默认）—— 只给命中那一片，文件名用它自己的小节标题。
     *       标书大纲最细就到大纲条目的"目"这一级（"（2）货物包装与运输保障"），
     *       条目要什么就给什么，多给的部分用户还得自己删；</li>
     *   <li>{@code scope=chapter} —— 向上合并成整章，用于"看看这整章是怎么写的"。</li>
     * </ul>
     *
     * <p>整章是每次现裁的：一个文件有十几层章节，预先给每一层都裁一份会白占几十倍空间，
     * 而现裁一次只要十几毫秒。</p>
     *
     * @param chunkId 片段主键
     * @param scope   交付粒度，chunk / chapter
     * @return docx 文件流
     */
    @GetMapping("/slice/{chunkId}")
    public ResponseEntity<Resource> downloadSlice(@PathVariable("chunkId") Long chunkId,
                                                  @RequestParam(value = "scope", required = false,
                                                          defaultValue = "chunk") String scope) {
        MaterialChunk chunk = materialChunkMapper.selectSliceMeta(chunkId);
        if (chunk == null) {
            return notFound("片段不存在");
        }

        if ("chapter".equalsIgnoreCase(scope)) {
            return extractChapter(chunk);
        }

        if (chunk.getSlicePath() == null || chunk.getSlicePath().isEmpty()) {
            return notFound("该片段入库时没有裁出文件（可能是超长段落的一部分），请改用 scope=chapter 或 /extract 接口");
        }
        Path path = sliceStorageService.resolve(chunk.getSlicePath());
        if (path == null || !Files.exists(path)) {
            return notFound("片段文件已丢失，请改用 scope=chapter 或 /extract 接口从原文档现裁");
        }
        return docxResponse(path, fileNameOf(chunk));
    }

    /**
     * 整章现裁。
     *
     * @param anchor 命中的片段
     * @return docx 文件流
     */
    private ResponseEntity<Resource> extractChapter(MaterialChunk anchor) {
        ChapterSliceService.ChapterPlan plan = chapterSliceService.plan(anchor);
        if (!plan.isSliceable()) {
            return notFound("该片段没有元素区间记录，无法从原文裁取（老数据需重新入库）");
        }
        Path source = resolveSource(anchor.getFileId());
        if (source == null) {
            return notFound("没有找到原文档留档，无法裁取");
        }

        Path temp = null;
        try {
            temp = Files.createTempFile("chapter-", ".docx");
            DocxSliceService.slice(source.toFile(), plan.getElementStart(), plan.getElementEnd(),
                    temp.toFile());
            return docxResponse(temp, chapterFileName(anchor, plan.getChunkCount()));
        } catch (Exception e) {
            log.error("整章裁片失败 chunkId={} 区间[{},{}]", anchor.getId(),
                    plan.getElementStart(), plan.getElementEnd(), e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /** 找原文档留档路径 */
    private Path resolveSource(Long fileId) {
        MaterialFile file = materialFileMapper.selectLatest(fileId);
        if (file == null || file.getSourcePath() == null) {
            return null;
        }
        Path source = sliceStorageService.resolve(file.getSourcePath());
        return source != null && Files.exists(source) ? source : null;
    }

    /** 整章文件名：文件短名_章名_合并N片 */
    private String chapterFileName(MaterialChunk chunk, int chunkCount) {
        String name = chunk.getFileName() == null ? "章节" : chunk.getFileName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        if (name.length() > 14) {
            name = name.substring(0, 14);
        }
        String title = cleanTitle(chunk.getHeadingTitle());
        return name + "_" + (title.isEmpty() ? "章节" : title) + "_合并" + chunkCount + "片";
    }

    /**
     * 从原文档按区间现裁一份（兜底方式）。
     *
     * <p>不依赖入库时存的 slicePath，每次现裁，适合老数据补片或文件被清理后恢复。</p>
     *
     * @param chunkId 片段主键
     * @return docx 文件流
     */
    @GetMapping("/slice/{chunkId}/extract")
    public ResponseEntity<Resource> extractSlice(@PathVariable("chunkId") Long chunkId) {
        MaterialChunk chunk = materialChunkMapper.selectSliceMeta(chunkId);
        if (chunk == null) {
            return notFound("片段不存在");
        }
        if (chunk.getElementStart() == null || chunk.getElementEnd() == null
                || chunk.getElementStart() < 0 || chunk.getElementEnd() < chunk.getElementStart()) {
            return notFound("该片段没有元素区间记录，无法从原文裁取（老数据需重新入库）");
        }

        MaterialFile file = materialFileMapper.selectLatest(chunk.getFileId());
        if (file == null || file.getSourcePath() == null) {
            return notFound("没有找到原文档留档，无法裁取");
        }
        Path source = sliceStorageService.resolve(file.getSourcePath());
        if (source == null || !Files.exists(source)) {
            return notFound("原文档留档已丢失：" + file.getSourcePath());
        }

        Path temp = null;
        try {
            temp = Files.createTempFile("slice-", ".docx");
            DocxSliceService.slice(source.toFile(), chunk.getElementStart(), chunk.getElementEnd(),
                    temp.toFile());
            return docxResponse(temp, fileNameOf(chunk));
        } catch (Exception e) {
            log.error("按区间裁片失败 chunkId={}", chunkId, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /** 统一拼 docx 下载响应 */
    private ResponseEntity<Resource> docxResponse(Path path, String baseName) {
          String fileName = baseName + ".docx";
          // filename* 规范：使用 UTF-8 百分号编码，Spring UriUtils 正好适配
          String encoded = UriUtils.encode(fileName, StandardCharsets.UTF_8);

          HttpHeaders headers = new HttpHeaders();
          headers.add(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded);

          return ResponseEntity.ok()
                  .headers(headers)
                  .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                  .body(new FileSystemResource(path));
    }

      private ResponseEntity<Resource> notFound(String message) {
            HttpHeaders headers = new HttpHeaders();
            String encodedMsg = UriUtils.encode(message, StandardCharsets.UTF_8);
            headers.add("X-Error-Message", encodedMsg);
            return ResponseEntity.status(404).headers(headers).build();
      }

    /**
     * 单片文件名：文件短名_末级标题。
     *
     * <p>必须用末级标题，不能用父级标题。原先把"（三）供货方案"写成文件名、正文却只有
     * "（1）供货流程规划"六行，用户第一反应就是"少内容"——其实没少，是标题承诺得太大。
     * 名字叫"（2）货物包装与运输保障"的文件，打开就只有这一段，反而符合预期。</p>
     *
     * @param chunk 片段
     * @return 文件名（不含扩展名）
     */
    private String fileNameOf(MaterialChunk chunk) {
        String name = chunk.getFileName() == null ? "片段" : chunk.getFileName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        if (name.length() > 14) {
            name = name.substring(0, 14);
        }
        String title = cleanTitle(chunk.getHeadingTitle());
        if (title.isEmpty()) {
            return name + "_第" + chunk.getChunkNo() + "片";
        }
        return name + "_" + title;
    }

    /** 去掉文件名里不能用的字符，并截断 */
    private String cleanTitle(String title) {
        if (title == null || title.trim().isEmpty()) {
            return "";
        }
        String cleaned = title.trim().replaceAll("[\\\\/:*?\"<>|]", " ")
                .replaceAll("\\s+", " ").trim();
        return cleaned.length() > 30 ? cleaned.substring(0, 30) : cleaned;
    }
}
