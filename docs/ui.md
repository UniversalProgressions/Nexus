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

**自己解码，不走系统 API**（ADR-AND-018）：

- 库里的图在**真实路径**下，不是 `Uri`；库根又有 `.nomedia`，
  它们**不在 MediaStore 里**，`ContentResolver.loadThumbnail` 无条目可用；
- `BitmapFactory` **两遍解码**：先 `inJustDecodeBounds` 读尺寸，
  算 `inSampleSize`，再按采样率解 —— 内存与目标尺寸成正比，与源图无关；
- 缓存到 `cacheDir/thumbs-v1/`，键 = 路径 + mtime + 目标尺寸，自然失效。

实现：`app/.../library/Thumbnails.kt`。

大图查看器另有一套解码（`decodeFull`，上限 2048px）：
比缩略图大，但不能解原尺寸 —— 一张 3000px 的页解开就是 36 MB。

## 查看器

一个作品点进去怎么“看”，**由成员的 `MediaKind` 决定** ——
不同媒体的浏览方式天然不同，不能硬塞进同一个组件。

| `MediaKind` | 查看器 | 状态 |
|---|---|---|
| `Image` | **[`PageViewerScreen`]** 分页大图（缩放 + 翻页）| ✅ 已实现 |
| `Text` | **[`TextViewerScreen`]** 全文阅读 | ⏳ **待实现**（优先级最高，成本最低）|
| `Video` | 播放器（Media3）| 🅿️ 预留 |
| `Audio` | 播放器（Media3）| 🅿️ 预留 |

### 做之前要补的三个缺口

| 缺口 | 现状 | 需要做什么 |
|---|---|---|
| `MediaKind` 没有 `Text` | 只有 Image/Video/Audio/Archive/Other | 加一个枚举值（`wireName = "text"`）|
| 扫描不收文本 | `LibraryScanner.MEDIA_EXTENSIONS` 不含 `.txt` 等 | 加 `TEXT_EXTENSIONS`，归类为 `MediaKind.Text` |
| 导入只收图片 | `GalleryImporter.IMAGE_EXTENSIONS` 写死了图片 | 按需放宽（至少让用户能手动指定要导入哪些扩展名）|

> [!NOTE]
> **视频/音频已经“半个”能用了**：扫描与 `MediaKind` 都已支持，
> 缺的只是导入（只收图片）与查看器。所以做视频/音频时，
> 改动面比文本小 —— 文本要先补模型与扫描。

> [!IMPORTANT]
> **文本查看器是通用的，不是字幕专用。**
> 任何 `.txt` / `.md` / `.json` / `.log` 等文本文件都应该能在里面打开。
>
> `subtitle`（字幕）只是 `WorkAssetRole` 的一种，与「文本文件」是两个维度：
> 字幕文件用文本查看器打开，是因为它**恰好是文本**，
> 而不是因为查看器为字幕而做。

### 分流的决策点

分派发生在**作品详情页**（点成员时），不在查看器内部：

```
点一个成员
  ↓
按 MediaKind 选查看器
  ├─ Image → PageViewerScreen(paths, initialIndex)   // 整本的页列表
  ├─ Text  → TextViewerScreen(path)                   // 单文件
  ├─ Video → VideoPlayerScreen(path)                  // 预留
  └─ Audio → AudioPlayerScreen(path)                  // 预留
```

注意图片与其他三类的差别：图片是**一组有序的页**（可翻页），
而文本/视频/音频是**单个文件**（没有“下一页”）。
所以 `PageViewerScreen` 接 `List<String?>`，其他接 `String`。

## 通用交互模型

四种查看器共享同一套操作习惯 —— **用户不需要为每种媒体重新学习**：

| 手势 | 行为 | 适用 |
|---|---|---|
| 单击中间 | 切换沉浸（隐藏/显示工具栏）| 全部 |
| 单击左/右边缘 | 上一页 / 下一页 | **仅图片**（其他没有页）|
| 左右滑动 | 翻页 | **仅图片** |
| 双击 / 双指缩放 | 缩放 | 图片；文本可选（字号）；音视频不适用 |
| 返回手势 / 返回按钮 | 退出查看器 | 全部 |
| **翻到首/末页时继续翻** | **跳到上一个 / 下一个 work** | 图片 |

> 文本查看器虽然没有“页”，但仍然应该支持
> **单击中间切换工具栏** —— 否则看长文的时工具栏一直挡着很恼人。

### work 之间翻页（已实现）

页内翻到头后，再翻会跳到**上一个 / 下一个 work**。

| 项 | 决定 |
|---|---|
| **顺序** | **库列表顺序**（屏幕上看到的那个顺序）|
| **边界** | **停住，不循环** |
| **触发** | 在第 1 页继续向前 / 最后一页继续向后 |

**为什么按库列表顺序**：「看完一个翻下一个」天然对齐用户在同一屏看到的顺序。

