# pixiv（端点实测记录；首期实现见 artist-supplement）

> **状态：首期单作品已实现（2026-12-29）。** 本文是 2026-12-06 的**可行性验证结论**，
> 不是实现规格。
> 将来要做时先读这里，再决定布局与范围。
>
> **2026-12-29 后续：** Pixiv 已纳入“Danbooru 作者中心 + 本地补充”的首期范围。
> 新的设计基线见 [artist-supplement.md](artist-supplement.md)（ADR-AND-039）。
> 本文第 5 节的布局候选和旧 `/pixiv/{user_id}/` 方案已被取代；本页保留为端点和下载
> 约束的实测记录。网页 Ajax、WebView 登录态、Referer、无 App API、ugoira 暂不支持
> 等结论继续有效。

## 0. 结论先行

| 问题 | 答案 |
|---|---|
| 公开作品能匿名抓吗？ | ✅ 能。网页 ajax 端点直接可用，图片只需要 `Referer` |
| 需要 App API / client_secret 吗？ | ❌ 不需要。走网页端点（方案 B） |
| 图片下载要登录吗？ | ❌ 不需要，只要一个 `Referer` 头 |
| 动图（ugoira）能做吗？ | ❌ 不能（缺编码器），只能退化为 zip 或首帧 |
| 收藏 / 关注 / R-18？ | ⚠️ 依赖用户登录态，网页路径尚未验证 |

## 1. 为什么不用 App API

`repos/gallery-dl/gallery_dl/extractor/pixiv.py`（1410 行）当前实现走的是
**`app-api.pixiv.net` + OAuth refresh_token**：

```
refresh_token
  → POST https://oauth.secure.pixiv.net/auth/token
      client_id / client_secret（硬编码在源码里）
      X-Client-Time + X-Client-Hash = md5(time + HASH_SECRET)
  → Bearer access_token（缓存 1 小时）
  → 请求头伪装 iOS App：
      App-OS: ios / App-OS-Version: 16.7.2 / App-Version: 7.19.1
      User-Agent: PixivIOSApp/7.19.1
      Referer: https://app-api.pixiv.net/
```

不用它的三个理由：

1. **需要用户跑 OAuth**（`gallery-dl oauth:pixiv`）才能拿到 refresh_token；
2. `client_secret` 属于第三方 App，**随时可能被 revoke**，一换全线失效；
3. **冒用 App 身份**，在 ToS 上是灰色地带。

Nexus 选择**方案 B**：用网页端点，登录态来自用户自己在采集页里的登录。

## 2. 实测端点（2026-12-06，匿名，PC 网络）

> 全部为**未登录**状态下的实测。带 `Referer: https://www.pixiv.net/`。

| 端点 | 结果 | 用途 | 备注 |
|---|---|---|---|
| `GET /ajax/illust/{id}` | **200** | 单作品元数据 | 返回 **58 个字段**，156KB |
| `GET /ajax/illust/{id}/pages` | **200** | 多页作品的每页 URL | 数组顺序即页序 |
| `GET /ajax/user/{uid}/profile/all` | **200** | 画师全部作品 | 94KB，`illusts` 是 `{id: null}` 映射 |
| `GET /ajax/search/artworks/{kw}` | **200** | 搜索 | 含 `xRestrict` / `sl` |
| `GET /ranking.php?mode=daily&format=json` | **200** | 排行榜 | 63KB |
| `GET i.pximg.net/img-original/…` | **200 / 403** | 原图 | **带 Referer 200，不带 403** |
| `GET /ajax/illust/{id}/ugoira_meta` | 404 | 动图元数据 | 非动图作品返回 404，先看 `illustType` |
| `GET /ajax/user/{uid}/illusts?…` | **400** | 画师作品列表 | 路径或参数不对，不是权限问题 |
| `GET /ajax/user/{uid}/bookmarks/artworks?…` | **404** | 收藏夹 | 路径不对，或需登录（未区分） |

### 实测的 403 / 200 证据

```
原图：https://i.pximg.net/img-original/img/2026/12/04/12/00/30/152819011_p0.jpg

不带 Referer              → HTTP 403（空正文）
Referer: https://www.pixiv.net/
                          → HTTP 200  image/jpeg  2,402,007 bytes
```

