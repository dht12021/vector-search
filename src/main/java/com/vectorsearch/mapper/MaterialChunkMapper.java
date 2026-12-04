package com.vectorsearch.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.vectorsearch.domain.entity.MaterialChunk;
import com.vectorsearch.web.dto.ChunkStats;
import com.vectorsearch.web.dto.FileSummary;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 文档片段 Mapper。
 *
 * <p>继承 BaseMapper 已具备单表 CRUD 与分页能力，这里只补批量插入等自定义 SQL。</p>
 */
@Mapper
public interface MaterialChunkMapper extends BaseMapper<MaterialChunk> {

    /**
     * 批量插入片段。
     *
     * <p>注意 SQL Server 单条语句的参数上限是 2100 个，本语句共 15 个参数/行，
     * 因此调用方必须保证 list 长度 ≤ 140，推荐按 100 条一批传入。</p>
     *
     * @param list 片段列表
     * @return 影响行数
     */
    int batchInsert(@Param("list") List<MaterialChunk> list);

    /**
     * 查某个文件当前的最大版本号，用于重传时递增版本。
     *
     * @param fileId 文件ID
     * @return 最大版本号，没有记录时返回 0
     */
    @Select("SELECT ISNULL(MAX(version), 0) FROM material_chunk WHERE file_id = #{fileId} AND deleted = 0")
    int selectMaxVersion(@Param("fileId") Long fileId);

    /**
     * 全局统计：总片段数、涉及文件数、总字数、已向量化片段数。
     *
     * @return 统计结果
     */
    @Select("SELECT COUNT(1) AS chunk_count, COUNT(DISTINCT file_id) AS file_count, "
            + "ISNULL(SUM(char_count), 0) AS total_chars, "
            + "ISNULL(SUM(CASE WHEN index_status = 1 THEN 1 ELSE 0 END), 0) AS vector_count "
            + "FROM material_chunk WHERE deleted = 0")
    ChunkStats selectStats();

    /**
     * 每个文件一行汇总，用于浏览页左侧的文件下拉与文件卡片。
     *
     * @return 文件汇总列表，按最后入库时间倒序
     */
    @Select("SELECT file_id, MAX(file_name) AS file_name, COUNT(1) AS chunk_count, "
            + "ISNULL(SUM(char_count), 0) AS total_chars, MAX(version) AS version, "
            + "MAX(create_time) AS create_time "
            + "FROM material_chunk WHERE deleted = 0 "
            + "GROUP BY file_id ORDER BY MAX(create_time) DESC")
    List<FileSummary> selectFileSummaries();

    /**
     * 【召回一·结构路】按标题路径 / 末级标题包含关键词召回。
     *
     * <p>标题是标书里最强的信号：用户报章节名时，这条路几乎必中。
     * 按标题长度升序，短标题通常更精确（"安装工艺" 优于 "夜间施工安装工艺及注意事项"）。</p>
     *
     * @param keyword 关键词
     * @param limit   最多返回条数
     * @return 按精确度排序的片段 id
     */
    @Select("SELECT TOP (#{limit}) id FROM material_chunk "
            + "WHERE deleted = 0 AND (heading_title LIKE N'%' + #{keyword} + N'%' "
            + "OR heading_path LIKE N'%' + #{keyword} + N'%') "
            + "ORDER BY LEN(heading_title) ASC")
    List<Long> selectIdsByHeading(@Param("keyword") String keyword, @Param("limit") int limit);

    /**
     * 【召回一·结构路兜底】整句匹配不到时，用分词结果做 OR 匹配。
     *
     * <p>用户说"水平方向施工安装工艺"，库里可能只有"水平方向施工工艺"或"安装工艺"，
     * 整句子串匹配就废了；拆成词后只要命中部分词即可，再按标题长度排序，
     * 短标题通常就是用户想要的那一节。</p>
     *
     * @param tokens 分词结果，建议 2~4 个
     * @param limit  最多返回条数
     * @return 片段 id
     */
    List<Long> selectIdsByHeadingTokens(@Param("tokens") List<String> tokens, @Param("limit") int limit);

