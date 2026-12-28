# 收藏、Danbooru 账号、同步与全量核对

> 2026-12-20 实装，2026-12-22 整理自原工作台记录。
> 相关：[features.md](../features.md)、[gallerydl.md](gallerydl.md)、
> [backup.md](backup.md)、[decisions.md](../decisions.md)。

## 目标与边界

- **收藏单位是一条 Danbooru 查询**，不是本地作品副本。
- 收藏用于长期追踪一个标签/查询的新作品和更新，不改变本地媒体库的权威性：
  **本地文件 + sidecar 仍是权威，SQLite 只是缓存**。
- 只使用只读 Danbooru API。不自动上传、不自动删除本地作品、不做 LAN 同步。

## 数据与存储

每个收藏有稳定 UUID 目录：

```text
<库根>/favorites/<uuid>/
  meta.json   # 机器状态
  note.md     # 用户写的 Markdown 备注/链接
```

`meta.json`（schema 1）包含：

- `id`、`site`、`title`、`query`（完整 Danbooru 查询字符串，唯一权威）、`keywords`（派生摘要）；
- `createdAt`、`updatedAt`；
- `sync`：`lastSyncedAt`、`updatedAfter`、`lastFullCheckAt`、`pendingPostIds`（失败待重试）；
- 可选 `keywordCategories`：关键字 → `character / artist / copyright / general / meta` 分类缓存。

设计理由：

- **文件为权威**：只靠扫描 `favorites/*/meta.json` 就能重建；`note.md` 可直接用其它
  Markdown 工具读写。
- `favorites/` 内**不放封面或媒体**：否则库恢复扫描会把可见目录里的图片误当成无 sidecar 的散装文件。
- 时间统一 UTC ISO-8601；Markdown 内部链接用
  `nexus://collect/danbooru?tags=...` 白名单 scheme，不执行任意 scheme。
- `note.md` 不保存机器状态；标题、查询、游标只在 JSON。

## Danbooru 账号

- 认证使用 **HTTP Basic**：`Basic base64(<用户名>:<API key>)`；不是 Bearer。测试/保存走
  `/profile.json`，只读 key 足够。
- 只读 key 名称建议 `Nexus-Readonly`；**API key 不进仓库、文档、日志、Markdown、sidecar 或
  favorites**，只存应用私有加密存储（Android Keystore），只发给 Danbooru API 源站。
- 登录需要用户名 + key；退出登录清除凭据。`DanbooruClient` 动态取 auth，不重启即可生效。
- Danbooru 搜索的普通标签上限随账号级别变化（匿名 2、Member 3、Gold+ 无限）；
  `rating:` 等 metatag 不占额度。超限 422 返回可读提示，而不是裸 HTTP 错误。

## 查询语法与摘要

- 查询字符串支持 Danbooru 搜索语法：空格 = AND、`or` = OR、`-` 排除、括号分组；
  旧 `~tag` 仍等价 OR。
- `keywords` 只用于显示/分类。分类解析 `-tag`/`~tag` 时剥离前缀，metatag（如 `rating:`）
  标“元数据”，运算符/or 不查询。
- 关键字分类优先使用本地 `TagRepository`，缺失时只读 Danbooru `/tags.json` 并缓存到
  `keywordCategories`（不改 `updatedAt`）。
- 查询复杂到需要超过账号标签数上限时，提醒可能需要 Gold；不绕过服务端限制。

## 同步：首次全量、之后增量

- **首次收藏**：全量拉取全部历史匹配作品；从最后一次成功同步之后才建立增量游标。
- **之后默认增量**：使用 `search[updated_at]=>=游标`，既追新上传，也抓旧帖补标签/改标签。
  不使用 `id:>` 作为唯一依据。时间边界留少量重叠，避免扫描期间同秒更新漏掉。
- 搜索结果按现有 `DanbooruTreeImporter`/`DanbooruPostDownloader` 写入本地库；已存在的完整内容不重复下载。
- **失败项单独保留**：`pendingPostIds` 非空时，不推进 `updatedAfter` / `lastSyncedAt`；
  再次同步只重试失败项。所有成功后才更新游标（服务器 `updated_at` 最大值，UTC）。
- 同时只允许一个同步任务；前台服务 `FavoriteSyncService`（`dataSync` 类型）展示进度通知；
  队列持久化到私有文件，进程被杀后可续跑（系统自动重启路径请配合设备省电设置）。
- 手机在锁屏期间继续同步需要 WakeLock；小米/MIUI 上用户手动设置 Nexus 省电策略为“无限制”并允许自启动后已验证通过。

设计理由：

- 增量必须包含“旧帖补标签”的变化，所以用 `updated_at` 游标而不是只追新 ID；
- 游标不能因失败而前进，否则失败作品永远丢失更新机会；
- 只跑一个任务便于 UI 状态、通知和队列恢复。

## 全量核对（手动、只读）