**为什么不循环**：循环会让人永远出不去。

> [!NOTE]
> 这里实现的是「**work 之间**」的翻页，而不是「**同一棵树内**的 siblings 切换」。
> 后者（上下滑切 sibling）已定方向但 **暂缓** —— 它需要先想清楚
> 「一棵树到底是一个 work 还是多个 work」，而当前模型是**一张图 = 一个 work**
> （见 gallerydl.md §13.2）。

### 两个 Compose 陷阱（真机跮过）

**① `rememberPagerState(initialPage = …)` 只生效一次**

`initialPage` **只在首次组合时读**。而查看器的页列表是异步加载的：

```
首次组合：paths = []     → initialPage = 3.coerceIn(0, 0) = 0
加载完成：paths = [60 项]  → pagerState 仍记着 0
```

现象：**点第 N 页永远打开第 1 页**。

修法：页列表就绪后用 `LaunchedEffect(initialIndex, paths.size)` 显式
`scrollToPage(target)`（用 `scrollToPage` 而不用 `animateScrollToPage` ——
首帧就位不应有「从第 1 页滑过去」的动画）。判定逻辑在
`PageViewerScreen.initialPageFor()`（纯函数，有 `InitialPageTest`）。

**② 空列表时 `page >= paths.size` 恒为 true**

`paths` 为空时 `0 >= 0`，所以**任何翻页手势都会跳到相邻 work** ——
用户刚进来时手一抖就换书了。

修法（两层）：查看器内部在 `goTo()` 里直接 `return`；
调用方再把回调置空（`readyId = workId?.takeIf { !detail.loading }`）。

> 这两个 bug 是同一个根源：**把「数据已加载」当成理所当然**。
> 只要状态是异步来的，所有依赖它的初值都要重新想一遍。

## 悬浮窗：剪贴板检查

在其他应用里点一下就能知道「刚复制的链接能不能用 Nexus 处理」。

### 剪贴板的两条硬限制（都真机跮过）

**① 后台读不到 —— overlay 窗口不算「有焦点」**

Android 10+ 只允许**有焦点的应用**读剪贴板。而
`TYPE_APPLICATION_OVERLAY` 窗口**不算有焦点** ——
即使它可见、即使刚被点击，应用在后台时 `getPrimaryClip()` 返回 `null`。

> 这意味着：**悬浮窗自己读不到剪贴板**。这不是权限问题，是设计如此。

修法：点悬浮球时启动 `ClipboardCheckActivity`，借它的前台身份读。
用 `Theme.Nexus.Transparent`（透明背景 + 无动画 + `excludeFromRecents`），
视觉上是一个浮层卡片而不是「切了应用」。

**② `onCreate` 里读不到 —— 要在 `onWindowFocusChanged` 之后**

`onCreate` 时窗口还没 attach 完，系统尚未把本应用当作「有焦点」。

现象：**第一次打开读不到，退出再进就正常了。**

```
onCreate()                    ← 读 → null
onWindowFocusChanged(true)    ← 第一个「确定拿到焦点」的时刻，读才有值
```

从后台启动（悬浮窗拉起）时这个时序问题更明显。
修法：读取挪到 `onWindowFocusChanged(hasFocus = true)`，并用
`hasRead` 标志防止焦点反复变化时重复读。

### 能力现状

| 站点 | 结果 |
|---|---|
| **danbooru** | ✅ `Supported` → 显示「打开应用」 |
| **nhentai** | ⚠ `RecognizedButUnavailable` —— **只能取元数据，不能下载图片** |
| **pixiv** | ⚠ `RecognizedButUnavailable` —— 没有客户端 |
| 其他 | ✗ `Unrecognized` —— 显示主机名与原因 |

> nhentai 那条最关键：应用里确实有 nhentai 导入，但那是
> 「**登记用户已有的文件夹**」，不是从链接下载。
> 返回 `Supported` 会给用户一个点了没用的按钮。
> 这条由 `LinkAnalyzerTest` 钉住。

判断逻辑在 `LinkAnalyzer`（`core:importer`），与 UI 无关、可单测。

实现上，这套交互应该抽成共享的 modifier / 包装 Composable，
而不是每个查看器各写一遍。目前 `PageViewerScreen` 里是内联的，
**加文本查看器时应该顺势抽出来**。

## 大图查看器交互

见 `PageViewerScreen.kt`。按宽度三等分：

```
┌─────────┬─────────┬─────────┐
│ 上一页  │ 工具栏  │ 下一页  │
└─────────┴─────────┴─────────┘
```

| 手势 | 行为 |
|---|---|
| 单击左 1/3 | 上一页 |
| 单击右 1/3 | 下一页 |
| 单击中间 1/3 | 切换沉浸（隐藏工具栏） |
| 左右滑动 | 翻页（`HorizontalPager`） |
| **上下滑动** | **切换 siblings（Danbooru）** |
| 双击 | 在 1x / 2.5x 之间切换 |
| 双指缩放 | 1x–4x（**任何缩放级别下都可用**）|
| 单指拖动 | 仅在已放大时平移，**夹紧在边界内** |