    /**
     * 【召回二·全文路】走全文索引 CONTAINSTABLE，按 RANK 倒序。
     *
     * <p>条件字符串由 RetrievalService 用二元组分词拼好，形如 {@code "安装" AND "装工" AND "工艺"}。
     * 注意全文索引是 CHANGE_TRACKING AUTO 异步填充，刚入库的片段可能要等几秒才可见。</p>
     *
     * @param contains 全文检索条件
     * @param limit    最多返回条数
     * @return 按全文相关度排序的片段 id
     */
    @Select("SELECT TOP (#{limit}) c.id "
            + "FROM CONTAINSTABLE(material_chunk, content_tokens, #{contains}) k "
            + "JOIN material_chunk c ON c.id = k.[KEY] "
            + "WHERE c.deleted = 0 "
            + "ORDER BY k.[RANK] DESC")
    List<Long> selectIdsByFulltext(@Param("contains") String contains, @Param("limit") int limit);

    /**
     * 【召回二·全文路·带正文候选】取候选片段并带回标题与正文，供应用侧按"命中词覆盖率"二次排序。
     *
     * <p>为什么不能只信 RANK：RANK 本质是词频权重，query 拆成二元组后会出现"验收""收要""要求"
     * 这类宽条件，一个高频词（如"要求"）就能把 200 条候选灌满，真正同时命中多个词的片段反而
     * 挤不进来。实测单跑全文路 Recall@5 只有 25%，根因就在这里。</p>
     *
     * <p>正文用 LEFT(...,800) 截断，200 条 × 800 字约 160KB，内存里做 indexOf 足够快（&lt;20ms）。</p>
     *
     * @param contains 全文检索条件（OR 拼接的二元组）
     * @param limit    最多取多少条候选
     * @return 含 id / headingPath / headingTitle / content 的实体列表
     */
    @Select("SELECT TOP (#{limit}) c.id AS id, c.heading_path AS headingPath, "
            + "c.heading_title AS headingTitle, LEFT(c.content, 800) AS content "
            + "FROM CONTAINSTABLE(material_chunk, content_tokens, #{contains}) k "
            + "JOIN material_chunk c ON c.id = k.[KEY] "
            + "WHERE c.deleted = 0 "
            + "ORDER BY k.[RANK] DESC")
    List<MaterialChunk> selectFulltextCandidates(@Param("contains") String contains, @Param("limit") int limit);

