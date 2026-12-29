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

- **minSdk 31（Android 12）**：平台 AVIF 解码从 31 开始（走 `ImageDecoder`）；
  `MANAGE_EXTERNAL_STORAGE` 门槛已满足，仍只有一条存储路径；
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

## 库页面（已实现）

- 网格：Danbooru 本地 parent/child 树是**一张虚拟系列卡**（根 post 作封面/标题，
  角标「系列」），其他 work 各一张卡；单成员树仍按原逻辑直接进查看器/作品详情。
- 系列详情：按 DFS 先序列出全部成员（根标「根」）；有筛选时仍显示全部成员，
  命中的 work 高亮并标「匹配」；顶栏可进入成员多选，也可删除整个系列。
- 搜索浮层：标题、标签和**来源**存草稿，点「应用」一次提交；标签是 AND，支持任意数量；
  来源多选是 OR、不选=全部，和标题/标签整体是 AND。来源选项从库里实际出现的
  `source.site` 动态生成（含「手动 / 无来源」），并显示各类 work 数；未来新增站点自动出现。
  已应用来源在顶部摘要以「来源 · Danbooru」chips 展示，可单独移除或清空。
  系列任一成员命中就保留整张卡，卡片标「匹配 N」。
- 排序菜单：添加时间（新/旧）与 Danbooru 根 post ID（新/旧）；
  ID 排序时非 Danbooru work 排在有 ID 的后面；默认添加时间新→旧。
- 删除复用批量删除预演/二次确认；删后重新从 work_edge 推导，树可能拆分或合并，
  根与封面随之更新（ADR-AND-034 / 035）。

## 作者中心（已实现）

- 库顶栏「作者」入口进入作者中心：合并本地关注名单（`artists/followed.json`）与已有
  `work_artist` 关联的 artist id；支持输入 Danbooru artist id 关注/取消关注，以及
  「回填 Danbooru 作品作者」（artist 标签精确匹配，多候选/未匹配不猜测）。
- 作者页显示资料、别名、组合名、平台账号（inactive 标记）和关注状态；作品分
  「Danbooru 作品」「Pixiv 本地补充」「其他关联作品」三个分区并标来源。
- Pixiv 作品详情显示当前作者关联和「重新匹配作者」入口：按 Pixiv userId 直查
  Danbooru artist_urls，唯一候选需确认、多候选由用户选择；绑定保留 manual 关联并
  重写 sidecar artists[]，不重新下载图片。
- 没有作者关联的作品仍正常出现在库列表；关注/回填不会自动变成作品标签或训练 caption。

## 统一下载队列（已实现）

- 从「导入」首页的「下载队列」卡片进入统一队列页；Pixiv 下载页也有「查看全部下载队列」
  入口。队列页读取统一队列广播的全量任务，**不按来源过滤**。
- 任务按状态分区：正在下载、排队中、已暂停、失败/已取消、已完成；每张任务卡显示
  来源标题、URL/收藏 id、状态、进度文字/进度条与错误信息。排队任务明确显示
  「前面还有 N 个任务」；正在运行的任务显示进度条和 `done/total message`。
- 每张卡支持暂停、继续、取消、重试、移除记录；页面支持暂停全部队列、恢复全部队列、
  清除已完成。队列仍是同一时间只执行一个任务（串行），不改变这一设计。
- 底栏左侧「任务 N」和采集页「导入 · N」改为统一队列的活跃任务数，Pixiv、Danbooru、
  nhentai、e-hentai、收藏同步都会计入。
- Pixiv 下载页按路由隔离 ViewModel，URL 变化立即从当前队列重算当前作品任务；
  当前作品任务与“后台正在运行的其他任务”分开显示。通知栏显示运行任务进度以及
  排队任务数量，入队提示会区分是否已有任务在前。

## 缩略图

**自己解码，不走系统 API**（ADR-AND-018）：

- 库里的图在**真实路径**下，不是 `Uri`；库根又有 `.nomedia`，
  它们**不在 MediaStore 里**，`ContentResolver.loadThumbnail` 无条目可用；
- `BitmapFactory` **两遍解码**：先 `inJustDecodeBounds` 读尺寸，
  算 `inSampleSize`，再按采样率解 —— 内存与目标尺寸成正比，与源图无关；
