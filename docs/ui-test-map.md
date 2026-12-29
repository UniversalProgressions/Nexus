# UI 行为规则与现有测试对照

> 版本：v0.6 · 2026-12-20
> 范围：当前**已实现、用户可操作**的规则（库、搜索、查看器、导入/采集、导航）；不追求一次列完所有模块。
> 规则来源：[decisions.md](decisions.md)（ADR-AND-031 / 034 / 035）、[ui.md](ui.md)、[spec/search.md](spec/search.md)、[spec/gallerydl.md](spec/gallerydl.md)。
> 目的：规则有稳定编号，改动前能查到影响面；测试失败时，能判断是**无意回归**还是**有意改变规则**。

## 读法

**测试层**

| 代号 | 含义 | 运行位置 |
|---|---|---|
| L1 | 纯函数 / 纯逻辑 | JVM，`./gradlew test` |
| L2 | 路由栈、ViewModel 状态、内存数据库 | JVM，`./gradlew test` |
| L3 | Compose UI 交互 | 仪器测试，设备/模拟器 |
| L4 | 真机人工烟测 | 设备 + adb |

**状态**

- ✅：该规则的核心逻辑已有自动化测试；
- ◐：只覆盖了一部分（通常是纯逻辑有测试、UI 连线没测试）；
- ❌：没有自动化测试。

> L3 Compose UI 测试已有 `SearchOverlayTest` 和 `BatchDeleteConfirmDialogTest`（共 5 个用例；
> `SearchOverlayTest` 3/3 于 2026-12-24 真机通过，含新增来源 chip 用例）。
> 本表中的真机手测不计为自动化覆盖；仍未覆盖的 UI 缺口列在文末。

