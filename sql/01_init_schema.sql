/* ==========================================================================
   01_init_schema.sql
   素材库向量检索 —— 完整建库脚本（SQL Server 2016 及以上）

   --------------------------------------------------------------------------
   包含内容
     1. material_chunk  文档片段表（检索与裁片的基本单元）
     2. material_file   源文档留档表（裁片、整章现裁都要回读它）
     3. material_image  片段图片表（OCR / caption / 上下文文字参与检索）
     4. 三张表的全部索引（含唯一约束索引、过滤索引）
     5. 全文目录 ft_chunk 与 content_tokens 上的全文索引
     6. 三张表 + 全部列的中文注释（写入 MS_Description 扩展属性，
        SSMS / Navicat 的"说明"列直接可见）

   --------------------------------------------------------------------------
   用法
     · 先改第 1 节的库名（默认 biaoshu），然后整个脚本一次性执行。
     · 可重复执行：表、索引、全文对象已存在则跳过；
       注释部分会先清掉这三张表的旧注释再统一写入，不会报"属性已存在"。
     · 文案注释（-- 后面的中文）只是给人看的，建完表就丢；
       真正进元数据的是第 5 节的 sp_addextendedproperty。

   --------------------------------------------------------------------------
   执行前提
     · 执行账号需要 CREATE FULLTEXT CATALOG 权限；没有就请 DBA 只跑第 4 节。
     · 先确认实例装了全文组件：
         SELECT SERVERPROPERTY('IsFullTextInstalled')   -- 必须返回 1

   --------------------------------------------------------------------------
   设计约束（改表结构前先看这几条）
     1. 正文以 material_chunk.content 为准，embedding 是可重建的派生数据，
        删掉重算即可，不要把它当权威存储。
     2. 中文列一律 NVARCHAR，用 N'中文' 字面量；用 VARCHAR 会丢字或乱码。
     3. 全文索引建在 content_tokens 上：分词在 Java 侧用 IK 完成、词间空格分隔，
        所以这里用英文分词器（1033）按空格切，比内置中文分词器（2052）准得多。
        CHANGE_TRACKING=AUTO 由 SQL Server 异步填充，有秒级到分钟级延迟，
        刚入库立刻搜可能搜不到，这是已知行为不是 bug。
     4. 片段与图片的定位靠 element_start/element_end（文档 body 元素下标），
        裁片就是按这个闭区间从原文档删掉区间外的元素。
   ========================================================================== */


/* --------------------------------------------------------------------------
   1. 库
   -------------------------------------------------------------------------- */
USE [biaoshu];   -- TODO：改成实际库名
GO


/* --------------------------------------------------------------------------
   2. material_chunk —— 文档片段表
   -------------------------------------------------------------------------- */
