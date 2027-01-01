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
- [ ] **作品语义类型与用户标注层（需求设计中，暂停实现）**
  已确认的核心区别：**不能把“本子/Gallery”和“post 型 Work”当成同一种东西**；
  当前 `Work` 同时抽象两者正是粒度矛盾来源，需要设计明确的语义类型。存储上采用共享
  `work`/asset/tagging 基础加类型字段，还是拆分实体，待后续设计确认；倾向共享存储、
  领域层和 UI 明确区分，避免全局搜索对两套表做 UNION。
  - **Gallery / 本子**（nhentai/e-hentai、本地漫画）：一个本子是一个顶层单位，
    标签/搜索描述整本；**默认不做逐页标签**，避免几百页重复标签污染全局搜索与统计；
  - **Work / post 型**（Danbooru post、Pixiv illust、本地单图或用户分组）：
    顶层标签描述这个 post；Danbooru 单图 Work 的标签即图片标签；
    **Pixiv illust 的多页作品不能只做 Work 级标签**：来源 metadata/tags 虽然是
    illust 级，但不保证符合每一页内容，因此需要每张图片可单独打标签（Asset 级用户/
    未来 AI 标签），同时保留 illust 级来源 metadata；
  - 本地数据由用户决定导入单位/类型；单图可以作为 Work，漫画文件夹可以作为 Gallery。

  还需要明确：
  - Work 级与 Asset 级标签的搜索语义：搜索返回 Work 还是图片，多个 Asset 标签的 AND
    是同一页同时命中还是任意页面分别命中，以及如何标出命中页；
  - gallery/本子逐页标签保持禁止或默认忽略，不进入默认搜索、标签统计和 caption；
  - 用户标签仍复用 canonical `tag` / `tagging(source=manual)`，不新建独立 custom tags
    表；Asset 级用户标签需要按内容身份持久化（sidecar 需扩展；gallery sidecar v3
    `user_tags[]` 目前只有 Work 级，Danbooru post sidecar 也缺用户标签），并保证 DB
    重建可恢复、来源 metadata 不被污染；
  - 训练导出 Phase 6 需要明确：Pixiv 多页是否逐页样本、逐页标签与 illust 级标签如何
    进入 caption；本子默认整本处理。
  这与暂停的「桌面打标 M1 / AI 自动打标」是不同需求；具体抽象、搜索和迁移待后续确认。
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
