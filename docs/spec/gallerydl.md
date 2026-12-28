# Gallery-dl Kotlin 重写（Danbooru 子集）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[tagging.md](tagging.md) · [ingest.md](ingest.md)

## 1. 范围

只做 **Danbooru 的帖子 / 画集 / 标签搜索**：

- URL → 元数据 → 下载文件 → 写旁车 JSON；
- 单帖：可只拉这一张，或拉整棵 parent/child 树（§13）；
- 画集（pool）：按 pool 顺序拉全部帖子（§13.5）；
- 标签搜索：拉全部匹配的帖子，自动翻页（§13.6）；
- 不做 Pixiv、E-Hentai；不追求覆盖原项目的站点数量。

## 2. URL

接受：

- 帖子：`https://danbooru.donmai.us/posts/{id}`、`/post/show/{id}`
- 画集：`https://danbooru.donmai.us/pools/{id}`、`/pool/show/{id}`
- 标签搜索：`https://danbooru.donmai.us/posts?tags={query}`
  （解码 `+` / `%20`；忽略 `page` / `limit` 等其他参数）
- `*.donmai.us` 镜像、`donmai.moe`
- 帖子 URL 忽略 query/fragment

拒绝：非白名单主机、非数字 id、空搜索、未知路径。

## 3. API

单帖：`GET https://danbooru.donmai.us/posts/{id}.json`

画集：`GET /pools/{id}.json`（`post_ids` / `post_count`），
帖子列表用 `GET /posts.json?tags=ordpool:{id}&limit=200&page={n}`。

标签搜索：`GET /posts.json?tags={query}&limit=200&page={n}`。

需要的字段：

- `id`、`rating`、`source`、`created_at`、`md5`
- `file_url`、`large_file_url`、`file_ext`、`file_size`
- `tag_string_general` / `_artist` / `_copyright` / `_character` / `_meta`

标签按分类字段拆分，去重；`tag_string` 是并集，不用它做分类。

## 4. 认证与限流

- 公开帖子不需要认证；
- 受限标签需要 HTTP Basic：用户名 + API key；
- 凭据存 app 私有存储，不进日志、不进备份明文；当前使用只读 API key（`Nexus-Readonly`）即可，
  不调用写入接口；用 `GET /profile.json` 验证并显示用户名/级别；
- Android 实现：用户名 + API key 用 Android Keystore 的 AES-GCM 加密；Authorization 按请求动态下发。
  **只发给 Danbooru 官方 API 源站**，不发给 CDN / 镜像站（现有 `DanbooruClient` 的 provider 按 URL 前缀判断）。
  多标签搜索限制：匿名 2、普通登录 3、Gold 无限；本功能需要登录才能突破普通标签限制；
- 登录后不要求重启：现有 client 通过 authorization provider 在下一次请求自动带新头；
- `User-Agent` 固定；
- 默认 1 req/s；429/5xx 退避重试；404 不重试；
- 同一 post 有缓存，避免重复请求。

## 5. 下载

- `file_url` 可能是相对路径，按站点根解析；
- `file_ext == "zip"`（ugoira）→ 下**原 zip**（内部是逐帧图片 + `animation.json`，带每帧延时），
  查看器按延时轮播；不再退回 `large_file_url` 的 sample webm（只有 850px，且丢了帧延时）；
- 文件名用 CDN basename；
- 下载到目标目录，`.part` + rename，校验大小（未知大小则跳过）；
- CDN 403/404：记录错误，不重试无限。

### 5.1 ugoira（动图）

- 原 zip 按内容 hash 落到 `danbooru/{hh}/{hh}/{sha256}.zip`，不拆帧、不转码；
- `animation.json` 的 `frames[].delay` 单位是**毫秒**，每帧可不同（解析见 `UgoiraAnimation`）；
- 查看器直接读 zip entry 解码（`Ugoira.Frames`），按 manifest 顺序与延时轮播；
- 封面 / 缩略图取 zip 里的第一帧；
- manifest 缺失时退回「按文件名排序 + 固定 100ms」，仍不黑屏。

## 6. 旁车 JSON

Danbooru 的 sidecar 是 `DanbooruPostSidecar`（schema v2）：

