# nhentai 客户端（`core:nhentai`）

> 状态：v1 · 2026-10-31 · 按需实现，非全量移植
> 相关：[data-model.md](data-model.md) · [tagging.md](tagging.md) · [gallerydl.md](gallerydl.md)

## 0. 出处声明

本模块的行为参考 **DiamondMiner88/nhentai**，用 Kotlin 独立重写。

| 项 | 值 |
|---|---|
| 上游 | https://github.com/DiamondMiner88/nhentai |
| 作者 | DiamondMiner88 |
| 许可证 | **MIT** |
| 语言 | TypeScript |
| 与本仓库的关系 | git subtree，位于 [`repos/nhentai/`](../../repos/nhentai/)，**只读参考，不参与构建** |

> MIT 许可证要求保留版权与许可声明。完整声明见仓库根 [`NOTICE`](../../NOTICE)；
> `repos/nhentai/LICENSE` 保留了上游原文。

### 逐个功能的来源对照

| 本模块的能力 | 参考的上游文件 | 说明 |
|---|---|---|
| gallery 元数据 `GET /api/gallery/{id}` | `src/api.ts` 的 `fetchDoujin` | 路径与错误处理 |
| API 根与主机常量 | `src/constants.ts` | `HOST_URL` / `IMAGE_URL` / `THUMBS_URL` / `API_URL` |
| 响应字段与类型 | `src/apitypes.ts` 的 `APIDoujin` / `APITag` / `APIImage` | 只取我们消费的字段 |
| 标题三态（english/japanese/pretty） | `src/doujin.ts` 的 `titles` | |
| **图片 URL 构造** | `src/image.ts` 的构造函数 | 见 §3 |
| 图片类型码 → 扩展名 | `src/image.ts` 的 `extensionConvert` | `p/j/g/w` → `png/jpg/gif/webp` |
| gallery 页面 URL | `src/doujin.ts` 的 `url` | `{HOST}/g/{id}` |
| scanlator 空串归一为 null | `src/doujin.ts` 构造函数 | |

### **未**移植的上游功能

按「按需实现」原则，以下**不实现**：

| 上游能力 | 原因 |
|---|---|
| `search` / `fetchHomepage` / `searchByTagID` | 只做单 gallery 导入，不做站内浏览 |
| `searchRelated`（相关推荐） | 同上 |
| `randomDoujin` / `randomDoujinID` | 同上 |
| `fetchComments` | 评论不入库 |
| **FlareSolverr 代理** | 绕过 Cloudflare 的方案，需要外部服务，暂不做 |
| `blacklistedTags` 过滤 | 我们的标签体系里没有「屏蔽」概念 |
| `doujinExists`（HEAD 探测） | 直接 fetch，404 即不存在 |

## 1. 用途

**手动导入**的第一环：用户在 nhentai 下载了 gallery 并解压到本地某目录后，
粘贴 gallery URL 让程序拉取源数据，用于：

- 确认这个本地目录对应哪个 gallery；
- 拿到标题、标签、页数，用于建 `Work` / `Asset` / `Tagging`。

## 2. URL 解析

接受（`NhentaiUrl.parse`）：

```
https://nhentai.net/g/{id}
https://nhentai.net/g/{id}/
https://nhentai.net/g/{id}/{slug}/      带标题 slug
https://nhentai.net/g/{id}/{page}/      旧式带页码
https://www.nhentai.net/g/{id}          www 主机
```

忽略 query 与 fragment。拒绝：非 `nhentai.net` 主机、带端口、非 `/g/` 路径、
非数字 id、`id <= 0`。

**返回 `null` 是正常分支** —— 用户可能粘贴了不支持的链接。

## 3. 图片 URL —— 最容易错的地方

> **`media_id` ≠ `gallery_id`。**

API 响应里两个都有，图片路径用的是 **`media_id`**：

```
页面：   {IMAGE_URL}/galleries/{media_id}/{page}.{ext}
封面：   {THUMBS_URL}/galleries/{media_id}/cover.{ext}
缩略图： {THUMBS_URL}/galleries/{media_id}/thumb.{ext}
```

`IMAGE_URL = https://i.nhentai.net`，`THUMBS_URL = https://t.nhentai.net`。

**页号是 1-based** —— 上游 `doujin.ts` 里 `pages` 数组是 0-based，
构造 URL 时用 `index + 1`。我们的 `NhentaiPage.pageNumber` 直接存 1-based，
避免调用方再算一次。

测试 `page urls use media id not gallery id` 专门钉住这一点。

## 4. 错误分类

上游把所有 API 错误塞进一个 `nhentaiAPIError`。我们按**可恢复性**分类型，
因为任务队列要靠这个决定重试策略：

| 情况 | 异常 | 重试 |
|---|---|---|
| 404 | `GalleryNotFound` | ❌ |
| 401/403（Cloudflare） | `Blocked` | ❌ |
| 429 | `RateLimited` | ✅ 退避 |
| 5xx / 网络中断 | `Network` | ✅ 退避 |
| JSON 解析失败 | `BadResponse` | ❌ |
| 未知图片类型码 | `IllegalArgumentException` | ❌ |

**图片类型码未知时直接抛** —— 拼出来的 URL 一定是错的，
静默跳过会产生难以排查的缺页。

## 5. 限流

nhentai 没有公开限流文档。默认 **1 req/s**（与 `core:gallerydl` 一致），保守选择。

## 6. 与手动导入流程的关系

```
用户：解压目录 + 粘贴 gallery URL
        ↓
NhentaiUrl.parse(url)          → galleryId
        ↓
NhentaiClient.fetchGallery()   → NhentaiGallery（标题/标签/页列表）
        ↓
用户确认「这个目录就是这个 gallery」
        ↓
导入器：目录里的文件 → Asset/Location；NhentaiGallery → Work + Tagging
```

**导入器尚未实现。** 本模块只负责取源数据那一步。

## 7. 待定

- 本地目录与 gallery 页数的**校验**：目录里 20 个文件但 gallery 有 24 页时，
  拒绝导入还是只导入匹配的部分？（倾向提示用户，不静默）
- 文件排序：nhentai 的页序由文件名数字决定，但用户解压出来的命名可能不统一。
- 是否缓存 `NhentaiGallery`（避免重复请求）—— 取决于导入频率。
