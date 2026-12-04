# 素材库向量检索服务

把标书、方案一类的 docx 素材切分成可检索的片段，按「标题结构 + 全文索引 + 向量」三路召回，
供标书生成时按大纲节点取用；每个片段还能原样裁出一份独立的 docx 直接下载。

## 能力概览

- **入库**：docx 解析 → 按标题层级切分 → 裁出片段 docx → 抽取图片 → OCR 与多模态打标
- **检索**：标题路、全文路（SQL Server 全文索引）、向量路三路召回，RRF 融合排序
- **两种入口**：单句检索；大纲检索（多关键词独立召回 + 大纲路径先验 + 章级整章定位）
- **交付**：命中片段可下载单片或整章 docx，支持按「文件 + 标题路径」展开整章正文
- **可视化**：入库调试、片段浏览、检索调试、数据大板、评估集等页面

## 环境要求

| 组件 | 版本 |
| --- | --- |
| JDK | 17 |
| Maven | 3.8+ |
| 数据库 | SQL Server 2016+（已预留达梦适配） |

数据库需启用全文检索组件，建库前先确认：

```sql
SELECT SERVERPROPERTY('IsFullTextInstalled');   -- 必须返回 1
```

## 建库

执行 `sql/01_init_schema.sql`。

一份脚本建完三张表、11 个索引、全文目录与全文索引，并把表与列的中文注释写入元数据。
脚本可重复执行，已存在的对象会跳过。

## 配置

关键项都在 `src/main/resources/application.yml`：

| 配置 | 说明 |
| --- | --- |
| `app.db.type` | 数据库类型：`sql_server` / `dm` / `mysql` / `postgresql` / `oracle`，决定分页方言 |
| `spring.datasource.*` | 连接串与账号 |
| `storage.root` | 片段、图片、源文档的落盘根目录（绝对路径最稳妥） |
| `split.*` | 切分参数：最小/最大字数、重叠字数、标题长度上限 |
| `ocr.enabled` / `ocr.url` | 图片 OCR，关闭后 `ocr_text` 为空 |
| `multimodal.enabled` / `multimodal.url` | 图片描述生成 |
| `embedding.enabled` | 向量路开关；关闭时检索走标题 + 全文两路 |

## 启动

```bash
mvn clean package -DskipTests
java -jar target/vector-search-1.0.0.jar
```

默认端口 `8892`，被占用时可显式指定：

```bash
java -jar target/vector-search-1.0.0.jar --server.port=8893
```

健康检查：`GET http://localhost:8892/api/health`

## 页面

| 页面 | 用途 |
| --- | --- |
| `/chunk-debug.html` | 上传 docx，逐步看解析、切分、裁片过程 |
| `/chunk-store.html` | 已入库片段的明细与重入库 |
| `/chunk-browse.html` | 按文件浏览片段与图片 |
| `/chunk-search.html` | 检索调试：单句 / 大纲模式、通道统计、整章展开与下载 |
| `/chunk-dashboard.html` | 数据大板：片段、向量、图片资产分布 |
| `/chunk-eval.html` | 评估集：出题、标注、跑 Recall@K |
| `/docs/retrieval-pipeline.html` | 检索流程可视化说明 |

### 页面预览

| 检索调试（单句 / 大纲模式） | 数据大板 |
| --- | --- |
| <img src="docs/chunk-search-preview.png" width="520"> | <img src="docs/chunk-dashboard-preview.png" width="520"> |
| 三路召回各自出多少候选、每条命中了哪些词、整章展开与下载 | 片段量、字数分布、向量化覆盖、图片资产与 OCR 覆盖率 |

| 入库调试 | 片段存储 |
| --- | --- |
| <img src="docs/chunk-debug-preview.png" width="300"> | <img src="docs/chunk-store-preview.png" width="300"> |
| 上传 docx，逐步查看解析、切分、裁片环节 | 已入库片段的明细，支持重入库与查看原文 |

| 片段浏览 | 评估集 |
| --- | --- |
| <img src="docs/chunk-browse-preview.png" width="520"> | <img src="docs/chunk-eval-preview.png" width="520"> |
| 按文件浏览片段与图片，能直接对照原文 | 出题、标注 gold、跑 Recall@K 与 MRR |

## 接口

**入库与存储**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/chunk/ingest` | 上传 docx 并入库 |
| GET | `/api/chunk/files` | 文件列表与汇总 |
| GET | `/api/chunk/stats` | 片段总量统计 |
| GET | `/api/chunk/dashboard` | 数据大板全量数据 |

**检索**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/chunk/search` | `mode=single` 单句 / `mode=outline` 大纲 |

`mode=outline` 可传 `keywords`（多关键词，空白或顿号分隔）与 `outlinePath`（`第五章 > 供货方案 > 进度计划`）。
大纲路径留空时，会用最长关键词反查章节点，同样能给整章候选。

**片段与下载**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/chunk/section?chunkId=` | 按片段取整节正文 |
| GET | `/api/chunk/section-by-path?fileId=&path=` | 按「文件 + 标题路径」取整章（含全部子节） |
| GET | `/api/chunk/slice/{chunkId}?scope=chunk` | 下载单片 docx |
| GET | `/api/chunk/slice/{chunkId}?scope=chapter` | 下载整章 docx（受 `chapter-max-chars` 限制） |
| GET | `/api/chunk/images/{chunkId}` | 片段内图片列表 |
| GET | `/api/chunk/image/{imageId}` | 单张图片 |

**运维**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/health` | 健康检查 |
| POST | `/api/chunk/revectorize/async?limit=` | 异步补算向量 |
| GET | `/api/chunk/revectorize/status` | 补算进度 |

## 目录结构

```
src/main/java/com/vectorsearch
├── config/      数据源、MyBatis-Plus（分页方言）、OCR / 多模态 / Embedding 配置
├── service/     入库、检索、裁片、整章展开、统计
├── web/         控制器与 DTO
├── mapper/      Mapper：简单查询用条件构造器，聚合与全文索引用注解 SQL
├── split/       docx 解析与标题结构切分
└── domain/      实体

src/main/resources
├── static/      页面与 app.css
└── mapper/      批量插入等 XML

sql/             完整建库脚本
docs/            检索流程说明、切分规则
```

## 检索链路

<img src="docs/retrieval-pipeline.png" width="900">

## 检索设计要点

1. **三路召回各管一段**：标题路管"用户报章节名"，全文路管"正文里的话"，向量路管"换个说法也认识"。三路各自排序后按 RRF 融合，不比绝对分数。
2. **大纲模式是多次召回的叠加**：每个关键词独立召回、各自算 RRF，跨词累加；再按大纲路径覆盖度与跨词命中率加权。路径对不上不惩罚，只加分。
3. **章级定位**：`第五章` 这类输入会反查出完整标题前缀，把这一章连同所有子节一起取回，前端给出「整章候选」。
4. **逻辑删除兜底**：实体标了 `@TableLogic`，条件构造器会自动补 `deleted = 0`；带 `or` 的条件必须用 `and(w -> ...)` 包一层，否则会漏进已删片段。

详细流程见 `docs/retrieval-pipeline.html`，切分与合并规则见 `docs/split-and-merge-rules.md`。