```json
{
  "schema": 2,
  "site": "danbooru",
  "post_id": 12700185,
  "parent_id": null,
  "has_children": false,
  "title": "blue_archive · mimizukuro",
  "url": "https://danbooru.donmai.us/posts/12700185",
  "rating": "e",
  "fetched_at": 1765080000000,
  "sha256": "7ec1…",
  "size": 6333795,
  "file": "7ec1….zip",
  "source_url": "https://cdn.donmai.us/original/…",
  "md5": "cab57d22d2b780c6754ffe05c4242122",
  "raw": { "id": 12700185, "md5": "cab57d22…", "media_asset": { … }, … },
  "tags": [{ "name": "hare_(blue_archive)", "category": "character" }]
}
```

- **`raw` 原样保存站点返回的整个 post 对象**：不裁剪、不改名，以后发现某个字段有用
  时不需要重新请求；派生字段（title / tags / sha256…）仍写在顶层，便于恢复与快速读取。
- **`md5`**：从原始 post 复制一份，下载前做内容去重时可直接用。
- 与媒体同名（`abc.png` → `abc.json`），导入器消费，扫描器忽略 JSON。
- 字段变更要兼容旧旁车：`raw` / `md5` 可空，v1 文件照常解析（`schema <= CURRENT_SCHEMA`）。

## 7. 去重与刷新

- `external_ref(site, post, page)` 唯一；
- 同一 post 重复下载：`hasLocalCopy`（work + 文件 + sidecar 都在）→ 跳过；
- 文件 hash 相同 → 复用 asset（写盘去重）；
- **不同 post、相同内容**：`asset.md5` 有索引（来自 post 元数据）；
  pool / 搜索 / 单帖在**建 work 之前**按 md5 过滤，命中则跳过整个重复 post，
  不会留下空 work。整棵树为了关系完整不做 md5 跳过，只做同 post 判断。
- 旧库的 md5 是空的：先在 Storage 页跑「回填 Danbooru 元数据」
  （重新拉 post JSON → sidecar `raw`/`md5` → `asset.md5`）。
- 标签按 [tagging.md](tagging.md) 的导入规则写。

## 8. Kotlin 接口（概念）

```kotlin
data class SourceRef(val site: String, val postId: String, val page: Int, val url: String)
data class SourceMeta(val tags: List<Tag>, val rating: String, val raw: String)

interface SourceAdapter {
    fun site(): String
    fun match(url: String): SourceRef?
    suspend fun fetch(ref: SourceRef): SourceMeta
}
```

- `DanbooruAdapter` 实现；
- 下载器单独一层：`Downloader.download(post, dir)`；
- 错误用 `Result`/异常；限流在客户端层。

## 9. 失败矩阵

| 情况 | 处理 |
|---|---|
| 404 删除 | 标记来源失效，不重试 |
| 403 受限 | 提示需要登录/更高权限 |
| 429 限流 | 退避重试 |
| CDN 403 | 记录；提示可能被防盗链 |
| 文件缺失 | 跳过该文件，保留 metadata |
| 网络中断 | 任务失败，可重试 |

## 10. 测试

- URL 解析（有效/无效/镜像）；
- JSON fixture → 标签分类；
- 相对 `file_url`；
- ugoira 的 `animation.json` 帧延时解析；
- 429/404；
- 旁车导入幂等。

## 11. 署名与上游参考