## 3. 元数据字段（`/ajax/illust/{id}` 里用得上的）

| 字段 | 含义 |
|---|---|
| `illustId` / `illustType` | `illustType`: 0 插画 / 1 漫画 / 2 动图 |
| `xRestrict` / `sl` | 年龄分级标记 |
| `userId` / `userName` | 画师（`userId` 就是布局里的 `{user_id}`） |
| `pageCount` / `width` / `height` | 页数与尺寸 |
| `illustTitle` / `createDate` / `uploadDate` | 标题与时间 |
| `isOriginal` | 是否原创 |
| `bookmarkCount` / `likeCount` / `viewCount` | 计数 |
| `urls` | `{ mini, thumb, small, regular, original }` |
| `tags.tags[]` | `{ tag, translation }`，翻译名在 `translation` 里 |

## 4. 下载

- **必须**带 `Referer: https://www.pixiv.net/`，否则 403。
- 文件名形如 `{illustId}_p{n}.{ext}`，扩展名从 URL 取（jpg / png / gif）。
- **图片下载不需要登录态** —— 只有需要登录的元数据端点才需要 cookie。
- 多页作品的页序 = `/pages` 返回的数组顺序。

### 动图（ugoira）—— 做不了

`illustType == 2` 时，`/ugoira_meta` 只给一个 **zip 地址 + 每帧的延时数组**。
gallery-dl 靠外部 `ffmpeg` 合成 mp4/gif。

Android 上：
- 没有 ffmpeg（除非打包几十 MB 的 native 库）；
- 用 `MediaCodec` 把**可变延时**的帧序列编码成 mp4 要自己写时基与封装。

所以当前只能：**存 zip**，或**只存首帧**。这不是"支持动图"，要在 UI 上说清楚。

## 5. 实现前必须先定的：布局

现有 `LibraryPath.Pixiv` 是：

```
pixiv/{user_id}/            单页作品平铺
pixiv/{user_id}/{workId}/   多页作品建子目录
```

**问题**：高产画师会有上千个单页作品平铺在同一个目录里 —— 正是
`storage-layout.md` 里为 nhentai 分桶解决的那个 FUSE 大目录问题
（实测 5000 项时 `ls` 要 0.91 秒）。

候选方案（**未定**）：

| 方案 | 形态 | 代价 |
|---|---|---|
| A | 一律 `pixiv/{uid}/{workId}/` | 目录多一层，文件管理器里翻得慢一点 |
| B | 按 workId 分桶 `pixiv/{uid}/{id/1000}/{id}/` | 和 nhentai 一致，但多两级 |
| C | 保持平铺 | 高产画师目录会失控 |

## 6. 待验证 / 做不到

| 项 | 状态 | 说明 |
|---|---|---|
| R-18 匿名可见性 | ❓ 未验证 | 需要已知 R-18 id 做登录前后对比 |
| 收藏夹端点的正确路径 | ❓ 未验证 | 试的路径返回 404；可能需登录 |
| 限流阈值 | ❓ 有意未测 | 测它要打几百次请求，可能触发风控 |
| 动图合成 | ❌ 做不到 | 缺编码器 |
| 小说 | ⛔ 未考虑 | 是另一套 id 与端点（`/v2/novel/*`） |

## 7. 如果实现，建议顺序

1. **定布局**（第 5 节）—— 改布局要迁移，越晚越贵；
2. 单作品导入（≤ 4 页）—— 验证元数据、Referer、落盘、sidecar；
3. 画师同步 —— N+1 请求，必须节流（约 1 请求/秒）且能中断；
4. 动图 / 登录态 / 收藏 —— 难度和不确定性都最高，最后做。

## 8. 出处

- 行为参考：`repos/gallery-dl/gallery_dl/extractor/pixiv.py`（**GPL-2.0**）。
  只作**行为**参考，**不逐行翻译、不搬运代码**（见 `NOTICE` 与 ADR-AND-032）。
- 端点与字段：2026-12-06 实测，见第 2 节的表。
