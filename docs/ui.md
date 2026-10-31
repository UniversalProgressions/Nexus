# UI 与工具链

> 状态：v1 · 2026-10-31

## 选择：Kotlin + Compose

| 方案 | 结论 | 原因 |
|---|---|---|
| **Kotlin + Compose** | ✅ 采用 | 原生平台能力、Media3、AI 对 Android/Kotlin 语料最熟 |
| Flutter | ❌ | UI 快，但平台集成仍要 Kotlin；Dart + Kotlin 两套；插件漂移 |
| WebView + Web UI | ❌（主 UI） | 没有浏览器复用需求；Compose 的媒体/手势体验更好 |
| Wails | ❌（Android） | Android 支持 experimental；cgo/NDK |

## AI 写哪种语言更好

- **Kotlin**：Android 平台 API、前台服务、权限、MediaStore、Intent 的语料最全；错误可诊断；
- **Flutter**：UI 生成快、热重载，但平台部分仍要 Kotlin，插件版本容易漂移；
- 结论：Android-only + 平台重 → Kotlin；AI 主要风险是 Gradle/AGP 版本，不是 Kotlin 语法。

## 版本

- **minSdk 30（Android 11）**：`MANAGE_EXTERNAL_STORAGE` 的门槛，一条存储路径；
- target/compile：最新稳定；用 `Build.VERSION.SDK_INT` 处理 33/34/35 行为；
- 固定 Gradle wrapper、AGP、Kotlin、Compose 版本，不让 AI 随手升级。

## 包名

```
applicationId / namespace: io.github.universalprogressions.nexus
```

- 发布后不改；
- Kotlin 子包：`.ui`、`.service`、`.data`；
- F-Droid 元数据沿用同一 ID。

## 屏幕（草案）

- 库：网格/列表、缩略图、多选；
- 搜索：标签前缀、AND/NOT；
- 标签：详情、审核、重命名/合并入口；
- 下载：URL 队列、进度、失败重试；
- 作品/集合：封面、成员、排序（按文件名/时间）；
- 播放：Media3/ExoPlayer，PiP；
- 设置：库根、权限、Wi-Fi/充电策略、备份。

## 缩略图

先问系统要，不自己做：

- `ContentResolver.loadThumbnail(uri, Size, signal)`（API 29+）：适合 MediaStore 里的媒体；
- `ThumbnailUtils.createImageThumbnail(File, Size, signal)` / `createVideoThumbnail`：适合文件路径；
- 系统解码器覆盖 JPEG/PNG/WebP，HEIF/HEIC 取决于系统；视频走 MediaMetadataRetriever/Media3；
- **系统 API 只返回 Bitmap，不提供持久缓存**；仍然要自己缓存到 app 目录，否则每次都要解码；
- 不支持/损坏的格式再考虑 ffmpeg/自定义解码，放到后面。

## URL 入口

- **Share sheet**（`ACTION_SEND` text/plain）→ 下载队列；
- `ACTION_VIEW` 处理支持的站点域名；
- 回到前台读剪贴板作为兜底（Android 10+ 后台读剪贴板受限）；
- **不做应用内 WebView**（至少现在）；原生 Compose 已经够；
- 不做浏览器扩展（手机不支持）。

## 工具链

```
WSL2: 代码、Go 测试、Gradle 构建
Windows: Android Studio（生成 baseline、Compose Preview、布局检查器）
真机: 无线 ADB（adb pair / adb connect）
```

- 项目放 WSL2 ext4，不放 `/mnt/c`；
- 日常 `./gradlew assembleDebug` + `adb install` + `adb logcat` + 截图；
- 没有 Compose Preview 时，真机截图 + `uiautomator dump` 作为反馈；
- 需要 JDK + Android SDK cmdline-tools；Windows SDK 的 `.exe` 不能给 Linux Gradle 用。
