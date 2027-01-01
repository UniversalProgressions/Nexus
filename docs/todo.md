# TODO / 待办

> 更新：2027-01-01 · **这里只记录未完成、暂停或未排期的事项。**
> 已完成的功能、设计理由和验证记录见 [功能总览](features.md)、[规格目录](spec/README.md)；
> 2026-12-21 之前的完整工作台记录已归档在
> [todo-archive-2026-12-21.md](todo-archive-2026-12-21.md)。

## 当前待做

- [ ] **Danbooru 作者中心与 Pixiv 补充采集（Phase 0–5 已完成，仅 Phase 6 训练数据导出待开始）**
  设计基线见 [spec/artist-supplement.md](spec/artist-supplement.md) 与
  ADR-AND-039（2026-12-29）。覆盖单帖 Pixiv 下载、作者实体/匹配、Pixiv→Danbooru
  标签映射、gallery 两层分桶、sidecar v3、破坏性数据库重建、统一下载队列和训练
  数据方向。Phase 1–3 已完成干净 schema、sidecar v3、统一队列、标签映射/alias/
  合并和作者资料/匹配服务；Phase 4 已完成 Pixiv 入库/更新/统一队列/采集 UI；
  Phase 5 已完成关注名单、作者页/来源分区、Danbooru artist 标签回填、作品重新匹配
  作者与 sidecar artists[]；Phase 6 训练导出由用户决定接下来进行，具体方案待定。
  Phase 4 的真机 Pixiv 下载、失败恢复和统一队列多任务场景均已实测完成。
  - [x] **Phase 0 — 冻结 schema 级决定**：关闭主来源/标签 provenance/手工标签
    持久化/队列状态/作者名单等未定项，冻结 DB、sidecar v3、source payload 和
    一次性迁移设计（2026-12-29 完成，决策见规格 §10）。
  - [x] **Phase 1 — 新数据层与迁移**：新 SQLDelight schema、sidecar v3、来源
    payload 统一、旧数据导出、两层 gallery 迁移、破坏性重建、适配扫描/恢复/导入/
    删除/搜索/Phone API；在库副本上 dry-run 并通过重建验证。**2026-12-29 完成**：
    schema v8 干净模型、`GallerySidecarV3` 读写与旧 v2 兼容、作者/标签来源数据层、
    tag 外部 id 与 alias 状态、`work_source_tag` 目标结构、两级 UUID gallery、旧 DB
    导出启动迁移均完成；真实库副本从 v4 迁到 v8，行数/映射保留，完整性检查通过。
  - [x] **Phase 2 — 统一下载队列**：统一任务/前台服务，迁移收藏同步、Danbooru
    导入、nhentai/e-hentai 直下载；暂停/继续/取消、杀进程恢复、staging 语义、
    通知；不做多作品并发。**2026-12-29 完成**：统一前台服务、四类来源执行器、
    旧队列迁移、staging 续用/失败保留/取消清理均完成；真机验证了 v4→v8 迁移、
    目录/sidecar 升级、服务执行与保存的 Running 任务恢复。
  - [x] **Phase 3 — 标签/作者服务**：Wiki `other_names` 映射、tag 外部 id 与 alias
    状态、改名/合并、映射缓存、Danbooru artist/urls 拉取和按 Pixiv userId 匹配。
    **2026-12-29 完成**：`source_tag_mapping` schema v9、`TagSyncService`、
    `TagMaintenanceService`、`ArtistSyncService`、收藏 alias 解析与全部服务测试完成。
  - [x] **Phase 4 — Pixiv 单帖下载/更新**：`core:pixiv`、WebView Cookie、Ajax、
    original 下载、统一队列接入、唯一内容集合、更新锚点、失败/重复/ugoira 门槛。
    **2026-12-29 完成**：`PixivGalleryImporter`（唯一内容/页序/来源+canonical 映射/
    tagging_origin）、`PixivGalleryDownloader`（all-or-nothing/staging 续用）、
    `PixivUpdatePolicy` + `PixivWorkUpdater`（锚点/metadata-only/全量哈希/强制核对）、
    `GalleryWorkCommitter`（追加保留旧 sidecar files）、统一队列
    `PixivIllustTaskExecutor`（WebView Cookie、TagSyncService 映射）、采集页
    `LinkAnalyzer`/`CollectSites`/`PixivDirectScreen` 与导入首页入口；自动化测试
    覆盖 107 页、失败无 Work、重试不重复、替换补新图、重复折叠和 ugoira/小说拒绝。
    设备 DB 已迁移到 v9；真机已实测 107 页下载、失败恢复、缩略图/查看器和统一队列
    多任务场景。
  - [x] **Phase 5 — 作者中心**：本地关注名单、作者页/筛选、已有 Danbooru 回填、
    作者重新匹配 UI、组合/多 artist 边界。**2026-12-29 完成**：
    `FollowedArtistStore`（`artists/followed.json`）、`AuthorsScreen`/`AuthorDetailScreen`
    （Danbooru 作品与 Pixiv 本地补充分源）、`ArtistBackfillService`
    （artist 标签→精确唯一 artist id，多 artist 全绑定，manual 保留）、Work 详情
    `AuthorMatchScreen`（按 Pixiv userId 直查 artist_urls、确认后写 work_artist 与
    sidecar artists[]，不重新下载）；相关后端/UI 测试与 APK 构建通过。
  - [ ] **Phase 6 — 训练数据导出（接下来进行）**：导出格式、caption 组织、
    AI 生成判定来源、哈希去重、按作者切分和训练前视觉近似重复检查；具体方案由用户
    进一步说明。