入口：收藏卡片上的「全量核对」。

- 只取 Danbooru 的轻量列表 `id,updated_at,file_ext,file_url`，不下载媒体。
- 首次运行时只建立 `audit` 基准（id → updated_at），不把全部远端作品报成“新增”；
- 之后报告：**新增 / 变化 / 不再返回**，并同时报告“远端匹配 / 本地存在 / 本地缺失”；
- **只报告差异**：不下载、不删除、不修改本地作品；
- 查询字符串改变时自动清空旧基准；同一时间只允许一个核对任务，同步中禁用。

设计理由：Danbooru 上的作品可能被删除、隐藏或受限，本地是“收藏 + 归档”，不是服务器可见性的镜像。

## 预览复用

- 搜索/链接预览成功后，把完整结果树暂存在内存 `PreviewCache`，并绑定到入队任务；
- 确认入队后 worker 一次性取走，避免“预览翻一遍 + 入队再翻一遍”；取过即清，不落盘；
- 进程重启后的队列任务重新请求；预览别的链接或清理队列会释放缓存。

## 收藏 UI

- 库页顶栏「收藏」入口；列表、新建、编辑、删除；标题 + 查询 + Markdown 备注；
  纯文本输入 + 预览，支持 `nexus://collect/...` 与 http/https 外链白名单。
- 列表可按标题或备注本地搜索；查询关键字用分类徽标 + FlowRow chip 展示。
- 收藏卡片左侧显示缩略图：数据源**固定只查 Danbooru 本地下载作品**——不跟随收藏的
  `site` 字段或未来新增来源；非 Danbooru 收藏不查询、不出缩略图。从本地库中取同时带
  该查询全部正标签、`source.site == danbooru`、有成员且有封面的作品中
  **Danbooru post ID 最大**的一张（即最新匹配，与 Danbooru 默认新→旧一致）；
  未同步/本地无匹配时显示无封面占位。空骨架 work 不参与。
- 缩略图可点：将能无损映射的查询作为库页筛选打开（标签 AND + 来源，如
  `bennington_(azur_lane)` 保留整标签的括号）；只支持空白分隔的正标签，
  OR/`-`排除/metatag/通配符/分组等复杂查询不映射、缩略图不可点，不假装等价。
  点击筛选目前也固定来源为 Danbooru；非 Danbooru 收藏不开放跳转。
- **懒解析 + 缓存**：只在实际组成/显示收藏卡片时才请求该收藏的缩略图
  （`ensureThumbnail(favoriteId)`）；结果含“无匹配”都缓存在 ViewModel 的 slot 里，
  滚出再滚回/切回页面不重查，同一收藏不会并发重复请求。`LazyColumn` 仍只为可见卡片
  触发图片解码，并复用 `CoverImage` 的磁盘缓存与内存 LRU。
- 每个不同标签走 `tagging_accepted(tag_id, …)` 索引只读取该标签命中的 work，再内存
  求 AND 交集（不再扫全量 accepted taggings）；缩略图查询用单 Mutex 串行，首次
  `summaries()` 每个库 revision 只加载一遍。revision 取 SQLite `total_changes()`
  （连接内任何写入：下载/删除/打 tag/补成员）；库写入后旧 slot 失效，可见卡片按新
  revision 重算。记录 query/site 变化时旧 slot 也不匹配。
- 整个过程不发起额外网络请求。
- 从库的标签筛选或 Danbooru 搜索链接可以预填“收藏此查询”；预览不会自动入队或保存。
- 收藏卡片显示同步/核对按钮、进度和失败提示；
- 参考机验证收藏：`kotobuki_mayuki`、`kotobuki_hisako`（真实数据，不另造测试收藏）。

## 收藏备份

- 收藏页「导出收藏」写 `Nexus/backups/favorites-<UTC时间>.json`，包含 format/schema/导出时间、
  完整 `favorite.meta` 与 `note` 原文；**不含媒体、Danbooru 账号/API key**。
- 「导入收藏」列出该目录下的 `favorites-*.json`，只补缺失 id，**不覆盖**已有收藏。
- v1 系统 OpenDocument 文件选择器在 MIUI 看不到 JSON，因此从 `Nexus/backups/` 列表导入；
  未来可加“从其它位置导入”。

## 已验证与已知限制

- 真机验证过：首次全量 / `updated_at` 增量、失败项重试且游标不前进、锁屏后台同步、
  两次全量核对、收藏备份导出/导入、Markdown 链接、预览缓存复用。
- 当前账号是 Danbooru Member（普通标签上限 3），复杂查询需更高权限；这不影响单角色/画师常用查询。
- 完整媒体库 USB 备份是 Companion 功能；收藏 JSON 备份是这里的轻量数据备份，二者互补。
- 完整实现与真机日志见 [../todo-archive-2026-12-21.md](../todo-archive-2026-12-21.md)。
