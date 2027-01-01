# Android 规格（宏观）

> 这里一般只写**行为与边界**，不写具体表结构/DDL；表设计在实现阶段按 SQLDelight 写。
> 施工前冻结的 [multi-source-gallery.md](multi-source-gallery.md) 和新设计
> [artist-supplement.md](artist-supplement.md) 是例外：前者包含目标表草案，
> 后者记录已落地的作者/标签 schema、sidecar v3 和迁移边界。

| 文档 | 内容 | 状态 |
|---|---|---|
| [data-model.md](data-model.md) | 实体、关系、身份、生命周期、删除、排序、边界 | ✅ |
| [work-pool.md](work-pool.md) | **Work / Pool / Asset 目标模型**：来源域 Asset 身份、有序 Pool、来源/用户层、sidecar v4、用户数据备份、迁移映射与验收夹具 | 🚧 实施起点（2027-01-01） |
| [multi-source-gallery.md](multi-source-gallery.md) | **多来源画廊目标设计**：e-hentai/nhentai 共用 `/Nexus/gallery/<workId>/`、`work_source` 多来源元数据、来源内资产身份/去重、显式页序、迁移与施工清单 | 📐 设计定稿，未实现 |
| [artist-supplement.md](artist-supplement.md) | **Danbooru 作者中心与 Pixiv 补充采集**：作者实体/匹配、单帖 Pixiv、更新与哈希、两层 gallery、sidecar v3、来源 schema 统一、干净 schema、统一下载队列、训练数据方向，以及分阶段实施顺序/验收门槛 | ✅ Phase 5 完成，Phase 6 待开始 |
| [tagging.md](tagging.md) | 打标、词表、审核、别名/合并 | ✅ |
| [auto-tagging.md](auto-tagging.md) | 自动打标：场景、PixAI Tagger v1.0 实测、词表重合、PC/手机分工、P0–P3 | 🚧 实验完成，未实现 |
| [favorites.md](favorites.md) | 收藏查询、Danbooru 账号、增量同步/失败重试、全量核对、收藏备份 | ✅ |
| [tag-vocabulary.md](tag-vocabulary.md) | Danbooru 词表 CSV 的实测数据、格式陷阱、导入策略 | ✅ |
| [search.md](search.md) | AND/NOT、accepted、成员归并 | ✅ |
| [ingest.md](ingest.md) | 扫描/导入/sidecar/external_ref/写入顺序 | ✅ |
| [works.md](works.md) | work 判据、四种结构、roles、集合 | ✅ |
| [bittorrent.md](bittorrent.md) | BT 元数据、目录模型、零拷贝、做种 | ✅ |
| [gallerydl.md](gallerydl.md) | Kotlin 版 Danbooru 规格 | ✅ |
| [nhentai.md](nhentai.md) | nhentai 客户端：URL 解析、元数据、图片 URL 规则、出处声明 | ✅ |
| [pixiv.md](pixiv.md) | pixiv 旧可行性验证：匿名端点、字段、下载约束、动图缺口；新方向见 artist-supplement.md | 🚧 未实现（旧记录，布局部分已被取代） |
| [backup.md](backup.md) | manifest/objects、恢复、DB 重建 | ✅ |
| [security.md](security.md) | 本地 token、LAN 配对、权限 | ✅ |
| [audit-doctor.md](audit-doctor.md) | 审计、孤儿、完整性 | ✅ |

## 模块设计

行为规格之外的**接口与执行流程**约定，写代码前先读：

| 文档 | 内容 | 状态 |
|---|---|---|
| [core-storage.md](core-storage.md) | `core:storage` 的职责边界、`Storage` 接口、扫描流水线、根不存在的语义 | ✅ |
| [core-database.md](core-database.md) | `core:sqlite` + `core:database` 的分层、driver 注入、词表导入 | ✅ |
| [importer.md](importer.md) | 手动导入器：文件夹 + 旁车 → asset / work / tagging | ✅ |
| [schema-migration.md](schema-migration.md) | schema 变更策略、SQLDelight 可空性陷阱 | ✅ |
| [scanning.md](scanning.md) | 为什么不做全盘扫描；「刷新这个作品」的实现 | ✅ |
| [storage-layout.md](storage-layout.md) | **库布局与 sidecar**：SAF 根、托管/就地、目录规则、sidecar 字段、整理流程、重建与冲突裁决 | ✅ |