运行方式：L1/L2 用 `./gradlew test`（默认不跑联网测试）；联网的
`networkTest` 按 [AGENTS.md](../AGENTS.md) 单独执行。L3 用安全脚本：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-ui-tests.ps1
```

脚本只做覆盖安装（`adb install -r -t`）后直接 `am instrument`，不卸载、不清数据；检测到 MIUI 的后台启动限制时会临时允许并在结束后恢复 `MIUIOP(10021)`。**不要在有真实数据的手机上运行 `./gradlew :app:connectedDebugAndroidTest`**：实测它的清理流程会卸载目标包并清空应用私有数据；`adb uninstall`、`pm clear` 同理。需要完全隔离时用模拟器或独立测试设备。

## 1. 导航与路由（NAV）

| ID | 规则 | 来源 | 现有自动化测试 | 状态 |
|---|---|---|---|---|
| NAV-001 | 路由往返与容错：库筛选、作品、系列、查看器、导入、采集等路由编码/解码；非法条目丢弃；空白/垃圾输入回退根路由 | [Route.kt](../app/src/main/java/io/github/universalprogressions/nexus/Route.kt) | `RouteStackTest` | L1 ✅ |
| NAV-002 | 返回栈：push/pop/replaceTop/resetToRoot；根不能返回；详情→筛选库→返回详情；查看器→返回详情 | [ui.md](ui.md) | `RouteStackTest` | L1 ✅ |
| NAV-003 | 底部标签与路由互逆；详情/查看器/系列详情不属于标签页；底栏状态文字优先级（后台任务 > 权限 > 容量） | [ui.md](ui.md) | `AppTabTest` | L1 ✅ |
| NAV-004 | 查看器切换相邻作品用 `replaceTop`，返回栈不增长 | [ui.md](ui.md) | `RouteStackTest` 只测了栈语义，NexusApp 的实际接线未测 | ◐ |
| NAV-005 | 从查看器点标签：清空标题搜索、进入按标签筛选的库；返回查看器 | [ui.md](ui.md) | `RouteStackTest` 只覆盖了返回栈；清搜索与 composable 接线未测 | ◐ |
| NAV-006 | 返回同一路由保留浏览位置：库过滤页→查看器→返回仍在原滚动位置；收藏列表→编辑→返回仍在原位置；各顶层路由用 `SaveableStateProvider(route.encode())` 保存状态 | [ui.md](ui.md) | 真机手测（库过滤页、收藏页面）；滚动恢复尚无 Compose UI 自动测试 | ◐ |
| NAV-007 | 新进入筛选库路由立即显示 `LibraryLoadingPane`（preparing），筛选结果就绪后才展示列表；返回已匹配的过滤库页面不重播动画 | [ui.md](ui.md) | `LibraryViewModelTest`（prepareRoute 立即 preparing→结果；同筛选不重播）、真机截图 | L1 ✅（接线真机手测） |

## 2. 库页面与虚拟系列（LIB）

规则主来源：[ADR-AND-034](decisions.md)、[ui.md](ui.md)。

| ID | 规则 | 现有自动化测试 | 状态 |
|---|---|---|---|
| LIB-001 | Danbooru 一棵本地关系树在库页面是一张卡；成员按 DFS 先序 | `LibraryCardsTest` | L1 ✅ |
| LIB-002 | 卡片标题/封面取当前本地根；根无封面按 DFS 回退；补全 parent 后根和封面自动更新 | `LibraryCardsTest` | L1 ✅ |
| LIB-003 | 只有一个 work 的树：点击卡片直接进查看器/作品详情，不经过空的系列详情 | — | ❌（仅真机手测） |
| LIB-004 | 系列详情展示全部成员（根标「根」）、筛选命中高亮、点成员进入查看器 | `LibraryCardsTest` 只覆盖了排序和命中集合；详情 UI 未测 | ◐ |
| LIB-005 | 库卡片长按多选、全选/取消全选；选中系列卡再删除 = 删除系列全部成员 | — | ❌（仅真机手测） |
| LIB-006 | 系列详情删单张、多选删多张、删整个系列；删除确认框列出真实展开后的 work；取消不删 | `LibraryViewModelTest`（系列选择展开预演、确认删除、取消保持数据）、`BatchDeleteConfirmDialogTest`（移除/取消/删文件按钮）；系列详情 UI 接线未测 | ◐ |
| LIB-007 | 删除预演与执行语义：全部成员 location 为 Managed/Torrent 才默认删文件；含 Original 位置默认只移库；有外部文件的目录被阻止；删单页不会删最后一张 | `WorkDeleterLocationKindTest`、`WorkMemberDeleterTest` | L2 ✅（核心语义；UI 接线未测） |
| LIB-008 | 库卡片相邻/边界/位置：上一张、下一张、到边界返回 null、系列成员解析到所在卡片 | `LibraryCardNavigationTest`、`NeighbourWorkTest` | L1 ✅ |
| LIB-009 | 库标题：空库 / 作品数 / 标签数 | `LibraryTitleTest` | L1 ✅ |
| LIB-010 | 多页作品成员按文件名自然排序（2 在 10 前），按 role 分组 | `WorkMemberOrderTest` | L2 ✅ |
| LIB-011 | 库页面加载态、空库、筛选无结果、读取失败重试 | — | ❌（仅真机手测） |
| LIB-012 | 存储页按成员 `location.kind` 汇总；不再逐行列“已托管”；仅外部位置遗留可整理；无 location 的作品单独计数 | `LibraryStorageClassificationTest`（分类）；真机目测汇总卡 | L2 ✅（真机目测） |

## 3. 搜索与排序（SEARCH）

规则主来源：[ADR-AND-035](decisions.md)、[spec/search.md](spec/search.md)。

| ID | 规则 | 现有自动化测试 | 状态 |
|---|---|---|---|
| SEARCH-001 | 搜索浮层草稿+应用：标签建议与已选标签只改草稿；不点「应用」不查询；取消/返回丢弃草稿；点「应用」一次提交标题+标签 | `SearchDraftTest`、`SearchOverlayTest`（添加/取消/应用）；系统返回手势未测 | L1 ✅ / L3 ◐ |
| SEARCH-002 | 标签筛选是 AND：未知标签不命中、rejected/pending 不命中、重复标签折叠、大小写按规范化名匹配、任意数量标签 | `WorkTagFilterTest` | L2 ✅ |
| SEARCH-003 | 标题包含筛选与标签 AND 组合 | —（`WorkTagFilterTest` 只测标签，标题过滤未测） | ❌ |
| SEARCH-004 | 筛选命中 work 后按系列归并：任一成员命中就保留整张卡，卡片记录命中数；无命中隐藏；系列详情仍展示全部成员 | `LibraryCardsTest`（归并与命中集合）、`LibraryViewModelTest`（4 标签 AND 保留系列）；卡片「匹配 N」和详情高亮 UI 未测 | ◐ |
| SEARCH-005 | 标签补全只返回库里实际用过的标签前缀 | — | ❌ |
| SEARCH-006 | 清除筛选：FAB、已选标签 chip、清空搜索；路由与 ViewModel 同步 | — | ❌（仅真机手测） |
| SEARCH-007 | 排序：添加时间（新/旧）、Danbooru 根 post ID（新/旧）；系列取根 post ID；非 Danbooru 排在 ID 排序的后面 | `LibraryCardsTest` | L1 ✅ |
| SEARCH-008 | 排序菜单的选中态，以及选菜单项后网格顺序变化 | — | ❌（仅真机手测） |
| SEARCH-009 | 来源筛选：选项由实际 `source.site` 动态生成（含手动/无来源）；多选来源 OR、与标题/标签 AND；未选=全部；草稿/应用/清除；路由持久化且旧编码兼容 | `LibraryViewModelTest`、`SearchDraftTest`、`RouteStackTest`；`SearchOverlayTest` 来源 chip 用例真机通过（3/3） | L1 ✅ / L3 ✅ |

## 4. 查看器（VIEW）

规则主来源：[ADR-AND-031](decisions.md)、[ui.md](ui.md)。

| ID | 规则 | 现有自动化测试 | 状态 |
|---|---|---|---|
| VIEW-001 | 打开查看器时的起始页：空页列表不跳、单页归零、范围内保留、越界夹紧 | `InitialPageTest` | L1 ✅（实际 `scrollToPage` 接线未测） |
| VIEW-002 | 非关系树的作品：上一项/下一项按库卡片顺序；到首尾返回 null，不循环；位置 1-based | `NeighbourWorkTest`、`LibraryCardNavigationTest` | L1 ✅ |
| VIEW-003 | Danbooru 关系树顺序：父在子前（与 post ID 大小无关）、children 按 post ID 升序、子树连续、DFS 先序、缺祖先忽略、环不重复 | `DanbooruTreeOrderTest` | L1 ✅ |
| VIEW-004 | 关系树到根/末尾后继续向外滑：切到库里上一张/下一张卡片；上一张从末尾（系列最后成员 / 多页作品最后一页）进入，下一张从根/第一页进入；没有相邻卡就停住；树序列为空/单元素/不相干时回到库卡片顺序 | `ViewerNavigationTest`、`LibraryCardNavigationTest` | L1 ✅ |
| VIEW-005 | 查看器工具栏位置显示：页号、库卡片位置、「树 i / n」标记；切换 work 的入场方向由导航动作显式传入（下一个从右、上一个从左），不比较位置数值 | `ViewerNavigationTest` 覆盖位置计算；工具栏实际渲染与入场动画未测 | L1 ✅ / L3 ❌ |
| VIEW-006 | 手势：左右翻页、越界切换、缩放时禁止翻页、双击缩放、双指缩放、单击切换沉浸 | — | ❌（仅真机手测） |
| VIEW-007 | 查看器「删除本页」：删一页、不删最后一页、共享内容只断链不删文件 | `WorkMemberDeleterTest` | L2 ✅（核心语义；查看器按钮接线未测） |
| VIEW-008 | 动图解析：ugoira 帧延迟、缺失帧跳过、无 manifest 回退、坏 zip/缺文件判断 | `UgoiraZipTest`、`UgoiraAnimationTest` | L1 ✅（实际播放/暂停未测） |
| VIEW-009 | 查看器元数据浮层、点标签回库、删除本页入口 | — | ❌（仅真机手测） |
| VIEW-010 | 「这一页的文件不在了」只在内容就绪且确实缺页时显示；切换 work 的加载空窗口不闪警告；删页后 pager 校正瞬间也不误报 | `MissingPageWarningTest` | L1 ✅（实际渲染未测） |
| VIEW-011 | 视频封面首帧：MP4 的 `ctts` flags 非零时 Android 解析器不发布 metadata、取帧全为 null；在内存中清零 flags 后重试，原文件不改 | `Mp4CttsFlagsTest`（flags 定位与清零）；真机原文件验证 firstFrame → 272×512 | L1 ✅（MediaDataSource 重试仅真机验证） |

## 5. 导入与采集（IMP）

规则来源：[spec/gallerydl.md](spec/gallerydl.md)、[decisions.md](decisions.md) 采集条目、[ui.md](ui.md)。

| ID | 规则 | 现有自动化测试 | 状态 |
|---|---|---|---|
| IMP-001 | 链接识别与站点能力：Danbooru post / pool / 搜索、nhentai gallery 直下载、Pixiv 不支持导入、未知站点无动作、URL 规范化与安全校验 | `LinkAnalyzerTest`、`DanbooruUrlTest`、`CollectDecisionTest`、`CollectSitesTest` | L1 ✅ |
| IMP-002 | 采集页状态机：加载中、进度 100 结束、前进/后退态、被拦导航复位、地址变化更新可执行动作、页面错误不清空地址 | `CollectViewModelTest` | L2 ✅ |
| IMP-003 | 拉取范围：单帖不向上/向下；整棵树向上到根、向下 BFS；无 children 不请求；删除帖跳过；children 搜索里的自身过滤 | `DanbooruTreeFetcherTest` | L2 ✅（mock 网络） |
| IMP-004 | 树导入：一个 post 一个 work、parent/child 边、siblings 推导、重导幂等、标题拼接 | `DanbooruTreeImporterTest` | L2 ✅ |
| IMP-005 | 单帖导入：sidecar、asset/location、去重、封面、标签、external ref、重导不重复、缺失 work 不崩 | `DanbooruPostImporterTest`、`DanbooruLibraryWriterTest`、`LibraryRecoveryTest` | L2 ✅ |
| IMP-006 | 导入选择：首次跳过已有内容；重试只跑失败项；补全后的失败项跳过；无残留失败项时为空 | `ImportSelectionTest` | L1 ✅ |
| IMP-007 | Pool 顺序：`fetchPool` 保留站点顺序（page 顺序与 `post_ids` 语义） | `DanbooruCollectionFetcherTest` | L2 ✅ |
| IMP-008 | 下载结果：成功落盘+sidecar、进度、已有文件跳过、受限帖、404/403 错误分类 | `DanbooruDownloadsTest`、`DanbooruPostDtoTest` | L2 ✅（mock 网络） |
| IMP-009 | 导入页/下载页 UI：入队、预览数量、进度、失败重试、完成后的库刷新与清栈 | — | ❌（仅真机手测） |
| IMP-010 | 采集站点卡片主页与能力标记；主页地址安全 | `CollectSitesTest` | L1 ✅ |

## 6. 支撑性领域规则（非 UI 直接）

这些测试不在 UI 行为表里逐条展开，但它们支撑上面的 UI 规则：

- 数据库版本与迁移：`SchemaDecisionTest`、`SchemaMigrationTest`、`PresetDatabaseTest`；
- 写入/恢复/整理：`DanbooruLibraryWriterTest`、`LibraryRecoveryTest`、`LibraryRootTest`（目录不可列出时不得报就绪）、`FavoriteStoreTest`（收藏 meta.json + note.md 文件层）、`GalleryImporterTest`、`LibraryScannerTest`、`LibraryStorageClassificationTest`（location.kind 分类）；
- 收藏缩略图/筛选映射：`FavoriteLibraryFilterTest`（括号标签、AND、复杂查询拒绝、最新 post 选择）；`WorkTagFilterTest`（批量标签组 AND 交集）；
- 视频封面兼容：`Mp4CttsFlagsTest`（定位并清零异常 ctts flags；MediaDataSource 兜底在真机验证）；
- 存储、哈希、扫描、标签词表等另有模块测试；`./gradlew test` 会一起跑。

## 7. 自动化覆盖缺口

| 缺口 | 具体内容 |
|---|---|
| GAP-001 | **L3 Compose UI 测试刚起步**：`SearchOverlayTest` 覆盖搜索浮层的草稿/取消/应用按钮，`BatchDeleteConfirmDialogTest` 覆盖删除确认框的按钮接线；系列卡→系列详情、系列详情整体交互、查看器 UI/手势、导入/采集 UI 仍没有 Compose 测试，长按/滚动等也尚未覆盖。 |
| GAP-002 | **查看器的 composable 接线仍没有 L3 自动化**：目标解析/位置计算由 `ViewerNavigationTest` 覆盖，`openWork` 序列加载由 `LibraryViewModelTest` 覆盖（2026-12-19）；但 `NexusApp` 是否把正确参数接进 `goNext`/`goPrevious` 及回调 UI 仍未自动验证。 |
| GAP-003 | **`LibraryViewModel` 状态机已覆盖主路径但不是全部**：`LibraryViewModelTest` 覆盖 reload 分组、标题/4 标签 AND 过滤、根 post ID 排序、选中系列卡展开 work 的删除预演与确认删除、`openWork` 树序列加载；仍缺刷新、删单页、清筛选及更多边界。 |
| GAP-004 | **系列详情 UI 没有自动化**：根标记、命中高亮、单张/多选/整系列删除对话框、删除后拆树/返回库。 |
| GAP-005 | **查看器 UI 与手势没有自动化**：越界滑动阈值、缩放时是否翻页、双击缩放、单击沉浸、工具栏位置/入场动画、旋转/进程恢复。 |
| GAP-006 | **导入/采集的 UI 接线没有自动化**：入队、预览、进度展示、失败重试、完成后库刷新/清栈。 |
| GAP-007 | **真机烟测没有固化脚本**。当前做法依赖 `AGENTS.md` 的 adb 流程与临时手测；它不算自动化，也不能稳定比较前后行为。 |

> 说明：本表只登记当前已实现、已定的规则。设计文档里尚未落地的规则（例如 `spec/search.md` 里提到的 NOT/exclude）不列入；等实现时再补编号和测试。

## 8. 测试文件索引

**App 侧现有测试**

- 路由/导航：[RouteStackTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/RouteStackTest.kt)、[AppTabTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/ui/AppTabTest.kt)
- 库/查看器逻辑：[DanbooruTreeOrderTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/DanbooruTreeOrderTest.kt)、[LibraryCardsTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/LibraryCardsTest.kt)、[LibraryCardNavigationTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/LibraryCardNavigationTest.kt)、[ViewerNavigationTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/ViewerNavigationTest.kt)、[LibraryViewModelTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/LibraryViewModelTest.kt)、[SearchDraftTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/SearchDraftTest.kt)、[Mp4CttsFlagsTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/Mp4CttsFlagsTest.kt)、[NeighbourWorkTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/NeighbourWorkTest.kt)、[InitialPageTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/InitialPageTest.kt)、[LibraryTitleTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/LibraryTitleTest.kt)、[MissingPageWarningTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/MissingPageWarningTest.kt)、[UgoiraZipTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/library/UgoiraZipTest.kt)
- 导入/采集状态：[ImportSelectionTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/importflow/ImportSelectionTest.kt)、[CollectViewModelTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/collect/CollectViewModelTest.kt)、[CollectDecisionTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/collect/CollectDecisionTest.kt)、[CollectSitesTest.kt](../app/src/test/java/io/github/universalprogressions/nexus/collect/CollectSitesTest.kt)
- 仪器测试：[ExampleInstrumentedTest.kt](../app/src/androidTest/java/io/github/universalprogressions/nexus/ExampleInstrumentedTest.kt)、[SearchOverlayTest.kt](../app/src/androidTest/java/io/github/universalprogressions/nexus/library/SearchOverlayTest.kt)、[BatchDeleteConfirmDialogTest.kt](../app/src/androidTest/java/io/github/universalprogressions/nexus/library/BatchDeleteConfirmDialogTest.kt)

**核心模块中支撑 UI 的测试**

- 数据库/排序/标签：[WorkTagFilterTest.kt](../core/database/src/test/kotlin/io/github/universalprogressions/nexus/database/WorkTagFilterTest.kt)、[WorkMemberOrderTest.kt](../core/database/src/test/kotlin/io/github/universalprogressions/nexus/database/WorkMemberOrderTest.kt)、[SchemaMigrationTest.kt](../core/database/src/test/kotlin/io/github/universalprogressions/nexus/database/SchemaMigrationTest.kt)
- 导入/恢复/删除：[DanbooruTreeImporterTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/DanbooruTreeImporterTest.kt)、[DanbooruPostImporterTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/DanbooruPostImporterTest.kt)、[DanbooruLibraryWriterTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/layout/DanbooruLibraryWriterTest.kt)、[LibraryRecoveryTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/layout/LibraryRecoveryTest.kt)、[LibraryRootTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/layout/LibraryRootTest.kt)、[LinkAnalyzerTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/LinkAnalyzerTest.kt)、[WorkDeleterOwnershipTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/WorkDeleterOwnershipTest.kt)、[WorkMemberDeleterTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/WorkMemberDeleterTest.kt)
- 站点/网络：[DanbooruUrlTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/DanbooruUrlTest.kt)、[DanbooruAuthTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/DanbooruAuthTest.kt)、[DanbooruTagLimitTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/DanbooruTagLimitTest.kt)、[DanbooruTagLookupTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/DanbooruTagLookupTest.kt)、[DanbooruTreeFetcherTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/DanbooruTreeFetcherTest.kt)、[DanbooruCollectionFetcherTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/DanbooruCollectionFetcherTest.kt)、[DanbooruDownloadsTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/DanbooruDownloadsTest.kt)、[UgoiraAnimationTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/UgoiraAnimationTest.kt)
- 收藏文件层：[FavoriteStoreTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/favorites/FavoriteStoreTest.kt)
- 联网测试（不在默认 `test` 里）：[LiveTreeSmokeTest.kt](../core/gallerydl/src/test/kotlin/io/github/universalprogressions/nexus/gallerydl/LiveTreeSmokeTest.kt)、[DanbooruEndToEndTest.kt](../core/importer/src/test/kotlin/io/github/universalprogressions/nexus/importer/DanbooruEndToEndTest.kt)

## 9. 维护约定

1. **新增或修改一条用户可见规则时**，在同一改动里更新 ADR/规格、这个表和对应测试。没有测试的规则要明确标 ❌，不能只写在文档里。
2. **测试失败先分辨意图**：如果这是有意改变规则，同时更新规则文档与测试期望；如果是无意回归，先修代码。不要为了让测试绿而删除断言。
3. **优先把规则做成纯函数或状态对象**：先写 L1 测试，再考虑 L2；只有控件接线和视觉行为才进 L3。
4. **测试行为，不测实现**：不要断言像素位置、动画时长、私有函数调用；用用户可见的结果和稳定语义标签断言。
5. **手工真机验证不冒充自动化**：它可以在本表备注“已手测”，但状态仍应是 ❌/◐；需要时另建可重复执行的设备脚本。
6. **小数据夹具**：用自己构造的几棵树和几个 work 测试，不依赖真实设备的 2000+ 作品、外网或真实图片。

## 10. 补测进展与建议

- [x] 第一批：把 `NexusApp.targetFor` 抽成 `ViewerNavigation`，并覆盖树内、树根回落、树末尾回落、单元素/不相干序列、无相邻卡、孤立作品和位置计算（2026-12-19 完成，见 `ViewerNavigationTest`）。
- [x] 第二批：`LibraryViewModelTest`（真实内存 SQLite）覆盖 reload 分组、标题与 4 标签 AND 过滤、根 post ID 排序、选中系列卡展开 work 的删除预演与取消、`openWork` 树序列加载；`SearchDraftTest` 覆盖草稿的标题/标签编辑、去重、清空和提交值（2026-12-19 完成）。
- [x] 第三批（第一组，2026-12-19）：`LibraryViewModelTest` 增加确认删除系列的测试；新增 L3 Compose 测试 `SearchOverlayTest`（2 个）和 `BatchDeleteConfirmDialogTest`（2 个），4 个用例在真机上通过。
- [x] 回归（2026-12-19）：`LibraryRootTest`（无法列目录时不得报就绪）和 `LibraryRecoveryTest`（不可读目录必须报告问题，而不是静默恢复 0 个）。

后续建议：

1. 继续补 `LibraryViewModel` 的剩余状态：刷新、删单页、清筛选及更多边界。
2. 继续补 Compose UI 测试：系列卡→系列详情、系列详情内的选择/删除、`NexusApp` 的 `goNext`/`goPrevious` 回调接线、查看器工具栏/手势。
3. 把查看器越界/缩放/树序列切换的边界行为做成固定真机烟测脚本。
