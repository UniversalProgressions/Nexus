# core:gallerydl

[gallery-dl](https://github.com/mikf/gallery-dl) 部分功能的 **Kotlin 复刻版**（独立实现，非上游官方 Android 版本）。

> ⚠️ **署名与合规**
> 上游是 GPL-2.0 的 Python 项目，位于 [`repos/gallery-dl/`](../../repos/gallery-dl/)（git subtree，只读参考，不参与构建）。
> 本模块参考其**行为契约**编写，不逐行翻译、不复制粘贴上游代码。
> 完整声明见根目录 [`NOTICE`](../../NOTICE)。

## 实现范围

**只做按需实现，不是全量移植。** 当前只覆盖：

| 能力 | 状态 |
|---|---|
| Danbooru 单帖 URL 解析 | ✅ |
| Danbooru 单帖元数据获取（`/posts/{id}.json`） | ✅ |
| 图片文件下载（`.part` + rename 原子落盘） | ✅ |
| 元数据 JSON 旁车写盘 | ✅ |
| 标签搜索 / 列表分页 | ❌ 不做 |
| Pixiv / E-Hentai / Twitter 等其他站点 | ❌ 不做 |
| 配置文件、后处理器、ugoira 拆帧 | ❌ 不做 |

规格见 [`docs/spec/gallerydl.md`](../../docs/spec/gallerydl.md)。

## 职责边界

本模块**只负责网络与本地产出**，不做这些事：

- 不算 hash、不入库、不写标签（→ 上层扫描 / 导入器）
- 不管任务队列与重试调度（→ `service` 的任务队列）
- 不持久化凭据（→ 由调用方注入 `Authorization` 头值）

## 用法

```kotlin
val ref = DanbooruUrl.parse(sharedUrl) ?: return // null = 不支持的站点，属正常分支

val client = DanbooruClient(
    httpClient = OkHttpClient(),
    // 受限标签才需要：
    authorization = DanbooruClient.basicAuth(login = userName, apiKey = apiKey),
)

val result = DanbooruDownloads(client).downloadPost(ref, targetDir)
// result.mediaFile     —— 落盘的媒体文件，无可见文件时为 null
// result.sidecarFile   —— 同名旁车 JSON，总是存在
// result.tags          —— 已按分类解析好的标签
```

`DanbooruClient` 内部 1 req/s 节流（`minIntervalMillis`）、429 退避、404/403 不重试。
错误一律抛 [`GalleryDlException`](src/main/kotlin/io/github/universalprogressions/nexus/gallerydl/GalleryDlException.kt) 的子类。

## 测试

```bash
./gradlew :core:gallerydl:test
```

纯 JVM 测试，不依赖 Android 设备。