    /**
     * 入库后回查本次写入的片段主键。
     *
     * <p>SQL Server 的多行 INSERT 拿不到逐行主键，图片表要绑片段ID，只能插完再查一次。</p>
     *
     * @param fileId  文件ID
     * @param version 版本号
     * @return 只含 id 与 chunkNo 的实体列表
     */
    default List<MaterialChunk> selectIdsByVersion(Long fileId, Integer version) {
        // 纯等值条件，交给 Lambda 条件构造器，换库时不用改 SQL
        return selectList(Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getChunkNo)
                .eq(MaterialChunk::getFileId, fileId)
                .eq(MaterialChunk::getVersion, version));
    }

    /**
     * 按主键查单个片段（含裁片路径与区间），用于下载和按位置抽片段。
     *
     * @param id 片段主键
     * @return 片段实体，不存在返回 null
     */
    default MaterialChunk selectSliceMeta(Long id) {
        return selectOne(Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getFileId, MaterialChunk::getFileName,
                        MaterialChunk::getChunkNo, MaterialChunk::getHeadingPath, MaterialChunk::getHeadingTitle,
                        MaterialChunk::getHeadingLevel, MaterialChunk::getContent, MaterialChunk::getCharCount,
                        MaterialChunk::getElementStart, MaterialChunk::getElementEnd, MaterialChunk::getSlicePath,
                        MaterialChunk::getSliceBytes, MaterialChunk::getImageCount, MaterialChunk::getSliceExact,
                        MaterialChunk::getVersion)
                .eq(MaterialChunk::getId, id));
    }

    /**
     * 【整章交付】查出某个标题前缀下的全部片段，含它自己的全部子孙。
     *
     * <p>用 "等于" 或 "以 '前缀 > ' 开头" 两个条件，而不是简单 LIKE '前缀%'：
     * 后者会把 "A > BC" 误判成 "A > B" 的子孙。</p>
     *
     * <p>两个条件是"或"关系，必须用 {@code and(w -> ...)} 包一层：
     * 逻辑删除条件由 MP 自动加在最前面，不包的话会变成
     * {@code deleted = 0 AND A OR B}，把已删片段也捞出来。</p>
     *
     * @param fileId 文件ID
     * @param prefix 标题前缀，如 "7 简单测试文档 > （三）供货方案"
     * @return 按 chunk_no 升序的片段，只带定位与字数
     */
    default List<MaterialChunk> selectByHeadingPrefix(Long fileId, String prefix) {
        return selectList(Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getChunkNo, MaterialChunk::getHeadingPath,
                        MaterialChunk::getCharCount, MaterialChunk::getElementStart, MaterialChunk::getElementEnd)
                .eq(MaterialChunk::getFileId, fileId)
                .and(w -> w.eq(MaterialChunk::getHeadingPath, prefix)
                        .or().likeRight(MaterialChunk::getHeadingPath, prefix + " > "))
                .orderByAsc(MaterialChunk::getChunkNo));
    }

    /**
     * 【候选归并】按标题路径批量查出同节的全部片段。
     *
     * <p>检索结果里 Top5 常被同一份文档、同一个父章节的相邻片段占满，
     * 用户实际只有一个选项。归并后同一节只占一个候选位，这里把同节片段
     * 一起查回来，用于告诉前端"这一节有多长、由几片组成、点开能看完整正文"。</p>
     *
     * @param paths 标题路径列表（去重后，通常不超过 topK 个）
     * @return 只含 id、fileId、headingPath、charCount 的实体列表
     */
    default List<MaterialChunk> selectByHeadingPaths(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        return selectList(Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getFileId, MaterialChunk::getHeadingPath,
                        MaterialChunk::getCharCount)
                .in(MaterialChunk::getHeadingPath, paths));
    }

    /**
     * 【整节展开】按 (文件, 标题路径) 查出这一节的全部片段，按 chunk_no 升序。
     *
     * <p>片段入库时是"标题路径 + chunk_no"定位的，所以同一 path 的片段
     * 天然就是原始顺序，拼回去不需要额外排序依据。</p>
     *
     * @param fileId      文件ID
     * @param headingPath 标题路径
     * @return 这一节的所有片段
     */
    default List<MaterialChunk> selectSection(Long fileId, String headingPath) {
        return selectList(Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getFileId, MaterialChunk::getChunkNo,
                        MaterialChunk::getHeadingPath, MaterialChunk::getHeadingTitle,
                        MaterialChunk::getContent, MaterialChunk::getCharCount)
                .eq(MaterialChunk::getFileId, fileId)
                .eq(MaterialChunk::getHeadingPath, headingPath)
                .orderByAsc(MaterialChunk::getChunkNo));
    }

    /**
     * 【整章定位】按标题段做包含查询，找这个章节点落在哪些文件、哪条路径上。
     *
     * <p>只取定位需要的几列，正文不拉。折在这里的原因是：大纲往往只写"第五章"，
     * 而库里的完整路径是"文件名 > 脏根节点 > 第五章 资格文件"，
     * 得先靠这条查询反查出完整前缀，才能用 {@link #selectByHeadingPrefix} 取全子树。</p>
     *
     * @param pattern 标题段，如 "第五章"
     * @param limit   最多返回多少条
     * @return 按文件、片段顺序排列的定位行
     */
    default List<MaterialChunk> selectByHeadingPathLike(String pattern, int limit) {
        Page<MaterialChunk> page = new Page<>(1, limit, false);
        return selectPage(page, Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getFileId, MaterialChunk::getFileName,
                        MaterialChunk::getChunkNo, MaterialChunk::getHeadingPath,
                        MaterialChunk::getHeadingTitle, MaterialChunk::getCharCount)
                .like(MaterialChunk::getHeadingPath, pattern)
                .orderByAsc(MaterialChunk::getFileId)
                .orderByAsc(MaterialChunk::getChunkNo)).getRecords();
    }

    /**
     * 【召回三·向量路】取出已向量化的片段的 id 与向量，在应用侧算余弦。
     *
     * <p>SQL Server 没有向量函数，只能先取出来算；片段量在万级以内这样最省事。
     * 只取 id 和 embedding 两列，避免把正文也拉进内存。</p>
     *
     * @param limit 最多取多少条
     * @return 只含 id 与 embedding 的实体列表
     */
    default List<MaterialChunk> selectVectors(int limit) {
        // 第三个参数 false = 不查总数，这里只要前 N 条候选，COUNT 一趟纯属浪费
        Page<MaterialChunk> page = new Page<>(1, limit, false);
        return selectPage(page, Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getEmbedding, MaterialChunk::getEmbeddingDim)
                .eq(MaterialChunk::getIndexStatus, 1)
                .isNotNull(MaterialChunk::getEmbedding)
                .orderByAsc(MaterialChunk::getId)).getRecords();
    }

    /**
     * 【补偿任务】取出还没成功向量化的片段。
     *
     * <p>条件用 index_status &lt;&gt; 1 而不是 = 0：失败（2）的片段也要重试，
     * embedding 为 NULL 的老数据同样纳入。</p>
     *
     * @param limit 单批最多取多少条
     * @return 只含 id、标题路径、正文的实体列表
     */
    default List<MaterialChunk> selectPendingEmbedding(int limit) {
        Page<MaterialChunk> page = new Page<>(1, limit, false);
        return selectPage(page, Wrappers.<MaterialChunk>lambdaQuery()
                .select(MaterialChunk::getId, MaterialChunk::getHeadingPath,
                        MaterialChunk::getHeadingTitle, MaterialChunk::getContent)
                .and(w -> w.ne(MaterialChunk::getIndexStatus, 1)
                        .or().isNull(MaterialChunk::getEmbedding))
                .orderByAsc(MaterialChunk::getId)).getRecords();
    }

    /**
     * 【标题路·第二层】末级标题里包含<b>全部</b>分词。
     *
     * <p>比 OR 严格、比整句宽松：用户说"质量目标分解"，库里写的是"质量管理目标分解"，
     * 整句对不上但三个词全在，这一层就能捞出来，且不会被只含"质量"的片段稀释。</p>
     *
     * @param tokens 分词（最多 4 个）
     * @param limit  最多返回多少条
     * @return 按标题长度升序的片段 id
     */
    List<Long> selectIdsByHeadingTitleAll(@Param("tokens") List<String> tokens, @Param("limit") int limit);

    /**
     * 【数据大板】总量指标。
     *
     * @return 片段数、文件数、总字数、平均字数、最长/最短片段
     */
    @Select("SELECT COUNT(1) AS chunk_count, COUNT(DISTINCT file_id) AS file_count, "
            + "ISNULL(SUM(char_count), 0) AS total_chars, ISNULL(AVG(CAST(char_count AS DECIMAL(18,2))), 0) AS avg_chars, "
            + "ISNULL(MAX(char_count), 0) AS max_chars, ISNULL(MIN(char_count), 0) AS min_chars, "
            + "COUNT(DISTINCT heading_path) AS heading_count "
            + "FROM material_chunk WHERE deleted = 0")
    com.vectorsearch.web.dto.DashboardData.Overview selectDashboardOverview();

    /**
     * 【数据大板】向量化状态与占用。
     *
     * @return 成功/待处理/失败条数、维度、向量总字节
     */
    @Select("SELECT "
            + "ISNULL(SUM(CASE WHEN index_status = 1 THEN 1 ELSE 0 END), 0) AS done, "
            + "ISNULL(SUM(CASE WHEN index_status = 0 THEN 1 ELSE 0 END), 0) AS pending, "
            + "ISNULL(SUM(CASE WHEN index_status = 2 THEN 1 ELSE 0 END), 0) AS failed, "
            + "ISNULL(MAX(embedding_dim), 0) AS dimension, "
            + "ISNULL(SUM(DATALENGTH(embedding)), 0) AS embedding_bytes "
            + "FROM material_chunk WHERE deleted = 0")
    com.vectorsearch.web.dto.DashboardData.VectorInfo selectDashboardVector();

    /**
     * 【数据大板】字数分布直方图，按固定区间分桶。
     *
     * @return 6 个区间的片段数
     */
    @Select("SELECT "
            + "ISNULL(SUM(CASE WHEN char_count < 200 THEN 1 ELSE 0 END), 0) AS b0, "
            + "ISNULL(SUM(CASE WHEN char_count >= 200 AND char_count < 400 THEN 1 ELSE 0 END), 0) AS b1, "
            + "ISNULL(SUM(CASE WHEN char_count >= 400 AND char_count < 600 THEN 1 ELSE 0 END), 0) AS b2, "
            + "ISNULL(SUM(CASE WHEN char_count >= 600 AND char_count < 800 THEN 1 ELSE 0 END), 0) AS b3, "
            + "ISNULL(SUM(CASE WHEN char_count >= 800 AND char_count < 1000 THEN 1 ELSE 0 END), 0) AS b4, "
            + "ISNULL(SUM(CASE WHEN char_count >= 1000 THEN 1 ELSE 0 END), 0) AS b5 "
            + "FROM material_chunk WHERE deleted = 0")
    com.vectorsearch.web.dto.DashboardData.BucketCounts selectDashboardBuckets();

    /**
     * 【数据大板】按文件维度汇总，带向量化覆盖数。
     *
     * @return 每个文件一行
     */
    @Select("SELECT file_id, MAX(file_name) AS file_name, COUNT(1) AS chunk_count, "
            + "ISNULL(SUM(char_count), 0) AS total_chars, "
            + "ISNULL(AVG(CAST(char_count AS DECIMAL(18,2))), 0) AS avg_chars, "
            + "MAX(char_count) AS max_chars, "
            + "ISNULL(SUM(CASE WHEN index_status = 1 THEN 1 ELSE 0 END), 0) AS vector_count, "
            + "MAX(version) AS version, MAX(create_time) AS create_time "
            + "FROM material_chunk WHERE deleted = 0 "
            + "GROUP BY file_id ORDER BY MAX(create_time) DESC, file_id DESC")
    List<com.vectorsearch.web.dto.DashboardData.FileItem> selectDashboardFiles();

    /**
     * 【数据大板】被逻辑删除的历史版本数。
     *
     * @return 历史版本条数
     */
    @Select("SELECT COUNT(1) FROM material_chunk WHERE deleted = 1")
    long countDeletedHistory();

    /**
     * 【数据大板】图片资产总览。
     *
     * <p>只统计 deleted=0 的图。OCR / caption 的"有没有值"都用 LEN 判，
     * 因为入库时失败是写空串而不是 NULL，两种都要兼容。</p>
     *
     * @return 图片总数、覆盖片段数、OCR数、caption数、字节总量
     */
    @Select("SELECT COUNT(1) AS total, "
            + "COUNT(DISTINCT chunk_id) AS chunk_covered, "
            + "ISNULL(SUM(CASE WHEN LEN(ISNULL(ocr_text, '')) > 0 THEN 1 ELSE 0 END), 0) AS ocr_done, "
            + "ISNULL(SUM(CASE WHEN LEN(ISNULL(caption, '')) > 0 THEN 1 ELSE 0 END), 0) AS caption_done, "
            + "ISNULL(SUM(CASE WHEN LEN(ISNULL(ocr_text, '')) = 0 AND LEN(ISNULL(caption, '')) = 0 "
            + "THEN 1 ELSE 0 END), 0) AS empty_count, "
            + "ISNULL(SUM(bytes), 0) AS total_bytes "
            + "FROM material_image WHERE deleted = 0")
    com.vectorsearch.web.dto.DashboardData.ImageInfo selectDashboardImages();

    /**
     * 【数据大板】图片类型分布（按 image_kind 分组）。
     *
     * @return 每类一行，kind 为空的归到 other
     */
    @Select("SELECT CASE WHEN image_kind IS NULL OR LTRIM(RTRIM(image_kind)) = '' "
            + "THEN 'other' ELSE image_kind END AS kind, COUNT(1) AS cnt "
            + "FROM material_image WHERE deleted = 0 "
            + "GROUP BY CASE WHEN image_kind IS NULL OR LTRIM(RTRIM(image_kind)) = '' "
            + "THEN 'other' ELSE image_kind END "
            + "ORDER BY COUNT(1) DESC")
    List<com.vectorsearch.web.dto.DashboardData.ImageKindRow> selectDashboardImageKinds();

    /**
     * 【数据大板】每个文件的图片数，供 Service 回填到文件明细。
     *
     * @return 每个文件一行
     */
    @Select("SELECT file_id, COUNT(1) AS image_count FROM material_image "
            + "WHERE deleted = 0 GROUP BY file_id")
    List<com.vectorsearch.web.dto.DashboardData.ImageFileCount> selectDashboardImageCounts();

    /**
     * 【补偿任务】待向量化条数，只用于进度展示，不做实际处理。
     *
     * @return 待处理（含失败）条数
     */
    default long countPendingEmbedding() {
        // 条件是"或"关系，同样要包一层 and，否则会与自动补的 deleted = 0 混在一起
        Long count = selectCount(Wrappers.<MaterialChunk>lambdaQuery()
                .and(w -> w.ne(MaterialChunk::getIndexStatus, 1)
                        .or().isNull(MaterialChunk::getEmbedding)));
        return count == null ? 0L : count;
    }

    /**
     * 【评估集草稿】挑一批适合做题目的片段。
     *
     * <p>选片规则：末级标题 4~30 字（太短没区分度、太长不像用户会问的），
     * 正文 100~1200 字（切得太碎的片段当答案是噪声），按标题路径长度升序，
     * 这样出来的题目偏向"章节名直查"型，是最容易标注的一类。</p>
     *
     * @param limit 最多取多少条
     * @return 只含 id、末级标题、标题路径、字数的实体列表
     */
    @Select("SELECT TOP (#{limit}) id, heading_title, heading_path, char_count FROM material_chunk "
            + "WHERE deleted = 0 AND index_status = 1 AND char_count >= 100 AND char_count <= 1200 "
            + "AND LEN(heading_title) BETWEEN 4 AND 30 "
            + "AND heading_title NOT LIKE N'%目录%' AND heading_title NOT LIKE N'%附件%' "
            + "ORDER BY LEN(heading_path) ASC, id ASC")
    List<MaterialChunk> selectDraftSamples(@Param("limit") int limit);

    /**
     * 【草稿评估集·按标题分组】取出全部候选片段（只有两列），供 Java 侧按末级标题聚合成一道题。
     *
     * <p>为什么不能直接用 {@link #selectDraftSamples}：库内 1267 个片段只对应 1090 个标题，
     * 同一末级标题（"验收要求""施工计划""项目管理制度"）会在不同父章节下重复出现。
     * 若一个片段出一道题，就会出现"同一个 query 三道题、三个不同的正确答案"，
     * 而 Top5 不可能同时装下三处同名章节 —— 指标会被这种结构噪声永久锁住。</p>
     *
     * <p>正确做法：一个标题一道题，goldIds 收纳该标题下的全部片段，命中任意一处都算对。</p>
     *
     * @return 只含 id 与末级标题的实体列表
     */
    @Select("SELECT id, heading_title FROM material_chunk "
            + "WHERE deleted = 0 AND index_status = 1 AND char_count >= 100 AND char_count <= 1200 "
            + "AND LEN(heading_title) BETWEEN 4 AND 30 "
            + "AND heading_title NOT LIKE N'%目录%' AND heading_title NOT LIKE N'%附件%' "
            + "ORDER BY LEN(heading_title) ASC, id ASC")
    List<MaterialChunk> selectDraftGroups();

    /**
     * 【补偿任务】批量写回向量。
     *
     * <p>SQL Server 没有合适的批量 UPDATE 语法，这里用分号拼接的多条 UPDATE，
     * 一次网络往返搞定一整批（每批 20 条和 embedding 接口的批次上限对齐）。</p>
     *
     * @param list 已带 id、embedding、embeddingDim、indexStatus 的实体
     * @return 受影响行数
     */
    int updateEmbeddings(@Param("list") List<MaterialChunk> list);
}