IF OBJECT_ID(N'dbo.material_chunk', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.material_chunk
    (
        id              BIGINT IDENTITY(1,1)  NOT NULL,                    -- 主键，自增
        file_id         BIGINT                NOT NULL,                    -- 所属文件ID（素材库文件表主键）
        file_name       NVARCHAR(255)         NOT NULL,                    -- 冗余文件名，检索结果直接带出，免回表
        chunk_no        INT                   NOT NULL,                    -- 片段在文档内的顺序号，从 1 开始
        heading_path    NVARCHAR(512)         NOT NULL                    -- 标题全路径，如 "服务质量保证 > 1、服务期限"
                        CONSTRAINT df_chunk_path  DEFAULT (N''),
        heading_title   NVARCHAR(255)         NOT NULL                    -- 末级标题，精确匹配用
                        CONSTRAINT df_chunk_title DEFAULT (N''),
        heading_level   TINYINT               NOT NULL                    -- 标题层级，1~9，0 表示无标题
                        CONSTRAINT df_chunk_level DEFAULT (0),
        content         NVARCHAR(MAX)         NOT NULL,                    -- 片段正文
        content_tokens  NVARCHAR(MAX)         NOT NULL                    -- IK 分词结果，词间空格分隔；全文索引建在这一列
                        CONSTRAINT df_chunk_tokens DEFAULT (N''),
        content_hash    CHAR(64)              NOT NULL,                    -- 正文 SHA-256，重传文档时做段落级增量比对
        char_count      INT                   NOT NULL                    -- 正文字数，用于判断片段是否过小
                        CONSTRAINT df_chunk_count DEFAULT (0),
        embedding       VARBINARY(4096)       NULL,                        -- 向量：float32 小端序列，1024 维=4096 字节；未向量化为 NULL
        embedding_dim   SMALLINT              NULL,                        -- 向量维度，读取时校验用
        index_status    TINYINT               NOT NULL                    -- 向量化状态：0 待处理 1 成功 2 失败待补偿
                        CONSTRAINT df_chunk_status DEFAULT (0),
        version         INT                   NOT NULL                    -- 文件版本号，重传文档时递增
                        CONSTRAINT df_chunk_version DEFAULT (1),
        deleted         TINYINT               NOT NULL                    -- 软删标记：0 正常 1 已删
                        CONSTRAINT df_chunk_deleted DEFAULT (0),
        create_time     DATETIME2(3)          NOT NULL
                        CONSTRAINT df_chunk_ctime DEFAULT (SYSDATETIME()),
        update_time     DATETIME2(3)          NOT NULL
                        CONSTRAINT df_chunk_utime DEFAULT (SYSDATETIME()),
        element_start   INT                   NULL,                        -- 片段起点：文档 body 元素下标（含）
        element_end     INT                   NULL,                        -- 片段终点：文档 body 元素下标（含）
        slice_path      NVARCHAR(500)         NULL,                        -- 裁出的独立 docx 相对路径，空表示没裁出文件
        slice_bytes     BIGINT                NULL,                        -- 片段文件字节数
        image_count     INT                   NULL,                        -- 片段内图片张数，0 表示纯文字片
        slice_exact     TINYINT               NULL,                        -- 裁片是否精确：1 落在元素边界，0 是超长段落被迫段内切分
        CONSTRAINT pk_material_chunk PRIMARY KEY CLUSTERED (id)
    );
    PRINT '表 dbo.material_chunk 创建成功';
END
ELSE
    PRINT '表 dbo.material_chunk 已存在，跳过创建';
GO

-- 唯一索引：同一文件、同一版本、同一顺序号只能有一条（并发重复入库的最后一道防线）
IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = N'uk_file_chunk' AND object_id = OBJECT_ID(N'dbo.material_chunk'))
    CREATE UNIQUE INDEX uk_file_chunk
        ON dbo.material_chunk (file_id, version, chunk_no);
GO

-- 按文件取全部片段（文件详情、预览、导出）
IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = N'idx_file' AND object_id = OBJECT_ID(N'dbo.material_chunk'))
    CREATE INDEX idx_file ON dbo.material_chunk (file_id, deleted);
GO

-- 末级标题精确匹配（"取服务标准这一节"的主入口）
IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = N'idx_title' AND object_id = OBJECT_ID(N'dbo.material_chunk'))
    CREATE INDEX idx_title ON dbo.material_chunk (heading_title);
GO

-- 完整路径前缀匹配（NVARCHAR(512)=1024 字节，未超非聚集索引 1700 字节上限）
IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = N'idx_path' AND object_id = OBJECT_ID(N'dbo.material_chunk'))
    CREATE INDEX idx_path ON dbo.material_chunk (heading_path);
GO

-- 过滤索引：只索引"待处理/失败"的行，给补偿任务扫表用，体积极小
IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE name = N'idx_status' AND object_id = OBJECT_ID(N'dbo.material_chunk'))
    CREATE INDEX idx_status ON dbo.material_chunk (index_status)
        WHERE index_status IN (0, 2);
GO


