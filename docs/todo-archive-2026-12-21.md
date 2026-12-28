# TODO 归档（2026-12-21）

> **历史快照，不是当前待办清单。** 本文件原样保存清理前的 Todo，用于追溯已完成功能的
> 实现与真机验证记录。当前待办见 [todo.md](todo.md)；当前功能见 [features.md](features.md)。
> 原文档时间：2026-12-20（后续有追加）。

> 状态：2026-12-20 · 跨会话的待办与未决问题。**定下来的决定要转进 [decisions.md](decisions.md) 或对应 spec**，
> 这里只做「下次从哪继续」的清单。

## 0. 当前主线（2026-12-20）：Danbooru 账号 + 收藏标签 + 增量同步

### 0.1 已定决策

**订阅与同步**

1. **收藏单位是一条 Danbooru 查询**，至少支持单标签和多标签的 AND / OR / 括号 / 排除。
   Danbooru 搜索语法：空格 = AND，`or` = OR，`-` = 排除，括号可分组；旧的 `~tag` 仍等价于 OR
   （[help:cheatsheet](https://danbooru.donmai.us/wiki_pages/help:cheatsheet)）。
   查询字符串是唯一权威；`keywords` 只是派生出来供显示/索引的摘要。
2. **第一次收藏：全量下载全部历史匹配**。
3. **之后的默认增量用 `search[updated_at]` 游标**：既追新上传，也抓旧帖后来补标签/改标签。
   不用 `id:>` 作为唯一判断（它只追新 ID，会漏旧帖补标签）。`updated_after` 时间边界留一点重叠，
   避免同一秒或扫描期间更新的帖子被漏掉。
4. 第一次全量成功后才建立游标；之后每次增量/下载的**失败项单独保留并重试**，不能因为游标推进而丢失。
   失败的帖子不会再有新的 `updated_at` 变化。
5. **全量核对保留为手动/低频操作**：只报告「新增 / 变化 / 服务器不再返回」的差异，不自动删本地；
   不因 Danbooru 删除、隐藏或移到高级会员可见而删除或标坏本地作品。本地是收藏 + 归档，不是服务器可见性的镜像。
6. 临时标签搜索仍然默认全量；只有保存过的收藏/同一查询已有游标时才走增量。
   预览结果应在入队后复用，避免现在「预览完整翻一遍 + 确认后再翻一遍」的重复请求。

**收藏数据与存储**

7. 本地路径：`/storage/emulated/0/Nexus/favorites/<uuid>/`，每个收藏一个稳定 UUID 目录：
   - `meta.json`：机器状态；
   - `note.md`：用户写的 Markdown 描述和链接，可在其他 Markdown 工具中直接读写。
8. `meta.json` 的 `schema: 1` 至少包含：`id`、`site`、`title`、`query`（完整 Danbooru 查询字符串，唯一权威）、
   `keywords`（派生）、`createdAt`、`updatedAt`、`sync`（`lastSyncedAt`、`updatedAfter`、`lastFullCheckAt`、
   待重试项）。时间统一为 UTC ISO-8601。可选 `keywordCategories`：tag → wire 名
   （character / artist / copyright / general / meta）的分类缓存；旧文件缺省为空。
9. `note.md` 不保存机器状态；标题/查询/游标只在 JSON。Markdown 链接用
   `nexus://collect/danbooru?tags=...` 跳回采集/导入页面，应用只接受白名单 scheme；URL 参数要编码。
10. **文件为权威，SQLite 只做缓存**：可扫描 `favorites/*/meta.json` 重建；不需要共享大索引；
   备份/导出必须包含整个 `favorites/`。`favorites/` 内不要放封面/媒体文件——库恢复扫描会把可见目录里的
   图片/视频当成无 sidecar 的散装文件。若以后要封面，放隐藏目录或引用已有作品。
11. **Markdown 渲染选型：`com.mikepenz:multiplatform-markdown-renderer`**（用户已确认，见
    <https://github.com/mikepenz/multiplatform-markdown-renderer>）。编辑坚持纯文本输入 + 预览，
    不做所见即所得；可选语法高亮/工具栏。当前项目 Kotlin 2.2.10，因此使用 **0.38.0**
    （0.43+ / 0.46 用 Kotlin 2.4 发布，当前编译器读不了）；接入 core + m3 模块。

**Danbooru 账号**

12. 认证是 **HTTP Basic**：`Authorization: Basic base64(<Danbooru 用户名>:<API key>)`，不是 Bearer，也不是单字段 token。
    - API key 名字：`Nexus-Readonly`，权限只读。当前所有需求都是读取，只读 key 足够；不要走写入接口。
    - **API key 密钥不能写进仓库、文档、日志、Markdown、sidecar 或导出的 favorites**；只存应用私有加密存储
      （Android Keystore），只发给 Danbooru API 的源站，不给 CDN / 镜像站。
    - 登录需要 **Danbooru 用户名（login）** + API key；API key 本身不够。2026-12-20 已验证
      `ada258` + 只读 key：`/profile.json` 200，`Member`，账号已保存到手机的应用私有加密存储。
13. 搜索标签数量限制：匿名最多 2 个普通标签，普通登录用户最多 3 个，Gold 及以上无限。
    `rating:` / `id:` / `date:` / `order:` 等免费 metatag 不计入。收藏多标签组合前必须解决登录
    （复杂查询还可能需要 Gold）。当前账号 `ada258` 是 `Member`（level 20），所以普通标签上限仍是 3。
    登录不会改变 1 req/s 礼貌速率或每页 200 条上限。

### 0.2 下一步（按顺序）

- [x] **Danbooru 账号登录**
  - [x] 用 `ada258` + 只读 key 请求 `GET https://danbooru.donmai.us/profile.json` 验证 Basic 头：
    200，`Member`；真机登录保存并重启后仍显示「已保存账号：ada258」（2026-12-20）
  - [x] Android Keystore 加密保存「用户名 + API key」；退出登录清除；不进备份/导出的库文件
    （`DanbooruAccountStore`；2026-12-20）
  - [x] `DanbooruClient` 支持动态 authorization（登录后不重启也生效）；认证 Header 只给 API 源站
    （`DanbooruAuthTest` 覆盖，2026-12-20）
  - [x] 下载页右上角「Danbooru 账号」入口：用户名 / API key、「测试并保存」显示 profile 名字与级别、
    登录状态、退出登录；真机用 `ada258` 验证通过并重启后仍保留（2026-12-20）
- [x] 标签超限提醒：识别 Danbooru 的 422 `PostQuery::TagLimitError`，从响应中取上限数字；
  预览对话框显示「普通标签超过当前账号上限（最多 N 个）…可能需要 Gold」，不再只是 `HTTP 422`。
  真机用 4 个标签的搜索链接确认提示；`DanbooruTagLimitTest` 覆盖（2026-12-20）
- [x] 收藏 v1 数据层：`favorites/<uuid>/meta.json` + `note.md` 的读写、schema 校验、扫描重建
  （`FavoriteStore` + `FavoriteStoreTest`，2026-12-20）
- [x] 收藏 UI v1：库页顶栏「收藏」入口；列表、新建、编辑、删除；标题 + 查询 + Markdown 备注；
  纯文本编辑 / Markdown 预览；真机走通创建、回填、改查询后关键词/updatedAt 更新、删除清理
  （`FavoritesViewModel`、`FavoritesScreen`、`FavoriteEditScreen`，2026-12-20）
- [x] 单标签分类徽标：本地 `TagRepository` 优先，词表没有时只读查 Danbooru `/tags.json`；
  结果缓存到 `keywordCategories`（不改 `updatedAt`），列表显示「角色 / 作者 / 作品 / 通用 / 元数据」。
  真机验证两条实验收藏都显示「角色」；`DanbooruTagLookupTest` + `FavoriteStoreTest` 覆盖（2026-12-20）。
  当前两个样本的真值：`kotobuki_mayuki` = character，`kotobuki_hisako` = character。
- [x] 复合查询逐关键字分类：从 `keywords` 逐个解析真实标签名（`-comic` → `comic`，
  `~tag` → `tag`），分别解析并在列表中用 FlowRow chip 展示「徽标 + 关键字」；metatag
  （如 `rating:`）直接标「元数据」，运算符/or 不查询。真机用临时
  `kotobuki_mayuki or kotobuki_hisako` 收藏验证两个关键字各显示「角色」、两个分类写入
  `keywordCategories`，随后删除临时收藏（2026-12-20）；`FavoriteStoreTest` 覆盖。
- [x] **收藏 UI 后续（2026-12-20）**：
  - [x] 从库的标签筛选（AND）点「收藏标签查询」→ 新建收藏预填 `tags.joinToString(" ")`
    （本地标题关键词不属于 Danbooru 查询，不带入）；单普通标签默认预填标题，复杂/排除查询不猜标题。
  - [x] Danbooru 导入页搜索链接预览（`DanbooruSearchRef`）新增「收藏此查询」，
    预填 URL 解码后的完整 tags 查询；预览不会自动入队或保存。
  - [x] `Route.FavoriteEdit(presetQuery)` 用 `favorite-new:` + URL 编码保存预填查询，
    旧 `favorite-edit` / `favorite-edit:<id>` 编码保持兼容。
  - [x] 收藏列表新增按标题或 Markdown 备注的本地搜索框；不区分大小写，空结果可一键清除。
  - [x] `FavoriteTextTest`、`RouteStackTest` 覆盖；`./gradlew test :app:assembleDebug` 通过。
    真机验证：收藏列表搜索 `hisako` 只剩 Hisako、无匹配有提示；库标签 `kotobuki_mayuki`
    筛选 → 收藏标签查询 → 编辑页标题/查询都已预填；Danbooru 搜索预览（242 张）→
    收藏此查询 → 编辑页预填。验证全程未保存（favorites 目录仍为 2 条），筛选已清除。
- **后续实验样本（2026-12-20，用户指定）**：`kotobuki_mayuki`（245 个作品）和
  `kotobuki_hisako`（793 个作品），已分别创建为收藏（note 为空）；两条都已首次同步。
  后续首次全量、`updated_at` 增量、失败重试和全量核对都用这两个收藏验证，不要另造测试收藏。
- [x] 同步引擎 + 前台服务（真机已验证首次/增量/新增下载/失败重试）：
  - [x] `DanbooruClient.searchPosts(updatedAfter=...)` 发送
    `search[updated_at]=>=游标`；全量搜索不带此过滤（`DanbooruIncrementalSearchTest`）。
  - [x] `FavoriteSyncEngine`：首次全量 / 之后增量；本地已完整的内容不重复下载；
    用现有 `DanbooruTreeImporter` 写库，普通导入与收藏同步共用 `DanbooruPostDownloader`；
    失败时只写 `pendingPostIds`，不推进 `updatedAfter`/`lastSyncedAt`，下次同步重试；
    全部成功后才推进游标，游标取服务器 `updated_at` 最大值并规范化为 UTC
    （`FavoriteSyncPolicyTest`）。首次为空结果用本次时间建立游标。
  - [x] 收藏卡片加「开始同步 / 检查更新」按钮、进度与失败提示；同一时间只跑一个同步任务。
    真机验证按钮/进度正常；随后真实同步见下。
  - [x] **真机首次全量（kotobuki_mayuki，2026-12-20 13:18）**：Danbooru 返回 245 条，
    其中 4 条没有 `file_url` 被过滤，241 条可下载；本地 DB 本来已有全部 241 条（tagging=241），
    所以本次跳过 241、没有新增媒体文件、无失败。meta 写入
    `updatedAfter=2026-12-20T02:55:11Z`、`lastSyncedAt=2026-12-20T05:18:08Z`、
    `lastFullCheckAt=2026-12-20T05:18:08Z`、`pendingPostIds=[]`。
  - [x] 紧接着点「检查更新」：`lastSyncedAt` 更新为 `2026-12-20T05:19:03Z`，
    `updatedAfter` 保持 `02:55:11Z`，仍无新文件和失败；确认走增量且不会回退。
  - [x] **Hisako 真实首次全量（2026-12-20）**：前台服务首次运行下载到 `26/715` 后，强制停止进程；
    私有队列 `favorite-sync-queue.json` 仍保留 hisako id，`updatedAfter` 仍为 null；
    重新打开收藏并启动后从已下载文件去重续跑（界面显示 `0/682`），未重复下载。
  - [x] **真实失败与重试**：同步结束时有 2 个作品失败（`pendingPostIds=[12768154,12766399]`），
    `lastSyncedAt`/`updatedAfter`/`lastFullCheckAt` 均为 null，界面显示「有 2 个作品下载失败，
    游标未推进；再次同步会重试失败项」。再点同步只处理 `1/2 → 2/2` 缺失项；
    完成后 `pendingPostIds=[]`、`updatedAfter=2026-12-20T04:26:54Z`、
    `lastSyncedAt=lastFullCheckAt=2026-12-20T05:55:26Z`；界面两条都显示「已同步」。
  - [x] 前台服务：`FavoriteSyncService`（manifest `foregroundServiceType=dataSync` + 
    `FOREGROUND_SERVICE_DATA_SYNC` 权限）；通知渠道 `favorite_sync` 显示「正在同步 done/total」；
    首次点同步会请求 `POST_NOTIFICATIONS`（真机确认权限框 → 允许 → 出现进度通知）。
    服务结束自动 `stopForeground` + `stopSelf`。
  - [x] 进程恢复：`FavoriteSyncQueueStore`（`files/favorite-sync-queue.json`）在开始时持久化 id，
    完成/出队后移除；服务 `START_STICKY`、`onCreate` 恢复加密凭据缓存。
    强制停止后手动重新点同步可续跑；系统自动重启路径未单独验证（force-stop 会禁掉自动重启）。
  - [x] **小米锁屏冻结（需系统设置，已复测通过）**：`PARTIAL_WAKE_LOCK` 已加（`WAKE_LOCK` 权限）。
    最初 MIUI `greeze` 在锁屏约 11 秒后禁掉 WakeLock（`reason: greeze`），普通 deviceidle whitelist
    无效。用户在手机上手动把 Nexus 省电策略设为「无限制」并允许自启动后（2026-12-20），
    复测：临时移走 20 个 Hisako 已下载作品（.locktest 备份）并临时清空游标，启动同步后
    按 HOME + 锁屏；服务锁屏期间继续，WakeLock 未被禁，无 greeze 日志，下载完成、
    `lastSyncedAt=lastFullCheckAt=2026-12-20T06:04:48Z`、`updatedAfter=2026-12-20T04:26:54Z`、
    `pendingPostIds=[]`；验证后已重新下载的原文件确认存在，40 个 .locktest 备份清零，
    临时 screen timeout/stayon/deviceidle 设置已还原（MIUI 的手动省电设置保留）。
    收藏列表底部保留「省电策略设为无限制并允许自启动」提示和「打开应用设置」按钮。
- [x] 「全量核对」操作（2026-12-20 已实现并真机验证）：
  - [x] `DanbooruClient.searchPostStamps`：`only=id,updated_at,file_url,file_ext` 轻量列表，
    仍按 `file_url + file_ext` 过滤可下载条目；`DanbooruAuditSearchTest` 覆盖。
  - [x] `FavoriteAuditState`（id → updated_at 基准）+ `diffFavoriteAudit`：首次只建基准，
    之后报告新增/变化/不再返回；查询改变时自动清空基准。
  - [x] `FavoriteAuditEngine` + 收藏卡片「全量核对」按钮/报告对话框：每次还报告
    「远端匹配 / 本地存在 / 本地缺失」；只读，不下载、不删除、不修改本地作品；
    无旧基准时不报全部为新增；同一时间只允许一个核对，同步中禁用。
  - [x] `FavoriteAuditTest`（diff、首次基准、基准持久化、改查询清空）、`DanbooruAuditSearchTest`；
    `./gradlew test :app:assembleDebug` 通过；App 已安装。
  - [x] **真机 UI 冒烟（2026-12-20 15:37）**：解锁后对 `kotobuki_mayuki` 做两次全量核对。
    第一次：远端匹配 242、本地存在 241、本地缺失 1（post `12804360`），建立基准；
    第二次：新增 0、变化 0、不再返回 0，本地缺失仍为 1。`meta.audit` 已保存 242 条基准，
    同步游标/`lastSyncedAt` 未变；Danbooru 媒体文件数仍为 6292，无下载/删除。
    控制台/报告均提示「仅报告差异，不删除、不下载、不修改本地作品」。
- [x] **预览复用列表结果（2026-12-20）**：
  - [x] `PreviewCache`：预览成功保存完整 `DanbooruTree`；入队时按规范 key
    （siteRoot + postId/scope、poolId 或规范化 tags）绑定到任务 id，worker 一次性取走；
    取过即清，之后预览别的链接不会影响已确认任务，移除/清理任务会释放占位。
  - [x] 单帖整树的 scope、pool/搜索无 scope 的 key 语义分别覆盖；缓存不落盘，进程重启后的
    队列任务仍重新请求。
  - [x] `PreviewCacheTest` 6 个用例覆盖一次性消费、错 key/丢弃、后续预览不抢、tags 规范化、
    post/pool key 和清理。
  - [x] 真机：`kotobuki_mayuki` 搜索预览约 6.3 秒得到“共 242 张图片”；点「加入下载队列」
    3 秒内直接进入「完成：成功 0 张，跳过 242 张（已存在）」，未再等待一次完整预览；
    随后清除测试队列，队列为空，Danbooru 文件数仍为 6294。
- [x] Markdown 基础渲染接入（0.38.0）+ 纯文本编辑 / 预览（真机确认 **bold** 渲染）
- [x] **Markdown 链接拦截（2026-12-20）**：
  - [x] `NexusMarkdownLinks.kt`：内部只接受 `nexus://collect/danbooru?tags=...`（tags 解码后整体
    URL 编码，生成官方 `/posts?tags=...` 采集 URL）；外部仅放行 http/https；javascript/file/
    content/intent/mailto、未知 nexus 路径、缺 tags、错误编码全部拒绝。
  - [x] `buildNexusCollectSearchLink` 生成规范编码链接（空格/括号/& 等整体编码）；
    `NexusMarkdownLinkTest` 覆盖 round-trip、大小写、多 tags、外部链接和拒绝列表。
  - [x] FavoriteEditScreen 的 Markdown 预览用 `CompositionLocalProvider(LocalUriHandler)` 接入
    自定义处理：内部链接 push `Route.Collect(presetUrl=生成的 Danbooru 搜索 URL)`，外部链接交给
    `LocalUriHandler`/系统（失败 Toast），被拒绝链接 Toast。FavoriteEdit 路由加
    SaveableStateProvider，跳到采集页返回后保留编辑/预览状态。
  - [x] 真机：临时给 Mayuki 的 note.md 加两个 Markdown 链接；点“采集 kotobuki_mayuki”后 Collect
    加载 `danbooru.donmai.us/posts?tags=kotobuki_mayuki`（显示“Danbooru 搜索「kotobuki_mayuki」”），
    按返回仍在 Markdown 预览；点“外部示例”后系统 Microsoft Edge 打开 example.com。测试后
    note.md 恢复为 0 字节，meta.json 未变，收藏数仍为 2。
- [x] 收藏/描述备份（v1，2026-12-20）：
  - [x] `FavoriteBackup`：`Nexus/backups/favorites-<UTC时间>.json`，带
    `format=nexus-favorites-backup`、`schema=1`、`exportedAt`、完整 `favorite.meta`（query、
    keywords、keywordCategories、sync 游标/pendingPostIds）+ `note` Markdown 原文；
    不含已下载媒体、Danbooru 账号或 API key。
  - [x] 收藏页顶栏「导出收藏」→ 写 `Nexus/backups/`；「导入收藏」→ 列出该目录下的
    `favorites-*.json` 并选择；只补缺失 id，不覆盖既有收藏；导入结果用对话框反馈。
  - [x] `FavoriteStore.importIfAbsent` + `FavoriteBackupTest`（round-trip、恢复到空库并重建文件、
    第二次恢复跳过且不覆盖、拒绝错误 JSON/格式/schema）；真机导出文件核对 2 条收藏，
    真机选择同一备份显示「已导入 0 条收藏，跳过 2 条已存在的收藏」。
  - 系统文件选择器（OpenDocument）在当前 MIUI 文件选择器里不列出 JSON，所以 v1 导入走
    `Nexus/backups/` 列表；以后可加「从其他位置导入」。
- [x] **完整媒体库 USB 备份 v1（companion，2026-12-20）**：
  - [x] `android:allowBackup="false"`；不再把 App 私有 DB/加密凭据交给 Android 自动备份
    （当前 DB 没有 collection、手工 tagging；库根的 sidecar JSON 数量与 work 对应，DB 是可重建缓存）。
  - [x] `nexus-companion/backup_library.py`：ADB find 列目录 → 首次整树 `adb pull` → 后续按
    size/mtime 只拉变化文件 → SHA-256 对象池 + 每快照 manifest。
  - [x] 归档模式保留旧快照；镜像模式先提交新快照，再删旧快照、回收无引用对象。
  - [x] 备份前检查 `.nomedia`（缺则拒绝）；manifest 必须包含 `.nomedia`；只排除
    `.nexus-staging/`；不加密；不含 DB/账号。
  - [x] `restore` 可把指定快照恢复成本地目录（校验 SHA-256，目标须为空），尚未实现自动 push 回手机。
  - [x] 6 个 companion 单元测试 + 真机临时小库烟测（首次/增量/恢复/镜像/缺 `.nomedia` 拒绝）
    通过。
  - [x] **真实首次全量备份到 `E:\backup\nexus_data`（2026-12-20 15:15）**：快照
    `20261220T065117Z`，6462 个文件、9.1 GiB；对象池 6461 个对象，SHA-256 内容去重
    1 个重复；`.nomedia` 在 manifest 中，`.nexus-staging` 0 条，所有 manifest 引用对象都存在，
    无缺失、无无引用对象；临时 `.backup-work-*` 已清理。备份未加密、未包含 DB/账号。
- [x] **Companion Web UI：USB 备份 / 恢复（2026-12-20 已实现）**：
  在 `app.py` 的 Gradio 页面追加「Nexus 库备份（USB ADB）」区，选择 ADB 设备、来源库根、
  PC 备份目录、archive/mirror，一键开始备份；后台线程运行，页面每 0.7s 轮询
  `/api/backup/job/<id>`，显示阶段/文件数/字节数/当前路径/错误；完成后刷新快照列表。
  还支持把指定快照恢复到 PC 空目录。`backup_web.py` 提供 `/api/backup/*` 路由和单任务
  `BackupJobManager`；`backup_library` 增加 `progress` 回调（不改变对象/manifest 格式）。
  真机 Web API 验证：启动增量任务，观察到 `scanning → pulling → committing → done`，
  快照 `20261220T074826Z`：6464 文件，pulled 3、reused 6461、objects_written 3；
  设备列表/快照列表 API 正常。Companion 8 个单测通过。Web 页面把设置（目录/模式/序列号）
  存 localStorage。
- [x] **LAN 备份：明确不做**（2026-12-20 用户决定；USB 数据线备份已满足需求）。

## 1. 旧工作台（2026-12-07，保留）

### 1.1 之前记的待办

- [x] **minSdk 30 → 31（为了 AVIF 解码，2026-12-20 已实施）**：
  - [x] `app/build.gradle.kts`：`minSdk = 31`；AGENTS / docs README / platform / decisions
    ADR-AND-005 / ui / handoff 同步更新。
  - [x] AVIF 统一走平台 `ImageDecoder`：`AnimatedImages` 的候选扩展名加入 `avif`，
    封面首帧和查看器都走 ImageDecoder；不再依赖 BitmapFactory 的 AVIF 支持。
  - [x] 没有发现绑定 Android 11 的代码分支需要保留或删除。
  - [x] `AnimatedImagesPathTest` 覆盖 avif/webp/gif 候选识别；`./gradlew test :app:assembleDebug`
    通过；aapt/`dumpsys package` 确认 minSdk=31，安装启动正常。
  - [x] 真机 AVIF 仪器探针：下载 Danbooru post `12709327` 的 AVIF 原图（166,925 字节），
    `AnimatedImages.firstFrame()` 与 `AnimatedImages.decode()` 均成功解码（AndroidJUnitRunner
    `OK (1 test)`）；临时测试与样例已删除，应用数据未动。
- [x] **桌面工具 M0（2026-12-20 已实现并真机验证）**：
  - [x] `nexus-companion/nexus_companion.py` + `nexus-companion.cmd`：
    `serve --serial ... --port 8719`；只绑 `127.0.0.1`，自动选单设备 / 指定 serial；
    启动前执行 `adb reverse tcp:<port> tcp:<port>`，退出时 `--remove`。
  - [x] 每次启动生成 12 位 token 并打印；`/v1/health` 必须 Bearer token（无/错 → 401），
    返回 `{"ok":true,"model":"pixai-tagger-v1.0","device":"cuda|cpu","version":"0.1.0"}`；
    只探测 CUDA 可用性，不加载模型权重；`/v1/tag` 仍为 404（留给 M1）。
  - [x] `test_nexus_companion.py` 6 个用例（鉴权、health 字段、未知 API、serial 选择、
    reverse 参数、空 token）；companion 14 个测试全部通过。
  - [x] 真机链路：`nexus-companion.cmd serve --serial 3e30bd93 --port 8719` → PC 与
    手机通过 `adb reverse` 调 `/v1/health` 均 200（device=cuda），无 token 401，
    `/v1/tag` 404；测试后已停服务、移除 reverse、删除带 token 的日志。
  - 2026-12-20 方向调整：M0 服务代码保留为历史/备用资产，**不再继续扩展手机联动**。
- [ ] ~~手机端「桌面打标」入口（M1）~~ —— **2026-12-20 用户改主意，暂停/不排期**：
  手机不再上传图片给 PC、不再使用 PC 算力，也不需要在手机端看 AI 打标结果。
- [ ] ~~定 `ai_tagging` 表（producer + score）~~ —— 随手机端桌面打标 M1 暂停。
- [x] **PC 本地自动打标 UI —— 已有功能，2026-12-20 用户确认无需新写**：
  - [x] `nexus-companion/app.py` 的 Gradio 页面已经支持：浏览器多选上传图片，或填写本地
    文件夹路径（递归、只读），点“开始打标”后用 PixAI Tagger v1.0 自动识别；
    结果显示每张图的评级、标签表格（名称 / 类别 / 分数）、耗时和原始 JSON；阈值与每类
    最多显示数量可调。输入不限于 Pixiv / X，任何本地图片都可以。
  - [x] **不做精修/审核工作流，不做自动上传 Danbooru**（2026-12-20 用户确认）：
    只负责本地图片自动打标签并展示；用户查看后自行在 Danbooru 网页上传。
  - [x] 启动方式不变：`cd nexus-companion` → `.venv\Scripts\python.exe -B app.py`
（或 `uv run python -B app.py`）→ 打开 `http://127.0.0.1:8719`。
  - 本次确认：现有 Web UI 服务仍可访问（HTTP 200，页面含打标 UI）。

### 1.2 本轮讨论的结论（倾向/确认）

1. **不在手机上跑重模型**：PixAI v1.0（486M/1008²）手机 GPU 估算 5–20 s/张；
   PC 的 V100（fp16，batch 4）实测 **0.28 s/张**（见 [spec/auto-tagging.md](spec/auto-tagging.md) §3.2）。
2. **GUI 在手机**（复用现有 Compose 库界面），**PC 无 GUI**，只做计算服务；
   不再维护 PC 端 Web GUI / manifest 索引（上一版草案已废弃）。
3. **通信**：PC 跑 FastAPI，手机通过 **`adb reverse`** 访问 `127.0.0.1`；
   已实测：手机 `curl` 能打到 PC 的 loopback 服务。
4. **图片流式、打标不落盘**：手机解码并预处理后上传小图；PC 用原始 body 接收（不要 `UploadFile`）。
5. **预处理规则**：长边 **>1008** 才缩放；**≤1008 原样发**（像素画不放大）；Ugoira/GIF 取一帧；
   PC 侧等比缩放 + 补黑边（[spec/auto-tagging.md](spec/auto-tagging.md) §3.4）。
6. **AVIF 源文件**：Danbooru 已有 AVIF 原图（例 post 12709327，1080×1920、166 KB）；
   平台解码要 **Android 12（API 31）**，所以 minSdk 升 31。
   改动：`app/build.gradle.kts` 的 `minSdk`；`platform.md`、`README.md` 决策表、
   `decisions.md`（ADR-AND-005 补记或新 ADR）、`ui.md` 的 minSdk 提及。
7. **缩略图缓存格式（2026-12-20 已实施）**：**WebP lossy q80**（`CACHE_VERSION` v2 / `.webp`；
 `CoverImage` 用 `WEBP_LOSSY, 80`；`Thumbnails.cacheDir()` 清除旧 `thumbs-v1`）。
 本机切换前 v1 有 496 个/约 78 MB；切换后生成 44 个 WebP/约 1.15 MB；7 个同键样本
 旧 PNG 平均 214.5 KB → WebP 26.1 KB（-87.9%）；重启后 WebP 缓存可正常显示。
 AVIF 不用于缓存（minSdk 31 现在能解，但 API 37 `Bitmap.CompressFormat` 仍无 AVIF 编码 API；
 等 Android 原生编码支持后再评估）。
8. **打标结果入 DB**：`tagging(source=ai, review=pending)` + `ai_tagging(producer, score, model, version)`（表未定）。
9. **手机端上传到 Danbooru：作废**。上传更适合在电脑上做
   （API key、标签人工审核、账号限流；见 [desktop-tool.md](desktop-tool.md) §8）。

### 1.3 待你回答（2026-12-07 的旧问题，4 条，与 [desktop-tool.md](desktop-tool.md) §9.1 同步）

1. **打标图编码**：>1008 的图重编码时用 JPEG q95 还是 PNG？（≤1008 的图原样发，不涉及）
2. **Ugoira/GIF 导出训练集**：导出帧、只导首帧，还是跳过？
3. **前台服务**：长任务在锁屏/切后台的保活与失败恢复策略。
4. **token UX**：首次手动输入一次，还是从 PC 通过 adb 下发一个小文件？

### 1.4 还没讨论完的点（旧）

- **`ai_tagging` 表结构**：字段、索引、多模型/多版本并存；
- **训练集导出细节**：kohya layout、Ugoira 帧、标签过滤（accepted / pending）；
- **PC 服务接口细节**：单张 vs 批量、导出协议（start/file/finish）、进度与取消；
- **`adb reverse` 生命周期**：USB 重插 / PC 重启后失效，PC 端如何自动重新应用；
- **模型缓存与下载**：PC 侧 1.8 GB 的按需下载、sha 校验、多模型目录；
- **审核 UI**：手机端批量接受/拒绝 pending 的 AI 标签；
- **「桌面计算」入口**：放在存储页还是新页面？连接状态怎么展示；
- **画质验证**：JPEG/缩放后与原图的标签一致率（决定 §2.1）；
- **AVIF 解码路径**：确认 `BitmapFactory` 能解（API 31+）；不行就把 avif 归到 `ImageDecoder` 路径；
- **是否保留 Android 11 分支**：已决定升 31（已实施），不需要保留。

### 1.5 旧工作台相关文档

- [desktop-tool.md](desktop-tool.md) —— 手机 GUI + PC 计算服务的架构、接口、风险
- [spec/auto-tagging.md](spec/auto-tagging.md) —— PixAI Tagger v1.0 实测、词表重合、预处理、P0–P3
- [device.md](device.md) —— 参考机硬件、NNAPI 缺失、NPU 的可用路径
- [ui.md](ui.md) —— 缩略图格式与缓存尺寸
- [open-questions.md](open-questions.md) #23 —— minSdk 31 的决策记录

### 1.7 用户选定的后续方向（2026-12-20）

- [x] **WebP lossy q80 缩略图缓存优化** —— 已实施（见 §1.2 第 7 条 / `ui.md`）。
- [ ] **训练集导出（Anima LoRA；阶段 1 导出后端已实现，UI/训练未做）**：
  流程文档：`nexus-companion/docs/anima-lora-training.md`；
  - **2026-12-20 最新决策与开发顺序**：`nexus-companion/docs/lora-export-decisions.md`
    （Svelte 先迁 LoRA 导出、前端直连手机只读 API、Danbooru-only、角色模式多角色过滤
    默认开、caption 导出后审查且全部确认是训练硬前置、项目内 `data/training` 工作区、
    失败现场保留 + 手动清理、训练前卸载 tagger 与打标互斥）。
  - [x] 资料收集：官方 Anima 模型卡、官方 kohya `anima_train_network` / 数据集配置指南、
    第三方 Anima LoRA 指南书、训练技巧和打标指南；整理成文档。
  - [x] 硬件效率分析：实测本机 Tesla V100-SXM2-32GB（sm_70）、Ryzen 7 5700G、31.4GB RAM、
    Windows 11、C 394GB 可用；写 `nexus-companion/docs/anima-lora-hardware.md`。
    结论：32GB 显存足够（官方 1MP LoRA 峰值 6.5–20GB）；V100 无原生 bf16、无 FA2，
    须用 sd-scripts ≥ v0.10.3 的 fp16 路径；估计 3–6 秒/优化步（待实测），
    1000–3000 步约 50 分钟–5 小时。**尚未实际跑训练**。
  - [x] 整合架构文档：`nexus-companion/docs/anima-lora-integration.md`。设计：
    在现有 8719 Gradio/FastAPI 内加「LoRA 训练」区；数据集导出读 USB 备份快照/
    本地目录 → `exports/<id>/dataset(图片+同名.txt)/manifest.json/training.toml`；
    训练用独立 `.venv` + sd-scripts 子进程，CPU/Web 进程不跑训练；tagger 改懒加载并做
    GPU 租约（训练前卸载、训练中停打标、结束释放）；状态落盘到 runs；阶段 1 先导出，
    阶段 2 再接训练控制/进度/checkpoint；不自动上传 Danbooru，不复活 M0 手机联动。
  - [x] **阶段 1 导出后端（2026-12-20，CPU-only）**：`nexus-companion/lora_export.py`
    - 读 USB 备份快照或本地目录；生成平铺 `dataset/图片+同名.txt`、`manifest.json`、
      `training.toml`；原子导出且不覆盖旧 export、不改源文件；
    - sidecar tags → caption：Anima 大类顺序、下划线改空格、artist 加 `@`、触发词；
      默认过滤 quality/score/year（`--include-quality` 保留）；快照可 include/exclude tag + limit；
    - 校验备份对象 SHA-256；SHA 去重（manifest 记录多个来源）；动画/空 caption 等跳过并记原因；
    - `tests/test_lora_export.py` 6 个测试；companion 共 20 个测试通过；
      真实快照 `20261220T074826Z` 小样本 3 张烟测通过（临时输出已删，未用 GPU）。
  - [x] **手机只读 API 第 1 步 spike（2026-12-20）**
    - 方案从「导出 catalog JSON」改为 **手机本地 HTTP API + USB `adb forward`**：
      手机服务只绑 `127.0.0.1:8720`，PC 不读 SQLite 文件、不往手机临时目录复制。
    - Android：Ktor 3.3.3（CIO）+ `io.github.smiley4:ktor-openapi` 5.6.0 +
      kotlinx.serialization；`PhoneApiService` 前台服务；「存储」页
      「电脑访问 API（实验）」开关；当前仅 `GET /v1/health`、`GET /openapi.json`。
    - 保持 Kotlin 2.2.10 / AGP 9.5 / Compose BOM 未升级；Ktor 3.3.x 对齐；显式加
      schema-kenerator 编译依赖、排除旧 validation-api、pickFirst 重复资源（见 phone-api 文档）。
    - 验证：`:app:assembleDebug`、`gradlew test` 成功；真机开关→前台服务→adb forward→
      health 200 JSON / openapi 200；关闭开关后端口停止响应；未用 GPU。
    - Companion：保存 `openapi/nexus-phone-api.json`；`openapi-python-client==0.30.0`
      生成 `phone_api_client/`；生成客户端真实调用 health 并反序列化为
      `PhoneApiHealthResponse`；新增 3 个契约测试，Companion 共 23 个测试通过。
      文档：`nexus-companion/docs/phone-api.md`；生成脚本 `openapi/generate-client.ps1`。
  - [x] **手机只读查询 API（2026-12-20）**：`tags/suggest`、`library/query`、
    `assets/{id}/content` 已实现并真机验证；core:database `LibraryQueryRepository`
    复用 accepted work tags AND、category 校验、exclude、图片去重/遗忘/非图片过滤、
    offset 分页；4 个新数据库测试通过。
    真机 `kotobuki_mayuki` = 242 works / 237 images；下载 asset 309169 字节，
    SHA-256 与 byteSize 一致；OpenAPI 重新抓取→`openapi-python-client 0.30.0`
    重新生成客户端→真实调用成功；Companion 24 个测试通过。
  - [x] **Companion 连接适配器（2026-12-20）**：`nexus-companion/phone_api.py`；
    自动选端口 + adb forward 生命周期/清理；health、tags/suggest、library/query；
    `download_asset` 用 httpx2 流式写临时文件并增量 SHA-256，校验后原子改名。
    真机 CLI 验证通过；mock 测试 forward/参数解析；Companion 总 27 个测试通过。
  - [x] **PC 端口统一（2026-12-20）**：`app.py` 默认端口 7860 → **8719**；文档/README/
    HANDOFF 同步；旧 M0 `nexus_companion.py serve` 在默认 8719 上直接报错退役，
    不再与 Web UI 抢端口（仍可用显式其他端口作为备用）。未启动/占用 GPU。
  - [x] **caption 数据接口（2026-12-20）**：`library/query` 每个 work 新增 accepted
    `captionTags: [{name,category}]`；复用 `WorkRepository.tags`，pending/rejected 不进；
    core 数据库 + 真机（示例 work 34 个 accepted 标签）+ 生成客户端验证。客户端已重生成，
    Companion 27 个测试通过。
  - [x] **决策文档 / 开发顺序（2026-12-20）**：
    `nexus-companion/docs/lora-export-decisions.md`（Svelte、直连规则、Danbooru-only、
    多角色过滤默认、caption 审核、工作区/保留、GPU 互斥）。
    Phase 1.1–1.2 已实施：默认工作区改为 `nexus-companion/data/training`（`NEXUS_TRAINING_WORKSPACE`
    仍可覆盖，已加入 .gitignore）；训练标签补全/查询只统计 Danbooru works。
    Companion 32 个测试、core:database 32 个测试通过（未启动 UI、未用 GPU）。
    Phase 1.3 已实施：`library/query` 顶层/work 新增 `availableImageCount`，每个 asset 新增
    `available`；导出跳过 `asset_unavailable`；真机 `kotobuki_mayuki` = 242 works /
    237 images / 237 available；spec 与 Python 客户端已更新，32 个 Companion 测试通过。
    Phase 1.4–1.7 已实施：失败现场保留到 `failed/<id>/error.json`；artifacts 列表/删除 API
    （仅 `data/training` 工作区、确认删除、导出中拒绝）；手机 Ktor CORS 全 origin +
    Host 仅 localhost/127.0.0.1（真机外部 Origin 与 403 Host 验证、真实浏览器跨源
    POST 验证）；Python `status` 返回 `base_url`、`/api/lora/phone/reconnect`；
    ADB 自动启动手机 API（透明 `PhoneApiControlActivity`，手动开关保留）真机验证。
    Companion 35 个测试通过；验证后已关服务/清转发。
  - [x] **Phase 2 Svelte LoRA 导出页（2026-12-20）**：`frontend/`（Svelte 5、TS、
    Vite、Tailwind 4、DaisyUI 5），静态构建由 8719 在 `/lora/` 托管；旧 Gradio `/`
    及其 LoRA 原型保留。角色/画师模式、自动补全、chips、work/image/available 计数、
    预览、触发词/quality/limit、后台导出轮询均接通。
    手机 API 新增 `excludeOtherCharacters`：真机 `kotobuki_mayuki` 过滤开 = 163 works /
    161 images / 161 available，关 = 242/237/237；Svelte limit=2 真实导出成功，
    manifest 记录 `excludeOtherCharacters: true` 与匹配计数。svelte-check 0 错；
    Companion 35 个测试通过；验证后已关闭 app/手机 API。训练控制仍未做。
  - [x] **Phase 3 caption 审核/清理 UI（2026-12-20）**：`frontend/` 增加
    `#/exports` 历史与 failed 清理（两步确认、仅 PC 工作区副本），
    `#/exports/<id>/captions` 审核页；后端新增 `caption_review.py`、
    export detail/image/PATCH captions/POST review API。编辑保存 `.txt` + manifest，
    保留 `generatedCaption`；编辑已确认项会重置 reviewed；全部确认是
    `assert_ready_for_training()` 硬校验（待 Phase 4 训练入口调用）。
    真机验证：旧导出 0/2 → 逐项确认 1/2 → 全部确认 2/2 → 再编辑重置 1/2 → 再确认 2/2；
    临时 failed 删除 UI 验证通过；Companion 40 个测试通过，svelte-check 0 错。
  - [x] **Phase 4 第一批：训练准备层（2026-12-20）**：`gpu_gate.py` 打标/训练互斥
    状态机；`app.py` TaggerRuntime 改为启动不加载、首次 `/api/tag` 懒加载，新增
    `/api/tagger/status|load|unload`；真机验证加载后 `/api/tag` 200、卸载后显存
    4171→2145 MiB。`training_web.py` + Svelte `#/training`：训练环境路径设置、
    模型/sd-scripts/venv 存在性预检、caption 全部确认硬检查、V100 fp16 官方预设命令预览；
    `execution_enabled` 恒 false，不执行训练。Companion 46 个测试通过。
  - [x] **训练环境实际安装（2026-12-20）**：`training-tools\sd-scripts` 固定 v0.13.1；
    `training-tools\venv` Python 3.10.22 + torch 2.6.0+cu124 / accelerate 1.15 /
    transformers 5.17 / diffusers 0.40；CUDA 可用（V100, compute 7.0）。真实模型路径已保存
    `data/training/training_settings.json` 并完成预检（smoke 已审核导出 `ready=true`，
    命令预览正常，`execution_enabled=false`）。三个模型用 safetensors 文件头只读验证。
    详见 `nexus-companion/docs/training-environment.md`。仍未启动任何训练。
  - [x] **训练执行实现并首次启动（2026-12-21）**：`training_runner.py` 启动真实
    accelerate/anima_train_network.py 子进程；训练前 GPU 独占租约 + 卸载 Tagger；
    `-u` 实时日志、`--save_state` 每 epoch checkpoint/state、`runs/<run-id>/output` 隔离输出；
    `/api/training/start` 硬校验 caption 全部确认 + 预检，`/api/training/jobs/<id>` 轮询、
    `/api/training/jobs/<id>/cancel` 取消；训练页两步确认 + 进度/日志/checkpoint 展示。
    真实导出 `20261221T121557Z-c2c6`（163 项全确认，`kotobuki_mayuki_v1`）已启动
    job `20261221T122230Z-f7a2`（1630 steps / 10 epoch / V100 fp16）；20:25:23 进入训练循环，
    2 分 02 秒时 54/1630，约 2.27s/it；当前仍在运行，状态以 job API/state.json 为准。
    恢复（resume）状态已保存，UI 续训入口尚未接入；最终训练未完成前不宣称成功。
  - [x] **导出 UI 可视化浏览 / 手动选图（2026-12-21）**：匹配预览改为
    「显示匹配的 works」/「显示包含其他 character name 的 works」两个入口；
    第二个只在多角色过滤勾选时可用。手机查询新增 `onlyOtherCharacters`；
    卡片展示图片/标签/可下载数，24 条/页加载，正常匹配可勾选“加入训练集”。
    导出支持 `selected_work_ids` 白名单（空/失效拒绝；manifest 记 selectionMode）；
    预览不再自动列前 5 条。质量元标签开关增加页面解释。真机：过滤 165/163/163、
    无过滤 244/239/239、被排除 79/76/76；手动选 1 个 work 导出 1 张图成功；
    Companion 48 个测试通过，svelte-check 0 错。
  - [x] **浮层缩略图分页（2026-12-21）**：浏览改为黑色半透明全屏浮层（背景/关闭按钮/Esc 关闭）；
    卡片用手机 API 新端点 `/v1/assets/{id}/thumbnail?size=64..768` 的真实缩略图
    （真机原图 4.8 MB → 15 KB、240×360 JPEG）；每页 24 条，上一页/下一页，不再累加加载。
    匹配浮层勾选保留、关闭后生效；被排除浮层只读。真机 7 页匹配 / 4 页被排除验证通过。
  - [x] **“无预览图”根因 + 固定媒体过滤（2026-12-21）**：离线只读拷贝手机 `nexus.db` 核对：
    这 5 个 works（匹配 2、被排除 3）都有 asset/work_asset/external_ref，是
    4 个 video(mp4) + 1 个 archive(zip/ugoira)；查询只返回 image assets 才看起来为空。
    全库空 work=0，asset 3300 image/100 video/5 archive/11 other + 7 个 .gif。
    最终规则：固定过滤（UI/导出总传 `onlyStaticImages=true`）视频/GIF/APNG/动画WebP/ugoira 整 work；
    文件头检测：PNG acTL、WebP VP8X/ANIM、GIF 路径；按 asset 缓存。
    响应返回 `filteredMediaCounts {video,gif,ugoira,apng,animatedWebp,other}`，非图片类型保留
    `nonImageMediaKinds`；不用 `requireAvailableImage` 隐藏。真机计数 163/163/163
    （过滤 video 1、ugoira 1、APNG 0、WebP 0）与 76/76/76（video 3）；全库 video 100 /
    GIF 7 / ugoira 5 / APNG 0 / 动画WebP 0 / other 11；浮层 24 张均静态缩略图。
  - [x] 关键结论：训练用 Anima-Base（不用 Turbo/Aesthetic）；首选 kohya sd-scripts；
    `--network_train_unet_only`、不训练 LLM Adapter；caption 顺序/空格/`@` artist；
    训练集导出采用 kohya 兼容的 `dataset/图片+同名.txt` + manifest + training.toml。
  - [ ] 待确认：本地 Anima 文件名/版本与 GPU 显存、数据来源（USB 备份快照/本地目录）、
    动画格式策略、caption 质量标签/rating/触发词选项。
  - [ ] 阶段 1：Companion 导出训练集（读快照/本地目录 → kohya 布局 + manifest + 配置），
    手动跑 kohya 验证；阶段 2 再做训练一键启动/进度/checkpoint；不自动上传 Danbooru。
- [ ] **Chrome 插件自动抓 Pixiv**（可选后置）：见 `nexus-companion/docs/pixiv-danbooru-flow.md`；
  当前先手动在电脑上下载图片 / 用现有 Gradio 打标，不阻塞。

### 1.6 工作区状态（2026-12-07 的旧记录）

- 有**未提交**的代码改动：ugoira 播放、GIF/WebP 动图、查看器手势/切 work、库滚动位置恢复；
  文档新增 `device.md` / `spec/auto-tagging.md` / `desktop-tool.md`。明天先看一眼 `git status`。
- 实验资产保留在 `C:\Users\GF\source\repos\NexusProjects\nexus-companion\`：uv 项目（`.venv`，torch 2.14.1+cu126）、
  模型 1.81 GiB、样本、`run_tagger.py`、`app.py`（Gradio）—— **不要删**。
- 手机：Redmi Note 13 Pro 5G（Android 16），库约 259 个作品。