### Danbooru：上下滑动切换 siblings

Danbooru 的 parent/child 关系有两个方向，正好对应两个手势轴：

```
        12175617           ↑
          │                │  上下滑：切换 siblings
      12201102  ←─ ── ──   │   （同一 parent 下的不同版本）
        ╱     ╲            │
  12132894   12201500      ↓

  ←───── 左右滑：翻页（parent → child，有序）─────→
```

| 方向 | 切什么 | 依据 |
|---|---|---|
| **左右** | work 的**成员**（parent → child 链）| 有先后顺序 |
| **上下** | 当前 post 的**兄弟**（同一 `parent_id`）| 并列，无顺序 |

**语义确认**：上下切换的是**当前这个 post 的兄弟**，不是整棵树。
即：翻到 `12132894` 时，上下滑切到 `12201500`；
翻到 `12201102` 时，上下滑切到它的兄弟（若有）。

实现上用一个嵌套的 `VerticalPager`：外层横向翻页，内层纵向切版本。
两个方向正交，不会重复之前 `detectTransformGestures` 那种手势冲突。

> [!NOTE]
> **没有 siblings 时不要露出上下手势** —— 否则滑了没反应会让人困惑。
> 顶部/底部的小箭头只在有兄弟时才显示。

> [!WARNING]
> **siblings 的集合可能在翻页后变化。** 每一页的 siblings 都不同，
> 所以 `VerticalPager` 的页面数必须在换页时重建（用 `key(postId)`）。

三个容易踩的点：

- **不做 RTL**。阅读方向由图片内容决定，而翻页用「左→右」最符合直觉。
- **放大时单击不翻页**。那时用户多半想平移看图，手一抖翻页会很恼人。
- **手势必须自己分流，不能用 `detectTransformGestures`**（见下）。

> [!WARNING]
> **`detectTransformGestures` 会吃掉 pager 的滑动。**
> 它一旦挂上就消费单指拖动，`HorizontalPager` 收不到手势
> → 滑动不能翻页（真机跮过）。
> 但也不能「只在已放大时才挂」—— 那样 **1x 下无法双指放大**，
> 因为检测器根本没挂上（同样在真机上跮到）。
>
> 所以改成一个 `awaitEachGesture` 自己看事件流，按手指数量分流：
> 多指 → 缩放+平移（消费）；单指+已放大 → 平移（消费）；
> **单指+1x → 不消费**，让给 pager。

> [!NOTE]
> **性能：缩放状态必须合成一块。**
> 早先 `scale` / `offsetX` / `offsetY` 是三个独立的 `mutableFloatStateOf`，
> 一次手势回调写三次 → 每帧多次状态失效 → 放大后拖动卡顿。
> 现在合成一个不可变的 `Transform`，一帧只失效一次；
> 而且 `graphicsLayer` 的属性在**绘制阶段**应用，不触发重组与重布局。

## URL 入口

- **Share sheet**（`ACTION_SEND` text/plain）→ 下载队列；
- `ACTION_VIEW` 处理支持的站点域名；
- 回到前台读剪贴板作为兜底（Android 10+ 后台读剪贴板受限）；
- **不做应用内 WebView**（至少现在）；原生 Compose 已经够；
- 不做浏览器扩展（手机不支持）。

## 工具链

**全部在 Windows 原生跑**（2026-12-01 实测后定的；之前计划过 WSL2）：

```
Windows:        代码、Gradle 构建、adb、截图、logcat
Android Studio: 只用于 Layout Inspector / Compose Preview 这类可视工具
真机:           USB 调试；或无线 ADB（adb pair / adb connect）
```

### 为什么不用 WSL2

早先的设想是「代码与 Gradle 放 WSL2 的 ext4，Android Studio 留在 Windows」。
实测后放弃，三个理由：

| 问题 | 说明 |
|---|---|
| 放 `/mnt/c` 更慢 | Gradle 走 drvfs 层，比原生 Windows 磁盘慢 |
| 放 ext4 又割裂 | Android Studio 只能经 `\\wsl$` 访问，反而更慢 |
| ADB 要额外打通 | USB 默认不进 WSL：用 usbipd 透传后 Windows 侧就看不见设备；否则只能走无线调试 |

原生 Windows 下实测：`:app:assembleDebug` 约 5 秒（热缓存）、`./gradlew test` 约 11 秒。

- 需要 JDK + Android SDK。具体路径、以及「Gradle 必须能写 `~/.gradle` 与 `~/.android`」
  这条硬前提，见 [`AGENTS.md`](../AGENTS.md) 的「这台机器上的环境」。
- 没有 Compose Preview 时，反馈方式是**真机截图 + `uiautomator dump`**，
  完整命令同样在 `AGENTS.md`。