- 缓存到 `cacheDir/thumbs-v2/`，键 = 路径 + mtime + 目标尺寸，自然失效。

实测的缓存形态（2026-12-20，本机，v2）：

| 项 | 值 |
|---|---|
| 文件格式 | **WebP lossy q80**（`Bitmap.compress(WEBP_LOSSY, 80)`） |
| 文件名 | `{hash}.webp`，hash = `路径|mtime|目标尺寸` 的哈希 |
| 目标尺寸 | 库网格 **256**；作品详情页 **200**；视频 / ugoira / GIF 的首帧按 `targetSize * 2`（400 / 512）解 |
| 实际尺寸 | `inSampleSize` 只能是 2 的幂：结果 **≥ 目标、< 2× 目标**（目标 256 → 256–512）；**原图小于目标时不放大**，保持原尺寸 |
| 解码配置 | `RGB_565`（无 alpha、内存减半）；GIF/WebP 走 `ImageDecoder` 的路径可能是 `ARGB_8888` |
| 内存缓存 | `CoverCache` LRU，按字节计，取堆的 1/8 |
| 本机实测 | 切换前 v1 PNG 496 个 / 约 78 MB；切换后 5 屏滚动生成 44 个 WebP / 约 1.15 MB；7 个同键样本旧 PNG 平均约 214.5 KB → WebP 平均 26.1 KB（-87.9%） |

> 为什么不是精确 256：采样率只支持 2 的幂（避免昂贵的重采样），所以缓存图会比目标略大
> （最多 2 倍），显示时由 Compose 的 `ContentScale` 缩小 —— 高 DPI 屏上反而更清晰。

### 缓存格式：WebP lossy q80（v2，2026-12-20 已实施）

缩略图不是源文件：256–512px 下 q80 画质够用，体积却比 PNG 小很多；`BitmapFactory`
解码 WebP 也快。比较：

| 格式 | 编码 | 解码 | 体积（256–512px） | alpha | minSdk 31 |
|---|---|---|---|---|---|
| PNG（旧 v1） | 快 | 快 | 50–150 KB（本机样本更高） | ✅ | ✅ |
| **WebP lossy q80（v2 现状）** | 快 | 快 | 本机同键样本平均约 26 KB | ✅ | ✅（API 30 有 `WEBP_LOSSY`） |
| WebP lossless | 快 | 快 | 30–80 KB | ✅ | ✅ |
| **AVIF** | **`Bitmap.CompressFormat` 没有**，要 libavif/NDK，且编码慢 | 较慢（软解） | 8–30 KB | ✅ | 解码仅 API 31+ |

结论：

- **v2 使用 WebP lossy q80**（`CACHE_VERSION = "v2"`、后缀 `.webp`）；旧 PNG 缩略图不可复用，
  `Thumbnails.cacheDir()` 首次创建 v2 目录时会删除旧 `thumbs-v1`，避免遗留占空间；
- **AVIF 仍不用于缩略图缓存**：minSdk 31 已能解码 AVIF，但 API 37 的
  `Bitmap.CompressFormat` 仍没有 AVIF；要自己带 libavif 等 native 编码器，编码慢、APK 变大。
  等 Android 原生提供 AVIF 编码 API 后再重新评估 AVIF 缩略图；
- 缩略图缓存**每次滚动都要解码**（内存 LRU 未命中时），所以**解码速度比编码速度更重要**——
  这也是优先 WebP、暂不 AVIF 的原因之一。
- 实现：`Thumbnails.kt`（版本 / 后缀 / 旧目录清理）、`CoverImage.kt`（WEBP_LOSSY q80 写入）。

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
| 单击任意位置 | 切换沉浸（隐藏/显示工具栏）—— **不做左右分区** | 全部 |
| 左右滑动 | 翻页 | **仅图片** |
| 双击 / 双指缩放 | 缩放 | 图片；文本可选（字号）；音视频不适用 |
| 返回手势 / 返回按钮 | 退出查看器 | 全部 |
| **翻到首/末页时继续翻** | **跳到上一个 / 下一个 work（Danbooru 关系树内是上/下一个 post）** | 图片 |

> 以前有过「单击左/右 1/3 翻页」，已取消：翻页本身有滑动，
> 边缘点击属于重复入口，还容易误触。现在点哪儿都一样。
>
> 文本查看器虽然没有“页”，但仍然应该支持
> **单击任意位置切换工具栏** —— 否则看长文的时工具栏一直挡着很恼人。