/* --------------------------------------------------------------------------
   3. material_file —— 源文档留档表
   --------------------------------------------------------------------------
   没有原始 docx 就裁不出片段，所以每次入库都要留一份。
   只存路径不存 BLOB：二进制进库会让备份体积成倍膨胀。
   -------------------------------------------------------------------------- */
IF OBJECT_ID(N'dbo.material_file', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.material_file
    (
        id            BIGINT IDENTITY(1,1) NOT NULL,                       -- 主键，自增
        file_id       BIGINT          NOT NULL,                            -- 素材库文件ID，一行一个版本
        file_name     NVARCHAR(500)   NOT NULL,                            -- 原始文件名
        source_path   NVARCHAR(1000)  NULL,                                -- 源文档留档相对路径，如 source/{fileId}/v1.docx
        file_size     BIGINT          NULL,                                -- 源文档字节数
        file_hash     CHAR(64)        NULL,                                -- 源文档 SHA-256，识别重复上传
        body_elements INT             NULL,                                -- 文档 body 元素总数，切分坐标轴
        image_count   INT             NULL,                                -- 文档内图片总数
        chunk_count   INT             NULL,                                -- 切出的片段数
        version       INT             NULL,                                -- 版本号，重传递增，旧版本软删
        deleted       TINYINT         NOT NULL DEFAULT 0,                  -- 软删标记：0 正常 1 已删
        create_time   DATETIME2(3)    NOT NULL DEFAULT SYSDATETIME(),      -- 创建时间
        update_time   DATETIME2(3)    NOT NULL DEFAULT SYSDATETIME(),      -- 更新时间
        CONSTRAINT pk_material_file PRIMARY KEY CLUSTERED (id)
    );
    CREATE INDEX IX_material_file_file_id ON dbo.material_file (file_id);
    PRINT '表 dbo.material_file 创建成功';
END
ELSE
    PRINT '表 dbo.material_file 已存在，跳过创建';
GO


/* --------------------------------------------------------------------------
   4. material_image —— 片段图片表
   --------------------------------------------------------------------------
   一张片段里的每张图占一行。图片本体单独落盘，这里的文字用于检索：
   图里的字正文里没有，只靠正文搜不到。
   caption / ocr_text 由多模态与 OCR 分别填充，失败时是空串而不是 NULL。
   -------------------------------------------------------------------------- */
IF OBJECT_ID(N'dbo.material_image', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.material_image
    (
        id             BIGINT IDENTITY(1,1) NOT NULL,                      -- 主键，自增
        chunk_id       BIGINT          NULL,                               -- 所属片段主键，入库时回填
        file_id        BIGINT          NOT NULL,                           -- 所属文件ID
        chunk_no       INT             NOT NULL,                           -- 所属片段序号，冗余便于按片查图
        seq            INT             NOT NULL,                           -- 图片在片段内的序号，从 1 开始
        body_index     INT             NULL,                               -- 图片在文档 body 元素中的下标
        media_name     NVARCHAR(200)   NULL,                               -- docx 内部媒体名，如 image1.png
        image_path     NVARCHAR(1000)  NULL,                               -- 图片落盘相对路径
        content_type   NVARCHAR(100)   NULL,                               -- MIME 类型，如 image/png
        bytes          BIGINT          NULL,                               -- 图片字节数
        width          INT             NULL,                               -- 像素宽，矢量格式读不出时记 0
        height         INT             NULL,                               -- 像素高，矢量格式读不出时记 0
        paragraph_text NVARCHAR(2000)  NULL,                               -- 图片所在段落的文字
        nearby_text    NVARCHAR(2000)  NULL,                               -- 图前后约 200 字正文，零成本兜底
        caption        NVARCHAR(500)   NULL,                               -- 多模态生成的图片描述
        ocr_text       NVARCHAR(MAX)   NULL,                               -- OCR 识别出的图内文字
        deleted        TINYINT         NOT NULL DEFAULT 0,                 -- 软删标记：0 正常 1 已删
        create_time    DATETIME2(3)    NOT NULL DEFAULT SYSDATETIME(),     -- 创建时间
        version        INT             NULL,                               -- 文件版本号，与片段版本对应
        image_kind     NVARCHAR(40)    NULL,                               -- 图片类型：text/seal/photo/diagram/table/unsupported/skip
        CONSTRAINT pk_material_image PRIMARY KEY CLUSTERED (id)
    );
    CREATE INDEX IX_material_image_file_chunk ON dbo.material_image (file_id, chunk_no);
    CREATE INDEX IX_material_image_chunk_id ON dbo.material_image (chunk_id);
    PRINT '表 dbo.material_image 创建成功';
END
ELSE
    PRINT '表 dbo.material_image 已存在，跳过创建';
GO


/* --------------------------------------------------------------------------
   5. 全文目录与全文索引
   --------------------------------------------------------------------------
   · 建在 content_tokens 上；分词在 Java 侧完成，词间空格分隔，
     所以用英文分词器（1033）按空格/标点切。
   · KEY INDEX 必须是表上的唯一索引，这里绑主键 pk_material_chunk。
   · STOPLIST=SYSTEM 保留系统停用词表（the、a 之类），对中文无影响。
   -------------------------------------------------------------------------- */
IF NOT EXISTS (SELECT 1 FROM sys.fulltext_catalogs WHERE name = N'ft_chunk')
BEGIN
    CREATE FULLTEXT CATALOG ft_chunk AS DEFAULT;
    PRINT '全文目录 ft_chunk 创建成功';
END
GO

IF NOT EXISTS (SELECT 1 FROM sys.fulltext_indexes
               WHERE object_id = OBJECT_ID(N'dbo.material_chunk'))
BEGIN
    CREATE FULLTEXT INDEX ON dbo.material_chunk
    (
        content_tokens LANGUAGE 1033
    )
    KEY INDEX pk_material_chunk
    WITH (CHANGE_TRACKING = AUTO, STOPLIST = SYSTEM);
    PRINT '全文索引创建成功';
END
ELSE
    PRINT '全文索引已存在，跳过创建';
GO


/* --------------------------------------------------------------------------
   6. 中文注释
   --------------------------------------------------------------------------
   SQL Server 没有语法级 COMMENT，"注释"存在 sys.extended_properties 的
   MS_Description 里。这里先清掉这三张表的旧注释再加，保证可重复执行。
   -------------------------------------------------------------------------- */
DECLARE @t SYSNAME, @c SYSNAME;
DECLARE cur CURSOR LOCAL FAST_FORWARD FOR
    SELECT OBJECT_NAME(major_id), COL_NAME(major_id, minor_id)
    FROM sys.extended_properties
    WHERE name = N'MS_Description'
      AND OBJECT_NAME(major_id) IN (N'material_chunk', N'material_image', N'material_file');
OPEN cur;
FETCH NEXT FROM cur INTO @t, @c;
WHILE @@FETCH_STATUS = 0
BEGIN
    IF @c IS NULL
        EXEC sp_dropextendedproperty N'MS_Description',
             N'SCHEMA', N'dbo', N'TABLE', @t;
    ELSE
        EXEC sp_dropextendedproperty N'MS_Description',
             N'SCHEMA', N'dbo', N'TABLE', @t, N'COLUMN', @c;
    FETCH NEXT FROM cur INTO @t, @c;
END
CLOSE cur;
DEALLOCATE cur;
GO

/* ----- 6.1 material_chunk ----- */
EXEC sp_addextendedproperty N'MS_Description',
     N'片段表：素材文档切分后的可检索单元。正文是权威存储，向量是可重建的派生数据；一行对应一个可下载的片段文件。',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk';

EXEC sp_addextendedproperty N'MS_Description', N'主键，自增',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'id';
EXEC sp_addextendedproperty N'MS_Description', N'所属文件ID，同一次入库共用一个，重传时版本递增',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'file_id';
EXEC sp_addextendedproperty N'MS_Description', N'冗余文件名，检索结果直接带出，免回表',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'file_name';
EXEC sp_addextendedproperty N'MS_Description', N'片段在文档内的顺序号，从1开始，下载多个片段时按它排',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'chunk_no';
EXEC sp_addextendedproperty N'MS_Description', N'标题全路径，从文件名到大纲最细一级，用" > "连接，如"7 简单测试文档 > （三）供货方案 > （1）供货流程规划"',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'heading_path';
EXEC sp_addextendedproperty N'MS_Description', N'末级标题，精确匹配与文件命名用',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'heading_title';
EXEC sp_addextendedproperty N'MS_Description', N'标题层级 1~9；0 表示无标题（文档开头的材料名、前言）',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'heading_level';
EXEC sp_addextendedproperty N'MS_Description', N'片段正文（原文）。图片 OCR 的文字不写在这里，另存在 material_image.ocr_text',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'content';
EXEC sp_addextendedproperty N'MS_Description', N'全文索引列，存正文二元组分词结果，并已并入该片图片的 OCR 文字；CONTAINS 只查这一列',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'content_tokens';
EXEC sp_addextendedproperty N'MS_Description', N'正文 SHA-256 指纹，重传文档时做片段级增量比对',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'content_hash';
EXEC sp_addextendedproperty N'MS_Description', N'正文字数，判断片段是否过小、是否触发合并',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'char_count';
EXEC sp_addextendedproperty N'MS_Description', N'向量：float32 小端序列，1024 维=4096 字节；embedding.enabled=false 时全为 0 或 NULL',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'embedding';
EXEC sp_addextendedproperty N'MS_Description', N'向量维度，读取时校验用',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'embedding_dim';
EXEC sp_addextendedproperty N'MS_Description', N'向量化状态：0待处理 1成功 2失败待补偿',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'index_status';
EXEC sp_addextendedproperty N'MS_Description', N'文件版本号，同一 file_id 重传时递增；检索只看最新版本',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'version';
EXEC sp_addextendedproperty N'MS_Description', N'软删标记：0正常 1已删',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'deleted';
EXEC sp_addextendedproperty N'MS_Description', N'创建时间',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'create_time';
EXEC sp_addextendedproperty N'MS_Description', N'更新时间',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'update_time';
EXEC sp_addextendedproperty N'MS_Description', N'片段起点：文档 body 元素下标（含）。裁片就是按 [element_start, element_end] 从原文档删掉区间外的元素',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'element_start';
EXEC sp_addextendedproperty N'MS_Description', N'片段终点：文档 body 元素下标（含）。与 element_start 一起定位裁片区间',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'element_end';
EXEC sp_addextendedproperty N'MS_Description', N'裁出的独立 docx 相对路径，如 slices/{fileId}/v1/2.docx；为空说明这片没裁出文件',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'slice_path';
EXEC sp_addextendedproperty N'MS_Description', N'片段文件字节数，用于判断体积是否异常（正常 12~20KB，含高清图会到 200KB）',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'slice_bytes';
EXEC sp_addextendedproperty N'MS_Description', N'片段内图片张数，0 表示纯文字片',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'image_count';
EXEC sp_addextendedproperty N'MS_Description', N'裁片是否精确：1=切口落在元素边界；0=单个超长段落被迫在段内切分，这片没有独立文件',
     N'SCHEMA', N'dbo', N'TABLE', N'material_chunk', N'COLUMN', N'slice_exact';
GO

/* ----- 6.2 material_image ----- */
EXEC sp_addextendedproperty N'MS_Description',
     N'图片表：片段里的一张图占一行。图片本体单独落盘，这里的文字用于检索——图里的字正文里没有，只靠正文搜不到。',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image';

EXEC sp_addextendedproperty N'MS_Description', N'主键，自增',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'id';
EXEC sp_addextendedproperty N'MS_Description', N'所属片段主键，关联 material_chunk.id；入库时回查主键回填',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'chunk_id';
EXEC sp_addextendedproperty N'MS_Description', N'所属文件ID，与片段表一致',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'file_id';
EXEC sp_addextendedproperty N'MS_Description', N'所属片段序号，冗余存储便于按片查图，免关联',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'chunk_no';
EXEC sp_addextendedproperty N'MS_Description', N'图片在该片段内的序号，从1开始；同一片多张图按原文顺序排',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'seq';
EXEC sp_addextendedproperty N'MS_Description', N'图片在文档 body 元素中的下标，决定它归属哪个片段（落在片段区间内即属于该片）',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'body_index';
EXEC sp_addextendedproperty N'MS_Description', N'docx 内部媒体文件名，如 image1.png；OCR 接口靠它判断图片格式',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'media_name';
EXEC sp_addextendedproperty N'MS_Description', N'图片文件相对路径，如 images/{fileId}/v1/1_2.png；列表页通过 /api/chunk/image/{id} 访问',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'image_path';
EXEC sp_addextendedproperty N'MS_Description', N'MIME 类型，如 image/png，返回图片时作 Content-Type',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'content_type';
EXEC sp_addextendedproperty N'MS_Description', N'图片字节数',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'bytes';
EXEC sp_addextendedproperty N'MS_Description', N'像素宽；EMF/WMF 等矢量格式读不出实际像素时记 0',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'width';
EXEC sp_addextendedproperty N'MS_Description', N'像素高；EMF/WMF 读不出时记 0',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'height';
EXEC sp_addextendedproperty N'MS_Description', N'图片所在段落的文字（段落里只有图时为空）',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'paragraph_text';
EXEC sp_addextendedproperty N'MS_Description', N'图片上下文：所在段落前后约200字的正文。零成本兜底，靠"如下图所示营业执照"这类说明让图被搜到',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'nearby_text';
EXEC sp_addextendedproperty N'MS_Description', N'多模态模型生成的图片描述（如"身份证正反面"），暂未启用，当前为 NULL',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'caption';
EXEC sp_addextendedproperty N'MS_Description', N'OCR 识别出的图内文字，如身份证号、签发机关、公章公司名。同一片的 OCR 文字已并入 material_chunk.content_tokens 参与全文检索',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'ocr_text';
EXEC sp_addextendedproperty N'MS_Description', N'软删标记：0正常 1已删（重传换版本时旧图一起下线）',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'deleted';
EXEC sp_addextendedproperty N'MS_Description', N'创建时间',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'create_time';
EXEC sp_addextendedproperty N'MS_Description', N'文件版本号，与片段版本对应',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'version';
EXEC sp_addextendedproperty N'MS_Description', N'图片类型：text文字/seal印章/photo照片/diagram流程图/table表格/unsupported无法解码/skip装饰图',
     N'SCHEMA', N'dbo', N'TABLE', N'material_image', N'COLUMN', N'image_kind';
GO

/* ----- 6.3 material_file ----- */
EXEC sp_addextendedproperty N'MS_Description',
     N'文件表：每次入库的源文档留档。裁片段、整章现裁、老数据补片都要回读这份原文档，没有它就裁不出片。',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file';

EXEC sp_addextendedproperty N'MS_Description', N'主键，自增',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'id';
EXEC sp_addextendedproperty N'MS_Description', N'素材库文件ID，一行一个版本',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'file_id';
EXEC sp_addextendedproperty N'MS_Description', N'原始文件名，展示与下载命名用',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'file_name';
EXEC sp_addextendedproperty N'MS_Description', N'源文档留档相对路径，如 source/{fileId}/v1.docx',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'source_path';
EXEC sp_addextendedproperty N'MS_Description', N'源文档字节数',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'file_size';
EXEC sp_addextendedproperty N'MS_Description', N'源文档 SHA-256，用于识别重复上传',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'file_hash';
EXEC sp_addextendedproperty N'MS_Description', N'文档 body 元素总数（段落+表格+只有图的段落），切分时以它为坐标轴',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'body_elements';
EXEC sp_addextendedproperty N'MS_Description', N'文档内图片总数',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'image_count';
EXEC sp_addextendedproperty N'MS_Description', N'切出的片段数',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'chunk_count';
EXEC sp_addextendedproperty N'MS_Description', N'版本号，重传时递增，旧版本软删',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'version';
EXEC sp_addextendedproperty N'MS_Description', N'软删标记：0正常 1已删',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'deleted';
EXEC sp_addextendedproperty N'MS_Description', N'创建时间',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'create_time';
EXEC sp_addextendedproperty N'MS_Description', N'更新时间',
     N'SCHEMA', N'dbo', N'TABLE', N'material_file', N'COLUMN', N'update_time';
GO


/* --------------------------------------------------------------------------
   7. 校验
   -------------------------------------------------------------------------- */
-- 列与注释
SELECT
    OBJECT_NAME(c.object_id)        AS 表名,
    c.name                          AS 列名,
    t.name                          AS 类型,
    c.max_length                    AS 最大字节长度,
    c.is_nullable                   AS 可空,
    CAST(ep.value AS NVARCHAR(300)) AS 注释
FROM sys.columns c
JOIN sys.types t ON c.user_type_id = t.user_type_id
LEFT JOIN sys.extended_properties ep
       ON ep.major_id = c.object_id
      AND ep.minor_id = c.column_id
      AND ep.name = N'MS_Description'
WHERE c.object_id IN (OBJECT_ID(N'dbo.material_chunk'),
                      OBJECT_ID(N'dbo.material_file'),
                      OBJECT_ID(N'dbo.material_image'))
ORDER BY c.object_id, c.column_id;
GO

-- 索引
SELECT
    OBJECT_NAME(i.object_id) AS 表名,
    i.name                   AS 索引名,
    i.type_desc              AS 索引类型,
    i.is_unique              AS 是否唯一,
    i.filter_definition      AS 过滤条件
FROM sys.indexes i
WHERE i.object_id IN (OBJECT_ID(N'dbo.material_chunk'),
                      OBJECT_ID(N'dbo.material_file'),
                      OBJECT_ID(N'dbo.material_image'))
  AND i.name IS NOT NULL
ORDER BY 表名, 索引名;
GO

-- 全文索引
SELECT
    OBJECT_NAME(fi.object_id)        AS 表名,
    fc.name                          AS 目录名,
    fi.change_tracking_state_desc    AS 变更跟踪
FROM sys.fulltext_indexes fi
JOIN sys.fulltext_catalogs fc ON fc.fulltext_catalog_id = fi.fulltext_catalog_id
WHERE fi.object_id = OBJECT_ID(N'dbo.material_chunk');
GO

/* ==========================================================================
   附：容易踩的坑
   --------------------------------------------------------------------------
   1. USE 库名必须改，否则会建到 master 上。
   2. 全文目录需要 CREATE FULLTEXT CATALOG 权限，普通账号通常没有。
   3. 实例没装全文组件时全文索引会报错，先跑
      SELECT SERVERPROPERTY('IsFullTextInstalled')。
   4. NVARCHAR 天然支持中文，但字面量要带 N 前缀，否则按库排序规则解释可能丢字。
   5. 若以后改用 1536 维向量，embedding 需扩到 VARBINARY(6144)：
        ALTER TABLE dbo.material_chunk ALTER COLUMN embedding VARBINARY(6144) NULL;
      VARBINARY 非 MAX 上限是 8000 字节（2000 维），再大只能改 VARBINARY(MAX)。
   6. SSMS 打开脚本若中文乱码，用"文件 → 打开 → 文件"并选 UTF-8。
   ========================================================================== */
