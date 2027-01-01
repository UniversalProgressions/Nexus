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
## Work / Pool（已完成）

- [x] **Work / Pool / Asset 重构（已完成，真机验证 2027-01-01）**
  规格见 [spec/work-pool.md](spec/work-pool.md)。当前进度：Phase 0 规格与迁移夹具
  已建立；sidecar v4、用户数据备份 v1、local hash store，以及旧 v3 / Danbooru post
  → v4 的纯转换器已实现并通过 `:core:importer:test`；schema v10/11 已增加 Pool/用户层/
  Pool 来源 artists 表与仓库，用户数据备份导出/恢复服务已实现。旧库只读迁移规划器已能
  分类 Work/Pool、生成用户层备份条目并报告 page_count、Asset 多 Work 等阻塞项；
  影子迁移写入器已能把旧多 Asset Work 写成新 Pool（保留旧 Work），并验证可重试。
  Pool 搜索只读查询与 Asset 管理统计查询也已实现；Work↔Asset 约束、影子数据最终化
  以及导入路径切换均已完成。Library 已接入 Work / Pool / Assets 三个模式入口；
  Pool 搜索页和 Asset 展示/筛选页首版已实现并通过 app 单测与 debug APK 构建；Pool 搜索
  已改为与 Work 页一致的右下角悬浮按钮 + 全屏浮层，应用后仅在已有筛选时显示摘要 chips；
  用户 Pool
  后端已支持创建、改名、引用式增删成员和删除，UI 已接入创建、改名、添加/移出成员与
  删除确认。Asset 页已接入“创建 Work”（同步写 Work sidecar）和“加入用户自定义
  Pool”；本地多图 Pool 已支持按 local-only 去重复制来源 Asset 到 local hash store
  （来源 Asset/Work 不动，本地副本从裸 Asset 开始）。来源 Pool v4 sidecar 写入器和
  单图 Work v4 sidecar 写入器已实现；“规划→影子 Pool/Work→写 Pool 与 Work sidecar”
  的迁移编排已通过测试，并已接入应用启动后的后台一次性执行（成功才写完成标记；阻塞或
  sidecar 错误下次启动可重试，不删除旧数据）。已新增单 Work 影子同步入口，并接入
  LibraryOrganizer 与 GalleryWorkCommitter：Pixiv、nhentai、e-hentai 等导入/更新在整理
  完成后会创建或刷新来源 Pool 并写出 v4 sidecar；Danbooru post 导入仍直接写 Work v4。
  Danbooru pool 导入成功后按 ordpool 顺序写来源 Pool、来源 metadata/tags 与
  `.nexus-pool.json`；重复导入会刷新成员与来源层，保留用户层。本地导入已实现：
  单文件进 `Nexus/local` 并创建 Work 与 Work v4 sidecar；多文件默认只建裸 Asset，可显式
  创建 DB-only 本地用户 Pool；只与 local 域按 SHA-256 复用，跨来源不合并。导入首页已
  新增“本地媒体导入”入口与独立页面。新增 WorkAssetFinalizer 作为最终化清理工具：
  分析旧 Work→Pool 投影、合并旧 Work 用户层后删除投影 Work，存在阻塞时零修改；本地多图
  旧 Work 的影子 Pool 已修正为 DB-only 用户 Pool（不写 sidecar）。该工具已接入启动后台
  迁移的第二阶段（独立完成标记 work_pool_finalization_v1）；只有最终化验证通过后才安装
  `work_asset(work_id)` / `work_asset(asset_id)` 两个唯一索引（沿用运行时索引回填模式）。
  Asset 管理页
  已接入安全删除（仍属于 Work 或被 Pool 引用时阻塞，只删 Managed 文件、保留 Original
  文件）和用户 Pool 加入/移出（来源 Asset 加入本地多图 Pool 时走 local 复制）；Pool 详情
  页已接入用户 Pool 改名、用户备注编辑、用户标签与用户 artists 编辑（来源 artists 只读
  展示）。Pool 详情页头部已压缩为一行信息（类型 · 来源/用户 · 成员数），编辑操作移到底部
  工具栏；成员卡片复用库页 Work 卡片（裸 Asset 显示“第 N 项 + 来源”），点击成员进入
  `PoolViewer`，按当前显示顺序左右滑动查看。底部工具栏还提供显示排序：默认“Pool 顺序”，
  其余沿用库页的添加时间 / Danbooru 根 ID 排序；排序只改显示与查看器翻看顺序，不改写 Pool
  成员持久化顺序。Pool 查看器在成员有对应 Work 时，底部显示 Work 标题与“元数据”按钮，随
  翻页加载当前 Work 的来源/标签面板（与库页查看器一致）；裸 Asset 成员没有 Work 元数据入口。
  Danbooru 来源 Pool 详情底部另有“更新同步”和“全量核对”：更新同步复用
  统一队列里的 Danbooru 导入任务，拉取远端当前画集，只补下载本地缺失/不完整 post；全部
  成功后用 DanbooruPoolRecorder 更新成员顺序、来源 metadata 与 `.nexus-pool.json`（保留
  用户层；有下载失败时不更新 Pool，再点更新同步会重试失败任务）。全量核对只读拉取远端
  pool 的 `post_ids`，对比本地成员顺序、远端新增/移除、本地完整性与无法映射成员、来源
  metadata，仅报告不下载也不修改本地数据。来源 Work 的用户层仍走旧 Work 详情/作者匹配
  路径。Work 库列表现已排除存在同 id
  Pool 的旧 Work 投影，旧 Work 详情入口会改开
  Pool 详情；迁移前旧 Work 行保留，最终化成功后删除 Pool 投影 Work。多页 Pixiv 的新导入
  与检查更新已切换为 Pool 原生管线（PixivPoolImporter / PixivPoolGalleryDownloader /
  PixivPoolWorkUpdater / PoolGalleryOrganizer），只写来源 Pool 与 `.nexus-pool.json`；
  单页 Pixiv 仍走单图 Work 管线。nhentai/e-hentai 的本地导入和直接下载也已切换为 Pool
  原生的新流程（NhentaiPoolImporter / EhentaiPoolImporter 与对应 Pool direct downloader），
  始终创建 Gallery Pool、不创建多成员 Work；旧 Work 导入器只保留兼容测试/旧路径。
  用户数据备份已接入存储页：导出到 `Nexus/backups/user-data-*.json`；恢复前自动备份当前
  用户层，损坏或 schema 不符的文件在写库前拒绝，恢复结果会列出未解析引用。
  运行时从磁盘恢复现已优先读取 v4 Work/Pool sidecar：重建单图 Work、来源 Pool（成员顺序、
  来源 metadata/tags/artists）、Work 来源父边和 local Work；同目录存在 v4 时跳过旧
  `.nexus.json` 与旧 Danbooru post sidecar，避免重复恢复出多成员 Work，恢复报告会显示
  恢复的 Pool 数。
  已用真机只读副本完成 v9→v11 迁移彩排：13 个旧多图 Work 转成 Pool、5313 个单图 Work
  保留，生成 13 份 Pool sidecar 与 5313 份 Work sidecar，无阻塞/错误；最终化后约束违规与
  Work 子表孤儿的数量均为 0，并通过生产门入口安装最终两个唯一索引。彩排发现并修复了
  SQLite 级联删除未生效时旧 Work 子表残留的问题，记录见
  [work-pool-migration-rehearsal.md](work-pool-migration-rehearsal.md)。
  真机（3e30bd93）已覆盖安装并完成启动迁移：v9→v11，最终化标记与两个唯一索引就位，
  Work 仍为 5313、Asset 仍为 6000、Pool 13；Pool 搜索/详情、Assets 列表与用户数据
  备份导出均已验证；重启后不再重复迁移。
  以下保留实施前冻结的设计背景，施工细节以规格为准。
  已确认的核心抽象：**Work（单图）× Pool（有序分组）+ Asset（媒体内容）**，
  不再用 `Work` 同时笼统表示本子和 post：
  - `Work`：独立单图作品，拥有自己的元数据和标签；可以直接存在，也可以属于一个或
    多个 Pool；Danbooru post、单页 Pixiv illust、本地单图都是 Work；
  - `Pool`：有序分组，拥有自己的元数据和标签；成员是图片，不要求每张图片都有 Work；
    Pixiv 多页 illust、Danbooru pool、nhentai/e-hentai 本子、本地漫画/合集都使用 Pool；
    Gallery 是 `Pool(kind=gallery)` 一类的语义类型，不是额外第四个实体；
  - `Asset`：真正的媒体内容；同一 Work/Asset 可以属于多个 Pool（兼容 Danbooru pool）；
  - 单页 Pixiv illust 特判为单个 Work，不包一层单元素 Pool。

  Pool 标签与 Work 标签完全分离：
  - Pool 级标签（如 Pixiv illust 的来源标签、本子整本标签/Danbooru pool 标签）搜索
    返回 Pool，不自动下发给 Pool 中的图片；
  - Work 级标签搜索只返回 Work，不会返回 Pool；Work 搜索/训练集可以包含属于 Pool
    的独立 Work（例如 Pixiv 某几页被单独提升为 Work）；Pool 本身不作为训练样本；
  - 继续复用 canonical `tag` / `tagging`；Pool 标签需要让 tagging 能表达“某 Pool
    拥有某标签”，倾向增加 `target_kind = pool`（可讨论其他表示），不新建独立 custom
    tags 表，也不污染来源 metadata。

  Work 创建规则（已明确方向）：
  - 仅仅被放入 Pool 不会自动创建 Work；裸图片本身没有独立标签；
  - 一旦用户给某一页加标签（或显式“为这一页创建 Work”/添加独立 metadata），就创建
    该页的 Work，标签挂在 Work 上；这是页级标注的必要载体；
  - AI 批量打标是用户发起、需监看/审核的操作：先预览结果，用户确认后再为被标注页面
    创建 Work 并提交标签；用户可修正/增删；本子页面默认不批量逐页打标，通常仅
    整页插画值得作为训练数据；
  - 旧设计中的 AI `pending` 审核状态是“AI 结果先落库、搜索默认不返回”的遗留前提，
    与当前“确认后才创建 Work/写标签”的流程不一致，是否保留为后续草稿机制待讨论；
  - 一张 Asset 最多一个 Work；多个 Pool 引用同一 Asset/Work 时共享该 Work，删除
    Pool 成员不删除 Work（2027-01-01 确认）。
  - Pool 成员只引用 Asset、不保存 `work_id`；Asset 可选地拥有 0..1 个 Work，
    从 Asset 关联 Work（2027-01-01 确认）；Pool 与 Work 因此保持独立。

  搜索/UI 已确认方向：
  - 库页面分为两个子页：**Work 搜索页**和 **Pool 搜索页**；
  - Pool 搜索只返回 Pool 并显示 Pool 卡片；Work 搜索只返回 Work 并可直接进入训练
    候选；两类结果不混合、不互相兼容；
  - Pool 标签不会进入 Work 搜索，Work 标签不会聚合到 Pool 搜索；
  - 来源型 Pool 和用户 Pool 的用户标签/注释都参与 Pool 搜索；来源型 Pool 的
    来源标签和来源 metadata 也参与搜索；两层分开存储和展示，来源标签不被用户
    标签改写；
  - 库内另设 **Asset 展示/管理页**（不是第三种标签搜索域）：展示所有 Asset 与
    无 Work Asset 的数量，支持筛选和专门管理；因为裸 Asset 不会成为 Work 搜索结果，
    不在 Work 搜索中命中，也不会作为 Pool 搜索结果出现，只能在 Asset 管理页（以及
    所属 Pool 详情）查看和管理（2027-01-01 用户提出）。

  sidecar 布局与迁移已确认方向（2027-01-01）：
  - 两种 sidecar 用不同文件名后缀区分：Pool 使用 `.nexus-pool.json`，Work 使用
    `<完整图片文件名>.nexus-work.json`；旧 `.nexus.json` / Danbooru post `.json`
    只做迁移读取，新写入不再混用；
  - Work sidecar 对所有来源都放在图片旁边；文件夹式 Pool（nhentai/e-hentai/
    exhentai、Pixiv）的 Pool sidecar 与图片同目录（现有 `.nexus.json` 语义转为
    Pool sidecar）；本地多图不是来源型 Pool，不走这套 sidecar 布局；
  - 本地文件（包括本地单图 Work 与本地多图成员）统一改用 Danbooru 同构的两级哈希目录：
    `Nexus/local/<sha256[0:2]>/<sha256[2:4]>/<sha256>.<ext>`，Work sidecar 仍在
    图片旁（`<sha256>.<ext>.nexus-work.json`），没有 Pool sidecar；本地多图不再使用
    `Nexus/local/<uuid桶>/<poolId>/` 作为媒体容器，Pool 是纯数据库逻辑集合
    （2027-01-01 确认）；
  - **取消全库 Asset 哈希检查（2027-01-01 用户回退）**：导入/移动文件前只按
    SHA-256 检查 `Nexus/local` 这个 local hash store；local 已有同内容 Asset 时
    直接复用、不复制、不移动，local 没有时才导入 local。来源型目录与 local 不做
    跨存储哈希去重；同一内容在来源域和 local 域可以是不同的 Asset，不需要合并；
    本地文件归 local 域，保留当前按 `(file_source_site, content_hash)` 区分的
    身份规则；
  - 本地导入时，local hash store 已有同内容则复用、不复制、不移动；local 中没有
    且文件是无来源本地文件则移入 local；来源型目录内容是否复制进 local 待确认
    （不做跨存储自动去重）；
  - 本地文件默认彼此独立，不根据目录或导入批次自动推导 parent/child/sibling；用户
    要建立 parent/child 时，先为端点创建 Work，再在 Work 间建立 `work_edge`；
    siblings 按现有 Danbooru 语义由共同 parent 推导，不单独存一条 sibling 边
    （2027-01-01 确认）；
  - Danbooru：图片保持 hash 分桶，每个 post 图片旁保留自己的 Work sidecar；Danbooru
    Pool 使用独立的 pool 目录存放 Pool sidecar，删除 Pool 不删除成员图片；
  - Work sidecar 与单图/Asset 一对一；Pool sidecar 与 Pool 分组一对多；跨 Pool 引用
    时 Work sidecar 只有一份，Pool 只保存引用；
  - 迁移分类：Pixiv 来源 `page_count == 1` → Work、`> 1` → Pool；nhentai/e-hentai
    永远是 Gallery Pool（即使 1 页）；本地单图 → Work；本地多图导入默认不自动
    创建 Pool；用户可在导入时或导入后选择创建用户 Pool
    （2027-01-01 确认）；
  - 本地多图导入默认不创建 Pool 时，所有成员保持裸 Asset，不自动创建 Work；只有
    用户加页级标签、显式创建 Work 或建立 Work 关系时才创建 Work（2027-01-01
    确认）；
  - 内部 Asset/Work/Pool 使用随机 UUIDv4（`IdFactory.random()`；标签仍用确定性
    UUIDv5）；旧多页 Work 的 UUID 可复用为 Pool id，新页面 Work 新建 v4；旧单页
    Work 保留原 id；
  - 旧 gallery v3 / Danbooru post sidecar 大部分可离线转成新 sidecar，不需重新下载
    图片；Danbooru pool 的成员/顺序当前未持久化，仅对本地已有 pool 证据或用户重新
    导入的 Pool 查询 Danbooru API metadata（不是重新下载图片）；
  - Pixiv 多页 Pool 的 artists 放 Pool；页面 Work 有独立 artists；Danbooru Pool 不
    继承/关联成员 artist，Pool 与 Work 相互独立。

  自定义用户 Pool 与删除语义已确认方向（2027-01-01）：
  - 用户可以创建纯自定义 Pool（无来源套数）；它是频繁变动的用户数据，**不写
    sidecar**，主存储放数据库；仅在备份时序列化到备份目录的 JSON，恢复时重新写回
    数据库；
  - 从 Pool 移出成员只删除成员引用/Pool 元数据，不删除底层 Asset/Work 文件与
    Work sidecar；删除 Pool 本身是另一个明确动作；文件夹式 Pool 若含被其他 Pool
    共享的成员，删除前必须处理引用（拒绝或先解除引用），不能误删共享图片；
  - 用户 Pool 可增删成员 Asset；移出后 Asset/Work/文件均保留；没有 Work 且不再属于
    任何 Pool 的 Asset 成为未归属 Asset，可在 Asset 管理页查看和管理，不会被自动
    重新加入原 Pool（2027-01-01 确认）；
  - 用户 Pool 添加成员时，local hash store 内已有同内容时直接复用、不复制；
    **本地多图 Pool** 加入来源型目录中的图片且 local 无同哈希时，复制文件到
    local hash store，成为新的 local 域 Asset；来源 Asset 及其 Work 保留不动，
    本地副本从裸 Asset 开始，不自动继承来源 Work；自定义 Pool 仍只引用已有
    Asset、不复制文件。移除成员仍只删除引用，不删除文件（2027-01-01 确认）；
  - Danbooru 目录遵循 Danbooru 逻辑：post 图片在 hash 分桶、旁边是 Work sidecar；
    Danbooru Pool 使用独立 pool 目录只放 Pool sidecar，不放图片，删除 Pool 不影响
    图片；自定义 Pool 只存数据库和备份。

  用户数据与 Pool 来源边界（2027-01-01 确认，稍后修订）：
  - 采用方案 A：**所有用户可变数据统一放数据库 + 备份 JSON**：
    - 来源 Work 上的用户标签、用户标题补充、注释等用户 metadata；
    - 来源型 Pool 上的用户标签、用户注释（独立用户层）；
    - 用户 Pool（本地多图、自定义）的标题、标签、注释、成员及顺序；
    来源 sidecar 只保留来源事实和文件结构；现有 gallery v3 的 `user_tags[]` 不再写回
    sidecar，迁移映射已确认（见下）；数据库重建需要恢复用户数据备份，单靠媒体和来源
    sidecar 不再恢复用户层；
  - **来源型 Pool 是“来源层 + 独立用户层”的复合实体**：
    - 来源层（来源身份、来源标签、来源成员及顺序、来源 metadata）只读，只能由
      来源刷新/同步更新；
    - 用户层可增删用户标签、用户注释（以及可选的用户显示标题覆盖），存数据库 +
      备份，不修改来源层；允许在来源 Pool 上加用户标签/注释不等于修改来源 Pool
      的原始信息；
    - 来源 Work 同样保留独立用户层；
  - **来源型 Pool**（Danbooru pool、Pixiv illust、nhentai/e-hentai gallery）与
    **用户 Pool**（自定义 Pool、本地多图）重要程度和可变性不同，领域上必须区分：
    - 来源型 Pool 的来源身份、来源标签、来源成员及顺序是受保护的原始信息，不能由
      用户改写，只能由来源刷新/同步更新；用户只能修改其独立用户层，不能增删来源
      成员或调整来源顺序；
    - 用户 Pool 由用户完全掌控，标题、成员、顺序、标签和注释均可修改；用户可随时
      增删成员 Asset；
    - 可以共用一个 Pool 基础实体/表，但在领域层明确区分来源型和用户型，并分开
      来源层与用户层；用户 Pool 可以引用来源型 Pool 的 Asset，但不改变来源 Pool；
  - 用户 Pool 引用来源型 Pool 时，只引用其 Asset，不把来源 Pool 本身作为嵌套成员；
    提供“加入全部成员”的快捷操作（2027-01-01 确认）；用户 Pool 是独立快照，
    来源 Pool 后续刷新新增成员不会自动进入；
  - 用户 Pool 和本地多图 Pool **都不写 sidecar**（修正前面的“本地多图保留 sidecar”
    方案）；本地多图导入无明确来源，拥有独立于来源型 Gallery 的存储空间，
    采用 `Nexus/local/<sha256[0:2]>/<sha256[2:4]>/` 哈希存储；其 Pool 元数据和
    成员关系仅存数据库，通过备份 JSON 恢复；
  - 自定义 Pool 和本地多图 Pool 都是纯逻辑集合、没有自己的媒体目录；媒体由各自的
    AssetLocation 管理；二者都是用户 Pool、都没有 Pool sidecar；
  - 删除来源型 Pool 时，其独立用户层中的标签和注释随 Pool 一起删除（2027-01-01
    确认）；
  - 旧 gallery v3 的 `user_tags[]` 迁移按已确认映射：多页来源 Pool → 同一 Pool 的
    用户层；单页 Work → 该 Work 的用户层；Danbooru post 数据库中的 manual 标签 →
    Work 用户层（2027-01-01 确认）。

  仍需继续讨论/设计：
  - Pool 的有序成员关系（成员为 Asset，Asset 可选地有 Work）、跨 Pool 共享后的
    创建/解除/删除生命周期（成员只引用 Asset、成员移出不删 Work 已确认，删除规则
    仍待细化）；
  - 两种 sidecar 的具体字段结构与文件命名（Pool sidecar 有序成员/来源 metadata/
    来源标签/来源 artists；Work sidecar 单图来源/来源 tags/来源 artists）；
  - 历史重复迁移：回退全库哈希后，跨来源同内容继续按来源域保留为不同 Asset，
    不再要求合并；仍需处理已有同一 Asset 的多个物理位置，以及旧 `work_asset`
    允许多个 Work 引用同一 Asset 与新模型每 Asset 最多一个 Work 的迁移；
  - “导入时创建本地用户 Pool”的默认标题（建议文件夹名/本地合集）、成员顺序（建议
    自然文件名排序）、重复哈希成员是否纳入，以及失败语义（建议先全量预检，文件
    导入成功后再建 Pool；中途失败保留已导入 Asset、不自动回滚已移动文件）；
  - Asset 管理页的布局、筛选维度与操作（无 Work / 未归属 Asset 的数量口径、提升为
    Work、加入/移出用户 Pool、删除 Asset 等）；
  - 文件夹式 Pool 被其他 Pool 共享引用时的删除/移出规则（不能误删仍被别的 Pool
    引用的图片/Work；考虑拒绝删除或先解除引用）；
  - Danbooru 旧 pool 的“本地已知 pool 证据”具体来源（旧 pool sidecar/目录、旧导入
    记录/队列 URL，还是用户重新导入/手动触发）；
  - 作者关系、来源 metadata、训练导出（Work-only）的边界；
  - 哪些历史数据迁移为 Pool、哪些保留为 Work；现有单页/多页 Pixiv、nhentai、
    e-hentai、Danbooru pool 的具体迁移规则；现有 v3/post sidecar 大多应可离线
    重写，不需重新下载图片；Danbooru pool 的成员/顺序当前没有持久化，若要恢复旧
    pool 可能需查 Danbooru API metadata（不是重新下载图片）。
  这与暂停的「桌面打标 M1 / AI 自动打标」是不同需求；具体搜索、schema、迁移和
  UI 按 [spec/work-pool.md](spec/work-pool.md) 推进。

## 其他暂停 / 不排期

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