### 返回时保留浏览位置（全局规则，2026-12-29）

**点返回回到上一屏时，必须尽量回到离开前的浏览位置，而不是顶部。**

- 所有顶层路由都包在 `SaveableStateHolder.SaveableStateProvider(route.encode())` 里，
  路由返回同一 key 时恢复该屏的 `rememberSaveable` 状态；
- 可滚动的列表/网格用可保存的 `LazyListState` / `LazyGridState` /
  `rememberScrollState`；库列表按 `Route.Library.encode()`（含筛选条件）在
  `NexusApp` 显式持有每个过滤页面的 `LazyGridState`，所以从查看器/详情返回仍在原位置；
- 重新进入页面触发的数据刷新（如 reload）不能把列表重建到顶部；只有用户主动改变筛选/
  排序/标签页（route key 改变）时，才应使用新页面的初始滚动位置；
- 页面重入时先比较已有筛选值，相同就不要再 set 一遍（避免无谓的“重新搜索”）；
- 适用于收藏、库、详情、系列、导入、直下载、采集、存储等所有页面；
  以后新增可滚动页面也必须接入这一规则。

### 库页面加载过渡（2026-12-29）

- 以任何方式**进入一个新的筛选库路由**（收藏缩略图、查看器点标签、库内筛选 chip 等）时，
  先立即进入 `LibraryUiState.preparing`，显示 `LibraryLoadingPane`
  （6 个圆角小格的波浪脉冲 +「正在整理画廊…」），筛选查询在 IO 线程完成后才用列表替换动画；
- 首次进入空库加载同样使用这个加载动画（「正在载入画廊…」）；
- 从查看器/详情**返回**已有过滤库页面时，筛选和 ViewModel 状态已经匹配，
  不重新进入 preparing、不重播动画，并保留滚动位置；
- 点击收藏卡片后不要先在主线程同步过滤再跳转：调用 `LibraryViewModel.prepareRoute` 后立即 push 路由。

### work 之间翻页（非关系树按库卡片顺序）

页内翻到头后，再翻会跳到**上一个 / 下一个 work**。

| 项 | 决定 |
|---|---|
| **顺序** | **库卡片顺序**（屏幕上看到的那个顺序）|
| **边界** | **停住，不循环** |
| **触发** | 在第 1 页继续向前 / 最后一页继续向后，**松手时判定** |
| **门槛** | 拖过 **56dp** 松手，或松手时横向速度 ≥ **500dp/s**（轻轻一甩）—— 和翻页一样轻松，不需要从屏幕边缘起手 |

> 判定放在**松手**而不是拖动中途：越界拖到一半就换作品会让人措手不及，
> 也没法「拖回来取消」；松手才生效与翻页手感一致。斜向滑动不会误触发
> （要求横向速度占主导）。

**为什么按库卡片顺序**：「看完一个翻下一个」天然对齐用户在同一屏看到的顺序。

**为什么不循环**：循环会让人永远出不去。

切到上一张卡片时从它的**末尾**开始（多页作品最后一页、系列最后一个成员）；
切到下一张卡片时从**开头**开始（第一页 / 根）。这样往回翻的阅读方向保持一致。

> [!NOTE]
> [!NOTE]
> Danbooru 的 parent/child 关系树有单独的浏览序列：查看器左右滑按 **DFS 先序**
> 走整棵树，工具栏显示「树 i / n」（见下文「Danbooru：关系树左右切换」）。
> 系列内部成员不走库卡片顺序；非 Danbooru / 孤立 work 才走这里。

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
| **nhentai** | ✅ `Supported` → 直接跳 nhentai 直下载页并预填 gallery URL（2026-12-28） |
| **pixiv** | ✅ 单 artwork `Supported` → `CollectOffer.DirectDownload` → Pixiv 下载/检查更新页；小说、用户页等仍 `RecognizedButUnavailable` |
| 其他 | ✗ `Unrecognized` —— 显示主机名与原因 |