这是对 [gallery-dl](https://github.com/mikf/gallery-dl)（GPL-2.0）部分行为的 **Kotlin 复刻版**（reimplementation / port），
不是上游官方 Android 版本，也未获上游背书。完整声明见仓库根目录 [`NOTICE`](../../NOTICE)。

### 上游源码的位置

上游 Python 源码以 **git subtree** vendored 在 [`repos/gallery-dl/`](../../repos/gallery-dl/)，锁定在提交 `811d917b`。

- **只读参考**，不参与 Gradle 构建、不打包进 APK、不被 Kotlin 代码 import；
- 写实现前先读它，而不是靠网络搜索或猜测：

| 位置 | 用途 |
|---|---|
| `repos/gallery-dl/gallery_dl/extractor/danbooru.py` | 当前唯一实现站点的权威行为 |
| `repos/gallery-dl/gallery_dl/extractor/common.py` | 提取器基类契约 |
| `repos/gallery-dl/test/` | 上游行为测试，可当规格 |

- 更新：`git subtree pull --prefix=repos/gallery-dl https://github.com/mikf/gallery-dl.git master --squash`

### 代码来源原则

参考上游的**行为**（URL 规则、API 字段语义、错误处理策略），用 Kotlin 的惯用写法重新表达；
**不逐行翻译、不复制粘贴**。必要处以注释标注 `行为依据：repos/gallery-dl/...` 便于追溯。

### 实现范围声明

当前仅实现：**Danbooru 单帖 → 图片 / ugoira 下载 → metadata JSON 旁车**。
其余（标签搜索、列表分页、其他站点、配置系统、后处理器）**均未实现**，按需再加。

ugoira 的**拆帧播放**在 app 层（`library/Ugoira.kt`），`core/gallerydl` 只负责把原 zip 下下来。

Kotlin 模块：`core/gallerydl`。

---

## 13. Danbooru 导入语义（2026-11-01 定）

### 13.1 导入单位 = 完整的 parent/child 树

用户贴一个 post 链接：

```
1. 查 parent_id → 有父吗？
2. 有 → 沿 parent 链走到根（拉全所有祖先）
3. 从根开始 BFS 向下（拉全整棵子树）
4. 整棵树的每个 post 都下载 → 每张图一份 sidecar
```

> [!IMPORTANT]
> **不存在“只导入部分树”的情况。** 要么导入完整的一棵，要么不导入。
> 所以 `work_edge` 不可能引用到不存在的 work，
> 孪生关系可以完全从 `work_edge` 推导，不需要额外字段。

### 13.2 一张图 = 一个 work

Danbooru 下 **`post_id` 就是 work 的身份**，与 nhentai 的 `gallery_id` 对等。

| 来源 | work 粒度 | work 身份 | 成员数 |
|---|---|---|---|
| nhentai | 一个 gallery | `gallery_id` | N（多页）|
| **danbooru** | **一张图（一个 post）** | **`post_id`** | **1** |

关系（parent/child/siblings）用 `work_edge` 表达，**不影响 work 的身份**。

> 展示层（2026-12-19）：一棵本地关系树在库页面显示为**一张虚拟系列卡**
> （根 work 作封面/标题），但这不是新 Work；虚拟系列不入库、不改变 work 身份。
> 详见 ADR-AND-034。

**孪生是推导出来的，不是存储的：**

```sql
-- A 与 B 是兄弟 ⇔ 它们有同一个父
SELECT 1 FROM work_edge e1
JOIN work_edge e2 ON e1.parent_id = e2.parent_id
WHERE e1.child_id = :a AND e2.child_id = :b
```

这样不会冗余、不会不一致。**根节点永远没有 siblings**（它没有 parent），
符合 Danbooru 语义。

### 13.3 大系列：超过阈值先确认

导入前先跑一遍树遍历（只拿 `id`，不下载），得到节点总数：

| 节点数 | 行为 |
|---|---|
| ≤ 阈值 | 直接开始下载，只显示进度 |
| **> 阈值** | **弹窗：「这个系列有 N 张，确定要导入吗？」** |

阈值默认 **30**（一个号数的漫画量级）。用户确认后才开始下载。

> 遍历本身就需 N 次请求（每层一次）。为了避免重复拉取，
> 遍历时顺手缓存每个节点的元数据，下载时直接用，不再第二次请求。

### 13.4 中间失败：保留已完成，失败的标记重试

下载 47 张，第 30 张失败：

- **保留已完成的** 29 张（含 sidecar，它们是完整的 work）；
- 失败的那几个**记在任务结果里**，标出 `post_id` 与原因；
- 用户在 UI 上能看到「47 张里成功 46、失败 1」，点重试；
- 当前实现是**整条任务重跑**（重新拉列表 + 逐张下载），下载/写库幂等；
  只重试失败的那几张需要额外持久化失败项，属于后续优化。

**不回滚**。理由：下载是幂等的，重试便宜；
而回滚要删已落盘的几十个文件，风险更大（万一只删一半）。

### 13.5 Pool：默认不自动带出，但可以显式导入

**导入一个 post 时，不自动拉它所属的 pool。** 理由见 §12（一条 post 可属多个 pool，
pool 是策展集合，不是父子关系）。

但用户**明确贴一个 pool 链接**时，按 pool 的顺序导入全部帖子：

- 用 `GET /pools/{id}.json` 校验并拿名称；
- 用 `?tags=ordpool:{id}` 翻页取帖子（与 gallery-dl 的 `_collection_posts` 一致）；
- 顺序 = pool 的 `post_ids` 顺序（而不是 id 倒序）。

这是「用户显式选择」的结果，不是 post 导入的副作用。

### 13.6 标签搜索：显式导入 + 先预览数量

- 画集页（`/pools/{id}`）和搜索页（`/posts?tags=…`）在 WebView 工具栏都有整体导入按钮：
  画集显示「导入画集」，搜索显示「导入搜索」；点它跳到下载页，**自动预览数量**，
  确认后才入队（不直接下载）。搜索页的 URL query 原样保留，多标签组合（AND）也适用。
- 翻页 `limit=200`，页数上限 50（防御异常分页）；过滤删除/无文件的帖。
- 「下载」页先**预览**：只拉元数据、不写库、不下载，显示「共 N 张」；
  用户确认后才入队。
- pool / 搜索都是**扁平列表**：`DanbooruTree` 只是复用容器，`rootId` 取第一个节点
  作锚点；只有列表内父子都存在时才连边。

---

## 12. 三种「组」：Pool / Parent-Child / Artist

> 2026-11-01 实测补充。

Danbooru 上有三种看起来都像「一组图片」的东西，**但语义与边界完全不同**：

| 类型 | 边界从哪来 | 有顺序吗 | 基数 |
|---|---|---|---|
| **Pool** | `/pools/{id}.json` 的 **`post_ids` 数组** | ✅ 站点权威 | 多对多（一 post 可属多 pool）|
| **Parent/Child** | 帖子上的 **`parent_id`** 单亲链/树 | ❌ 无顺序概念 | 一个 post 只有一个 parent |
| **Artist 散图** | `tag_string_artist` 标签匹配 | ❌ | 搜索式，无权威边界 |

> 展示补记（2026-12-19）：网站关系栏的实际展示顺序是**父在前、children 按上传顺序**
> （即 post ID 升序），但用户不能自定义 parent/child 顺序。Nexus 查看器把这套顺序
> 展开为 DFS 先序（见 ADR-AND-031）；这不是站点定义的全局线性顺序。

### 实测案例（post 12201102）

用户给了一个「有两个 siblings」的链接。实际结构：

```
12175617  parent_id=(空)         has_children=True    ← 根
  └─ 12201102  parent_id=12175617    has_children=True    ← 中间层
       └─ 12132894  parent_id=12201102    has_children=False   ← 叶子
```

**关键发现：三个 post 的 `pool_string` 都是空串** ——
所以网页上写的「siblings」**不是 pool**，而是 parent/child 关系。

两者的区别：

- **pool**：用户维护的具名集合，语义是「这几张属于一组」；
- **parent/child**：帖子之间的衍生关系，语义是「这张是那张的修正/后续/不同版本」。

### 决定（2026-11-01）：拉整棵树

**导入单位 = 完整的 parent/child 树**，详见 §13。

> ⚠️ 早期曾决定「只把 `parent_id` 写进 sidecar、不自动拉链」，**已废弃**。
> 废弃原因：用户的真实需求就是整个系列，而且 2026-11-01 已明确
> **一张图 = 一个 work**，不再把树拉平成一个 work，
> 所以当时“会丢失谁衍生自谁”的担心不成立——关系由 `work_edge` 保留。

### 现状盘点（实测时校对）

| 能力 | 状态 |
|---|---|
| `DanbooruPostDto` 声明 `parentId` | ❌ 未声明（需补）|
| 沿 parent/children 遍历 | ❌ 未实现（§13 要求）|
| Pool（`/pools/{id}.json`） | ❌ 不做（§13.5）|
| Artist 层级 | ❌ 不做（只认 `/posts/`）|

> 所以「能不能把这些有父子关系的 post 串起来」的答案是：
> **现在不能，连 `parent_id` 都还没解析。**
