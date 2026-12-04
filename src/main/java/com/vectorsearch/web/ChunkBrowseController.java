package com.vectorsearch.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.vectorsearch.common.ApiResult;
import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.mapper.MaterialChunkMapper;
import com.vectorsearch.web.dto.ChunkPageResponse;
import com.vectorsearch.service.SectionService;
import com.vectorsearch.web.dto.ChunkRow;
import com.vectorsearch.web.dto.ChunkStats;
import com.vectorsearch.web.dto.FileSummary;
import com.vectorsearch.web.dto.SectionResponse;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 已入库片段浏览接口：分页列表、文件汇总、全局统计、单条详情。
 *
 * <p>这个页面是"落库之后到底存了什么"的验收窗口，也是后续检索联调时看数据的入口。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/chunk")
public class ChunkBrowseController {

    /** 单页最大条数，防止前端传个 10000 把库拉爆 */
    private static final int MAX_PAGE_SIZE = 200;

    private final MaterialChunkMapper materialChunkMapper;

    /** 整节展开服务：合并同节片段并去重叠 */
    private final SectionService sectionService;

    public ChunkBrowseController(MaterialChunkMapper materialChunkMapper,
                                 SectionService sectionService) {
        this.materialChunkMapper = materialChunkMapper;
        this.sectionService = sectionService;
    }

    /**
     * 分页查询片段。
     *
     * @param page     页码，从 1 开始
     * @param size     每页条数，最大 200
     * @param fileId   按文件过滤，可空
     * @param keyword  标题路径或正文包含的关键词，可空
     * @param status   向量化状态过滤：0 待处理 1 成功 2 失败，可空
     * @return 分页数据
     */
    @GetMapping("/page")
    public ApiResult<ChunkPageResponse> page(@RequestParam(value = "page", defaultValue = "1") long page,
                                             @RequestParam(value = "size", defaultValue = "20") long size,
                                             @RequestParam(value = "fileId", required = false) Long fileId,
                                             @RequestParam(value = "keyword", required = false) String keyword,
                                             @RequestParam(value = "status", required = false) Integer status) {
        long safePage = Math.max(1, page);
        long safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));

        LambdaQueryWrapper<MaterialChunk> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(fileId != null, MaterialChunk::getFileId, fileId);
        wrapper.eq(status != null, MaterialChunk::getIndexStatus, status);
        if (keyword != null && !keyword.trim().isEmpty()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(MaterialChunk::getHeadingPath, kw)
                    .or().like(MaterialChunk::getHeadingTitle, kw)
                    .or().like(MaterialChunk::getContent, kw));
        }
        wrapper.orderByDesc(MaterialChunk::getId);

        Page<MaterialChunk> result = materialChunkMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<ChunkRow> rows = new ArrayList<>(result.getRecords().size());
        for (MaterialChunk entity : result.getRecords()) {
            rows.add(ChunkRow.from(entity));
        }

        ChunkPageResponse response = new ChunkPageResponse();
        response.setTotal(result.getTotal());
        response.setPage(result.getCurrent());
        response.setSize(result.getSize());
        response.setPages(result.getPages());
        response.setRecords(rows);
        return ApiResult.ok(response);
    }

    /**
     * 单条片段详情（返回完整正文，不受列表截断影响）。
     *
     * @param id 主键
     * @return 片段详情
     */
    @GetMapping("/detail/{id}")
    public ApiResult<ChunkRow> detail(@PathVariable("id") Long id) {
        MaterialChunk entity = materialChunkMapper.selectById(id);
        if (entity == null) {
            return ApiResult.fail("片段不存在或已删除：" + id);
        }
        return ApiResult.ok(ChunkRow.from(entity));
    }

    /**
     * 整节展开：把被切成多片的同一节拼回完整正文（已去除切分重叠）。
     *
     * <p>检索结果按节归并后，每条候选代表一整节。用户挑中某一条想复制进标书时，
     * 调这个接口拿完整内容，不用自己去拼那几片。</p>
     *
     * @param chunkId 候选里的任一片段 id（同节任意一片都能定位到整节）
     * @return 整节正文、片数、去重前后的字数
     */
    @GetMapping("/section")
    public ApiResult<SectionResponse> section(
            @RequestParam("chunkId") Long chunkId) {
        SectionResponse response = sectionService.loadSection(chunkId);
        if (response == null) {
            return ApiResult.fail("片段不存在或已删除：" + chunkId);
        }
        return ApiResult.ok(response);
    }

    /**
     * 整章展开：按"文件 + 章节点路径"把这一章连同所有子节拼成完整正文。
     *
     * <p>和 /section 的差别：/section 只拼同一标题路径（一节），这里连子孙节点一起拼（一章）。
     * 大纲检索结果页的"查看整章"用的就是它。</p>
     *
     * @param fileId 文件ID
     * @param path   章节点完整路径，例如 "文件名 > 第五章 资格文件"
     * @return 整章正文、片数、去重前后的字数
     */
    @GetMapping("/section-by-path")
    public ApiResult<SectionResponse> sectionByPath(
            @RequestParam("fileId") Long fileId,
            @RequestParam("path") String path) {
        SectionResponse response = sectionService.loadByPrefix(fileId, path);
        if (response == null) {
            return ApiResult.fail("该路径下没有片段：" + path);
        }
        return ApiResult.ok(response);
    }

    /**
     * 全部文件的汇总列表。
     *
     * @return 文件汇总，按最后入库时间倒序
     */
    @GetMapping("/files")
    public ApiResult<List<FileSummary>> files() {
        return ApiResult.ok(materialChunkMapper.selectFileSummaries());
    }

    /**
     * 全局统计。
     *
     * @return 片段数、文件数、总字数、已向量化数
     */
    @GetMapping("/stats")
    public ApiResult<ChunkStats> stats() {
        return ApiResult.ok(materialChunkMapper.selectStats());
    }
}
