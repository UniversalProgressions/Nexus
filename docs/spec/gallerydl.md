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
