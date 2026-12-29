# TODO / 待办

> 更新：2026-12-29 · **这里只记录未完成、暂停或未排期的事项。**
> 已完成的功能、设计理由和验证记录见 [功能总览](features.md)、[规格目录](spec/README.md)；
> 2026-12-21 之前的完整工作台记录已归档在
> [todo-archive-2026-12-21.md](todo-archive-2026-12-21.md)。

## 当前待做

- [ ] **Danbooru 作者中心与 Pixiv 补充采集（Phase 0–5 完成，Phase 6 暂缓）**
  设计基线见 [spec/artist-supplement.md](spec/artist-supplement.md) 与
  ADR-AND-039（2026-12-29）。覆盖单帖 Pixiv 下载、作者实体/匹配、Pixiv→Danbooru
  标签映射、gallery 两层分桶、sidecar v3、破坏性数据库重建、统一下载队列和训练
  数据方向。Phase 1–3 已完成干净 schema、sidecar v3、统一队列、标签映射/alias/
  合并和作者资料/匹配服务；Phase 4 已完成 Pixiv 入库/更新/统一队列/采集 UI；
  Phase 5 已完成关注名单、作者页/来源分区、Danbooru artist 标签回填、作品重新匹配
  作者与 sidecar artists[]；Phase 6 训练导出暂缓。Phase 4 的真机 Pixiv 下载 UI
  烟测受设备锁屏 PIN 限制待复验。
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
    设备 DB 已迁移到 v9；真机 Pixiv 下载 UI 烟测待解锁复验。
  - [x] **Phase 5 — 作者中心**：本地关注名单、作者页/筛选、已有 Danbooru 回填、
    作者重新匹配 UI、组合/多 artist 边界。**2026-12-29 完成**：
    `FollowedArtistStore`（`artists/followed.json`）、`AuthorsScreen`/`AuthorDetailScreen`
    （Danbooru 作品与 Pixiv 本地补充分源）、`ArtistBackfillService`
    （artist 标签→精确唯一 artist id，多 artist 全绑定，manual 保留）、Work 详情
    `AuthorMatchScreen`（按 Pixiv userId 直查 artist_urls、确认后写 work_artist 与
    sidecar artists[]，不重新下载）；相关后端/UI 测试与 APK 构建通过。
  - [ ] **Phase 6 — 训练数据导出（以后）**：格式、caption、AI 生成判定、哈希去重、
    作者切分和训练前视觉近似重复检查。

