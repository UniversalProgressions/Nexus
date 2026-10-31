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

> **nhentai 只是元数据来源，不是下载来源。**

用户手上已有一个 gallery 文件夹，来源不限：

- 可能来自 nhentai 官方下载；
- 也可能是别处拿到的**去广告纯净版**（nhentai 上常夹带广告图，被剔除了）。

所以我们**不做下载**，只做一件事：按用户粘的 URL 拉取元数据，
**写成 JSON 旁车**放在文件夹旁边，供后续导入使用。

### 1.1 为什么不记录页数

去广告后图片数量比 nhentai 上显示的少，是**常态而不是异常**。
页数因此不属于有效信息：

- `NhentaiGallery` **没有** `pages` 属性（类型系统层面就禁止校验）；
- `NhentaiSidecar` 不写 `num_pages`；
- 封面 / 缩略图 URL 也不再构造（只有封面保留，以后做占位图可能用）。

这样调用方不会误以为「应该核对数量」。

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

## 3. 封面 URL —— 最容易错的地方

> **`media_id` ≠ `gallery_id`。**

API 响应里两个都有，图片路径用的是 **`media_id`**：

```
封面： {THUMBS_URL}/galleries/{media_id}/cover.{ext}
```

`THUMBS_URL = https://t.nhentai.net`。

页面图片（`i.nhentai.net/.../{page}.{ext}`）**不构造** —— 我们不下载。

测试 `cover url uses media id not gallery id` 专门钉住这一点。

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

## 6. 旁车 JSON

文件名：**固定 `nhentai.json`**，与媒体文件同目录。

### 6.1 为什么是固定名

我们**用文件夹划分 gallery**：一个目录就是一本漫画的全部页面，
不会把多本混在同一目录。因此目录内只会有一份旁车，固定名就够，
导入器也不用扫文件名去找。

> 与 `core:gallerydl` 的旁车语义**不同**：那边是「一个媒体文件一个同名 JSON」
> （`abc.png` → `abc.json`），因为 Danbooru 的帖子就是单张图。
> 两套规则不能互换。

```json
{
  "site": "nhentai",
  "id": 123456,
  "url": "https://nhentai.net/g/123456",
  "titles": {
    "english": "English Title",
    "japanese": "日本語タイトル",
    "pretty": "Pretty Title"
  },
  "cover": "https://t.nhentai.net/galleries/987654/cover.jpg",
  "tags": [
    {"name": "ahegao", "category": "general", "source_id": 1, "source_type": "tag"},
    {"name": "some_artist", "category": "artist", "source_id": 2, "source_type": "artist"}
  ]
}
```

设计要点：

- `category` 用**我们的**分类名，不用 nhentai 的原始类型（后者在 `source_type`）；
- `source_id` / `source_type` 保留溯源信息，便于以后重新映射；
- **没有** `num_pages`、没有 `pages` 数组（见 §1.1）；
- 新增字段必须有默认值，保证旧文件能读（`ignoreUnknownKeys` + 默认值）；
- 固定名 `nhentai.json` 与 Danbooru 的 `abc.json` 命名空间不重叠，同目录不会冲突。

## 7. 完整流程

```
用户：指向 gallery 文件夹 + 粘贴 gallery URL
        ↓
NhentaiUrl.parse(url)          → galleryId
        ↓
NhentaiClient.fetchGallery()   → NhentaiGallery（标题 / 标签 / 封面）
        ↓
NhentaiGallery.toSidecar()     → NhentaiSidecar
        ↓
写入 <文件夹>/*.nhentai.json
        ↓
（后续）导入器消费旁车 → Tagging / external_ref
```

**导入器尚未实现。** 本模块只负责前四步。

## 8. 待定

- 是否缓存 `NhentaiGallery`，避免重复请求 —— 取决于导入频率。
- 标签导入到词表时，nhentai 的 tag 名与 Danbooru 的命名习惯不同（前者空格，后者下划线），
  需要规范化；具体规则待定。
- 目录里已有 `nhentai.json` 时，重新拉取是**覆盖**还是拒绝？
  （倾向覆盖，但要保留用户可能手改过的字段 —— 待定）