## 候补 / 可延迟

- [ ] **从其它位置导入收藏备份**：v1 只能从手机 `Nexus/backups/` 列出
  `favorites-*.json`（系统文件选择器没有显示 JSON 文件）。以后可加系统文件选择器或
  从其它目录导入；当前功能可用。
- [ ] **USB 备份自动推送回手机**：`backup_library.py restore` 目前只恢复到 PC 上空目录，
  尚未实现自动 push 回手机。

## 暂停 / 不排期

- 手机端「桌面打标」入口（M1）与 `ai_tagging` 表设计：2026-12-20 用户改主意，暂停、不排期；
  手机不再上传图片给 PC 计算。旧 M0 服务仅作历史/备用保留。
- [ ] **非 Danbooru 来源的统一用户标注层抽象（需求设计中，暂停实现）**
  用户提出把问题从“给 Pixiv 的每个 Asset 打标签”提升为通用抽象：所有非 Danbooru
  来源（Pixiv、nhentai、e-hentai、本地相册导入等），以及没有外部来源的本地作品，
  都应能用同一套用户自定义标签/元数据来管理，并由用户按作品或图片决定是否使用、
  使用 Work 级还是 Asset 级、是否自定义字段；而不是绑定到某个站点。
  现有基础：`Work` 已是内部 UUID 容器，`work_source` 只为有外部来源的 Work 记录
  来源元数据；标签断言在 `tagging`，其中 `source=manual` 已与来源原始标签分离；
  gallery sidecar v3 已有 Work 级 `user_tags[]`，Danbooru post sidecar 尚无
  `user_tags`，Asset 级用户标签也没有统一持久化位置。
  需要继续明确：
  - 用户标签复用 canonical `tag` / `tagging(source=manual)`，还是支持完全自由文本
    的独立用户标签/分类体系；
  - Work 级与 Asset 级标签的搜索语义（例如任一页命中、还是同一页同时命中多个标签），
    以及搜索索引/物化投影方案；
  - 用户元数据的持久化：嵌入各来源 sidecar、独立的 Work 级用户 sidecar，还是统一
    用户数据目录；需覆盖文件夹型 gallery、扁平 Danbooru post、本地单图/多图；
  - 数据库重建时如何恢复用户数据，以及来源元数据保持不可被用户编辑污染。
  这与暂停的「桌面打标 M1 / AI 自动打标」是不同需求；等抽象和需求确认后再设计实现。
- [ ] **第二轮 LoRA 的后续验证（暂缓，2027-01-01）**
  用户目前未发现明显问题，至少人物形象正确；多个 seed、姿势、场景下的角色稳定性，
  以及发色/发型标签可控性验证暂缓，后续有需要再继续。
  记录见 [训练环境记录](../../nexus-companion/docs/training-environment.md)。

## 已完成（入口）

已完成功能的“怎么用 / 为什么这样设计 / 如何验证”不再混在本文件里，见：

- [Android 功能总览](features.md)
- [收藏 / Danbooru 账号 / 同步 / 核对设计](spec/favorites.md)
- [规格目录](spec/README.md) · [ADR 决策日志](decisions.md)
- [旧 Todo 归档](todo-archive-2026-12-21.md)（保留逐项实现与真机验证记录）
- 多来源 gallery（e-hentai / nhentai）第 1–5、7 步已完成；torrent 下载入口已取消
  （2027-01-01），参见 [spec/multi-source-gallery.md](spec/multi-source-gallery.md)。