> nhentai 已支持 gallery 直接下载（第 3 步）；采集页用专用 `CollectOffer.DirectDownload`
> 进入 nhentai 直下载页，不误用 Danbooru 的整帖/整树导入菜单。Pixiv 单作品同样使用
> `DirectDownload`，进入 `PixivDirectScreen`（下载/检查更新/强制完整核对）。
> 这条由 `LinkAnalyzerTest`/`CollectDecisionTest`/`CollectSitesTest` 钉住。

判断逻辑在 `LinkAnalyzer`（`core:importer`），与 UI 无关、可单测。

实现上，这套交互应该抽成共享的 modifier / 包装 Composable，
而不是每个查看器各写一遍。目前 `PageViewerScreen` 里是内联的，
**加文本查看器时应该顺势抽出来**。

## 大图查看器交互

见 `PageViewerScreen.kt`。**不做点击分区**：点哪儿都是「切换工具栏」。

| 手势 | 行为 |
|---|---|
| 单击任意位置 | 切换沉浸（隐藏/显示工具栏） |
| 左右滑动 | 翻页（`HorizontalPager`）；Danbooru 单图 post 的边界走关系树序列 |
| 首/末页继续往外滑 | 切到库卡片或关系树中的下一个 post（松手判定：拖过 56dp 或 500dp/s 的轻甩） |
| 双击 | 在 1x / 2.5x 之间切换 |
| 双指缩放 | 1x–4x（**任何缩放级别下都可用**）|
| 单指拖动 | 仅在已放大时平移，**夹紧在边界内** |

### 动图（GIF / WebP / ugoira）

动图在查看器里**真的会动**，不是首帧静态图：

| 来源 | 播放方式 |
|---|---|
| **GIF / 动 WebP** | `ImageDecoder` → `AnimatedImageDrawable`，在 `ImageView` 里循环（`AnimatedImages.kt`）|
| **ugoira**（Danbooru 的 zip） | 读 zip 里的帧 + `animation.json` 延时轮播（`Ugoira.kt`，见 [spec/gallerydl.md](spec/gallerydl.md) §5.1）|

静态的 GIF / WebP 解出来是 `BitmapDrawable`，直接复用位图走普通图片路径，
不会为了「可能动」就整页走 `ImageView`。

共同的规则：**只在当前页、未放大时播放**；放大后暂停，点「复位」继续。
封面 / 网格仍然只取第一帧 —— 列表里不需要动起来。

> 动图的触摸由盖在 `AndroidView` 上的 Compose 手势层处理：
> `AndroidView` 的触摸分发会把「1x 时单指滑动交给 pager」弄坏，
> 所以它只负责显示。

### Danbooru：关系树左右切换（已实现）

Danbooru 页面的关系栏只展示直接父/子；children 按上传顺序（post ID 升序）。
Nexus 把一棵本地 parent/child 树展开成一条固定序列，供查看器左右切换：

```
        R
       / \
      A   B
      |
      C
```

（A、B 为 R 的 children，A 先上传）→ **DFS 先序**：`R → A → C → B`。

| 规则 | 说明 |
|---|---|
| 根 | 从当前 work 沿本地 `work_edge` 向上走，最上面没有本地父的就是根 |
| 父在子前 | 与 post ID 大小无关；父贴可以比子贴晚上传（如 `12798622 → 11922367`）|
| children 顺序 | 同一父下按 Danbooru post ID 升序（上传顺序）|
| 子树 | 一个 child 的整棵子树连续走完，再到下一个 sibling |
| 边界 | 到树的根/末尾后继续向外滑，按库卡片顺序切到上一张 / 下一张卡片；上一张从末尾（最后成员 / 最后一页）进入，下一张从根 / 第一页进入；没有相邻卡才停住，不循环 |
| 入口 | 从树中任意 post 打开都是同一条序列；工具栏显示「树 i / n」|
| 缺节点 | 只遍历本地已有 work；缺父时把本地最上面的节点当根，缺子不联网补齐 |

`DanbooruTreeOrder` 负责算 DFS 序列，`LibraryViewModel` 在 `openWork()` 时计算；
`NexusApp` 把序列和库卡片交给纯函数 `ViewerNavigation.target/position`，
由它统一决定树内上一项/下一项、树根/末尾回落库卡片，以及位置显示。
非 Danbooru 或孤立 work 仍使用库卡片顺序。

> 原「上下滑切换 siblings」方案已取消：siblings 已经作为 children 出现在水平序列里。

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
