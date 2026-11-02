# Gallery-dl Kotlin 重写（Danbooru 子集）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[tagging.md](tagging.md) · [ingest.md](ingest.md)

## 1. 范围

只做 **Danbooru 单帖**：

- URL → 帖子元数据 → 下载文件 → 写旁车 JSON；
- 不做 tag 搜索、列表分页、Pixiv、E-Hentai；
- 不追求覆盖原项目的站点数量。

## 2. URL

接受：

- `https://danbooru.donmai.us/posts/{id}`
- `https://danbooru.donmai.us/post/show/{id}`
- `*.donmai.us` 镜像、`donmai.moe`
- 忽略 query/fragment

拒绝：非 `posts/post` 路径、非数字 id、非白名单主机。

## 3. API

`GET https://danbooru.donmai.us/posts/{id}.json`

需要的字段：

- `id`、`rating`、`source`、`created_at`、`md5`
- `file_url`、`large_file_url`、`file_ext`、`file_size`
- `tag_string_general` / `_artist` / `_copyright` / `_character` / `_meta`

标签按分类字段拆分，去重；`tag_string` 是并集，不用它做分类。

## 4. 认证与限流

- 公开帖子不需要认证；
- 受限标签需要 HTTP Basic：用户名 + API key；
- 凭据存 app 私有存储，不进日志、不进备份明文；
- `User-Agent` 固定；
- 默认 1 req/s；429/5xx 退避重试；404 不重试；
- 同一 post 有缓存，避免重复请求。

## 5. 下载

- `file_url` 可能是相对路径，按站点根解析；
- `file_ext == "zip"`（ugoira）→ 用 `large_file_url`（webm），不拆帧；
- 文件名用 CDN basename；
- 下载到目标目录，`.part` + rename，校验大小（未知大小则跳过）；
- CDN 403/404：记录错误，不重试无限。

## 6. 旁车 JSON

```json
{
  "site": "danbooru",
  "id": "1234567",
  "url": "https://danbooru.donmai.us/posts/1234567",
  "rating": "s",
  "tags": [{"name": "1girl", "category": "general"}],
  "files": [{"url": "...", "name": "abc.png", "size": 123}]
}
```

- 与媒体同名（`abc.png` → `abc.json`）；
- 导入器消费；扫描器忽略 JSON；
- 字段变更要兼容旧旁车。

## 7. 去重与刷新

- `external_ref(site, post, page)` 唯一；
- 同一 post 重复下载：已存在则跳过/刷新；
- 文件 hash 相同 → 复用 asset；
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
- ugoira 回退；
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

当前仅实现：**Danbooru 单帖 → 图片下载 → metadata JSON 旁车**。
其余（标签搜索、列表分页、其他站点、配置系统、后处理器、ugoira 拆帧）**均未实现**，按需再加。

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
- 用户在 UI 上能看到「47 张里成功 46、失败 1」，并重试失败的那几张。

**不回滚**。理由：下载是幂等的，重试便宜；
而回滚要删已落盘的几十个文件，风险更大（万一只删一半）。

### 13.5 Pool 不参与导入

**完全不管 pool。** 理由见 §12 的反面案例（一条 post 属 20 个 pool）。

但 pool 信息仍可写进 sidecar 作元数据（如果以后拿到），
只作展示，不影响导入范围。

---

## 12. 三种「组」：Pool / Parent-Child / Artist

> 2026-11-01 实测补充。

Danbooru 上有三种看起来都像「一组图片」的东西，**但语义与边界完全不同**：

| 类型 | 边界从哪来 | 有顺序吗 | 基数 |
|---|---|---|---|
| **Pool** | `/pools/{id}.json` 的 **`post_ids` 数组** | ✅ 站点权威 | 多对多（一 post 可属多 pool）|
| **Parent/Child** | 帖子上的 **`parent_id`** 单亲链/树 | ❌ 无顺序概念 | 一个 post 只有一个 parent |
| **Artist 散图** | `tag_string_artist` 标签匹配 | ❌ | 搜索式，无权威边界 |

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