- [ ] **多来源画廊数据模型（e-hentai / nhentai）**
  设计已冻结（2026-12-28）：来源中立的 `/Nexus/gallery/<workId>/`、`work_source` 多来源
  元数据、`asset.file_source_site` 与来源内去重、`work_source_tag`、`work_asset.position`
  及现有 nhentai 目录/data 迁移。**施工前先读**
  [spec/multi-source-gallery.md](spec/multi-source-gallery.md)；施工完成：第 1–5、7 步
  已完成（2026-12-28）；第 6 步 torrent 暂缓（仓库没有现有 BT sidecar/引擎，用户决定先做
  第 7 步 UI 收尾）。
  施工顺序（2026-12-28 确认）：
  - [x] **1. Schema + 数据迁移基础**（2026-12-28 完成：schema v4、来源内资产身份、
    gallery 目录与旧 nhentai 迁移、sidecar v2、position 回填与唯一索引）
    `work_source` / `work_source_tag` / `asset.file_source_site` / `work_asset.position`，
    来源内唯一键与 `findByHash(fileSourceSite, hash)`，`/Nexus/gallery/<workId>/` 与
    sidecar v2，迁移现有 nhentai 目录与数据。
  - [x] **2. 手动导入 / 元数据附加**（2026-12-28 完成：findBySource 走 work_source、
    nhentai 导入写 work_source_tag、WorkSourceMetadataService 支持给已有 Work 追加
    另一来源 metadata+tags 且冲突拒绝/幂等、旧 nhentai Import 标签已回填
    work_source_tag；UI 添加来源入口归第 7 步）
  - [x] **3. nhentai 直接下载**（2026-12-28 完成：NhentaiGallery.pages 暴露完整图片 URL；
    NhentaiDirectDownloader 下载到 `.nexus-staging` → GalleryImporter → Organizer 统一
    gallery 目录；导入首页新增「nhentai 直接下载」入口）
  - [x] **4. e-hentai / exhentai 元数据适配器**（2026-12-28 完成：新增 core:ehentai；
    e-hentai/exhentai URL 解析、HTML gallery 元数据/标签 namespace/完整分页页列表、
    cookie 注入客户端与 Keystore 加密 cookie 存储、EhentaiMetadata 映射到
    WorkSourceMetadataService；第 5 步已补页面下载与 Cookies UI）
  - [x] **5. e-hentai 页面直链下载**（2026-12-28 完成：单页 #img 解析与
    EhentaiClient.openImage 不带 cookie 下载；EhentaiGalleryDownloader 下载到
    staging → EhentaiGalleryImporter → Organizer 共享 gallery；exhentai 同
    e-hentai/gallery/gid；UI 入口与 Cookies 设置对话框）
  - [ ] **6. torrent 下载入口（暂缓）**
    2026-12-28 检查：仓库没有 `bt/`、服务或任何 BT 代码，只有 bittorrent.md 设计；
    “复用现有 BT sidecar”的前提不存在。用户选择先跳过，后续需单独决定 BT 引擎方案。
  - [x] **7. UI 收尾**（2026-12-28 完成：WorkSummary 带多来源、来源筛选按多值 OR、
    卡片/详情/元数据浮层多来源徽标；查看器元数据浮层新增「添加来源 / 关联元数据」入口，
    支持粘贴 nhentai 或 e-hentai/exhentai URL → 抓元数据 → WorkSourceMetadataService
    attach，成功刷新详情，冲突/登录失败有提示；保留已有多来源错误重试）

- [ ] **LoRA 训练续训 API / UI（Companion）**
  每 epoch 的 `-state` 目录已由 `--save_state` 保存，但还没有从指定 state 恢复训练的
  API/UI 入口。现有的启动、实时日志/进度、checkpoint、取消、状态文件都已可用；
  续训仍应走同一套 caption 全部确认、预检、GPU 租约与卸载 Tagger 的约束。
  设计见 [LoRA 导出与训练设计](../../nexus-companion/docs/lora-workflow-design.md)。

- [ ] **第二轮 LoRA 的后续验证**
  当前基线的用户初步反馈是“效果非常不错”。还需要继续验证多个 seed、姿势、场景下的
  角色稳定性，以及用 `red hair`、`short hair` 等标签改变发色/发型的可控性。
  若不够，再决定是否增加高质量发色/发型变体图或做第三轮训练。
  记录见 [训练环境记录](../../nexus-companion/docs/training-environment.md)。

## 候补 / 可延迟

- [ ] **从其它位置导入收藏备份**：v1 只能从手机 `Nexus/backups/` 列出
  `favorites-*.json`（系统文件选择器没有显示 JSON 文件）。以后可加系统文件选择器或
  从其它目录导入；当前功能可用。
- [ ] **USB 备份自动推送回手机**：`backup_library.py restore` 目前只恢复到 PC 上空目录，
  尚未实现自动 push 回手机。
- [ ] **Chrome 插件自动抓 Pixiv**（可选、后置）：见
  [pixiv-danbooru-flow.md](../../nexus-companion/docs/pixiv-danbooru-flow.md)；
  目前仍由 PC 手动下载/打标，不阻塞现有流程。

## 暂停 / 不排期

- 手机端「桌面打标」入口（M1）与 `ai_tagging` 表设计：2026-12-20 用户改主意，暂停、不排期；
  手机不再上传图片给 PC 计算。旧 M0 服务仅作历史/备用保留。

## 已完成（入口）

已完成功能的“怎么用 / 为什么这样设计 / 如何验证”不再混在本文件里，见：

- [Android 功能总览](features.md)
- [收藏 / Danbooru 账号 / 同步 / 核对设计](spec/favorites.md)
- [规格目录](spec/README.md) · [ADR 决策日志](decisions.md)
- [旧 Todo 归档](todo-archive-2026-12-21.md)（保留逐项实现与真机验证记录）
