# Android 决策日志（ADR）

> 只记「决定 / 理由 / 状态」。跨端决策（Go 仓库时期）已随旧仓库归档，不再引用；本文件是唯一权威的决策来源。
> 已被取代的决策保留条目但标注 **废弃**，不要删除 —— 保留「为什么推翻」比保留「推翻了什么」更有用。

## ADR-AND-001 只做 Android（AOSP）

- 决定：Android 为唯一主平台；iOS/macOS 不做；HarmonyOS NEXT 不支持；Windows/Linux 暂缓。
- 理由：只有 Android 提供全文件访问；手机是实际的存储/浏览设备。
- 状态：已定（2026-10-31）

## ADR-AND-002 手机是完整节点

- 决定：库、扫描、打标、搜索、下载、做种全部在手机上；不做 hub/client，不做多端同步。
- 理由：用户实际只在手机上消费；避免同步与两套库。
- 状态：已定（2026-10-31）

## ADR-AND-003 Kotlin 核心 + Go BT sidecar

- 决定：UI 与业务核心都用 Kotlin（多模块）；Go 只做 BitTorrent sidecar，Kotlin 前台服务托管，HTTP/JSON 通信。
- 理由：纯原生开发，业务用 Kotlin 最直接；BT 继续用已验证的 anacrolix + 零拷贝；避免 gomobile/NDK 和 Flutter 双栈。
- 状态：已定（2026-10-31）

## ADR-AND-004 全文件访问 + 共享存储

- 决定：`MANAGE_EXTERNAL_STORAGE` 为硬前提；库放共享存储、就地索引；DB 放 app 目录；**不做自动 DB 快照**，损坏时提供重建。
- 理由：就地索引、用户可见、卸载不丢文件；快照策略被明确放弃（见 ADR-AND-017）。
- 状态：已定（2026-10-31）

## ADR-AND-005 minSdk 31（原 30）

- 决定：minSdk 31（Android 12）；target/compile 最新。
- 理由：平台 AVIF 解码需要 API 31（Danbooru 已有 AVIF 原图）；同时
  `MANAGE_EXTERNAL_STORAGE` 门槛已满足，仍只需一条存储路径。
- 状态：已定（2026-10-31，2026-12-20 修订为 31）。AVIF 走平台 `ImageDecoder`，
  不再保留 Android 11 / API 30 兼容分支。

## ADR-AND-006 包名

- 决定：`io.github.universalprogressions.nexus`（2026-10-31 修订：早先写作 `com.universalprogressions.nexus`，与已建的 Android 工程不一致，以工程为准）。
- 理由：`io.github.<org>` 不依赖拥有域名即可反查归属，适合不发布到 Play 的侧载项目；短、可读；发布后不改。
- 约束：一旦发出首个 Release，`applicationId` 不得再改（F-Droid 元数据、升级路径都依赖它）。
- 状态：已定（2026-10-31，已修订）

## ADR-AND-007 哈希在 Go，不用 SIMD 手写

> ⚠️ **已废弃** —— 被 ADR-AND-011 / ADR-AND-014 取代。
> 核心改为 Kotlin 后哈希不再经过 Go，本条的「由 Go 实现」不再成立；
> 但「不手写 SIMD」这一结论被 ADR-AND-014 原样继承，仍然有效。

- ~~决定：SHA-256 由 Go 的硬件指令实现 + 多文件并行；Kotlin/Dart 不参与媒体哈希。~~
- 理由（当时）：Go 已用 SHA-NI/Armv8 SHA2；通用 SIMD 不如专用 SHA 指令；并行收益更大。
- 状态：**废弃**（2026-10-31 记录；结论部分由 ADR-AND-014 继承）

## ADR-AND-008 crash-only + 幂等恢复

- 决定：任务队列落 SQLite，租约 + 心跳；启动时回收过期任务；所有任务幂等。
- 理由：Android 不保证进程存活；只能做可恢复，不能做永驻。
- 状态：已定（2026-10-31）

## ADR-AND-009 分发走侧载/F-Droid

- 决定：不上 Google Play；侧载 APK 和 F-Droid 为渠道。
- 理由：全文件权限在 Play 审核受限；F-Droid 接受 GPL；侧载不受 Play 政策影响。
- 状态：已定（2026-10-31）

## ADR-AND-010 备份内容寻址

- 决定：备份 = `objects/<sha256>` + manifest；DB 是否随备份、协议如何，放到备份阶段再定；默认归档，不镜像删除。
- 理由：内容去重、增量、恢复不依赖路径；防误删。
- 状态：已定（2026-10-31）

## ADR-AND-011 核心用 Kotlin 重写

- 决定：SQLite、扫描、哈希、打标、搜索、作品/集合、gallerydl、导入全部用 Kotlin 重写；旧 Go `core` 只作迁移参考。
- 理由：纯原生开发、单一业务语言、UI 直接调用；避免 Kotlin↔Go 的核心边界。
- 代价：约 3.2k 行核心 + 1.1k 行测试要重写，2–4 个月；SQL/扫描/打标语义要重新验证。
- 状态：已定（2026-10-31）

## ADR-AND-012 Android 用 Gradle multi-module

- 决定：`android/` 下用多模块：`app`、`core:*`、`feature:*`、`service`、`core:bt`。
- 理由：对应 Go workspace 的边界；feature 隔离、构建增量、依赖方向明确。
- 约束：feature 不互相依赖；core 不依赖 feature；先 8–10 个模块，不做过早拆分。
- 状态：已定（2026-10-31）

## ADR-AND-013 Go BT 用 sidecar，不用 JNI

- 决定：Go 编成纯 Go 二进制，放 `jniLibs`，前台服务 exec；Kotlin 通过 HTTP 调用。
- 理由：零拷贝原型已验证；不需要 NDK/cgo；崩溃隔离；BT 边界小。
- 状态：已定（2026-10-31）

## ADR-AND-014 哈希用 SHA-256

- 决定：Kotlin `MessageDigest` 的 SHA-256 + 1 MiB 缓冲 + 协程并行；不引入 BLAKE3 native。
- 理由：Android 走 ARMv8 SHA2 硬件指令；32 字节；无额外 native 依赖；瓶颈通常是 FUSE I/O。
- 状态：已定（2026-10-31）

## ADR-AND-015 长期做种，优先 specialUse

- 决定：做种默认长期；前台服务用 `specialUse`（侧载/F-Droid），Wi-Fi + 充电，上传限速。
- 理由：`dataSync` 在 Android 15 有 6h/24h 上限；`specialUse` 不受该上限，但仍受 Doze/OEM/系统回收影响。
- 状态：已定（2026-10-31）

## ADR-AND-016 就地索引，不复制，移动整个 Work 文件夹

- 决定：默认不把文件复制进库；用户移动的是整个 Work 文件夹；App 只更新 location。跨卷时复制 + 校验 + 删源。
- 理由：避免双份存储、保留目录语义；逐文件复制会破坏 Work 结构。
- 状态：已定（2026-10-31）

## ADR-AND-017 DB 不做自动快照，提供重建

- 决定：不做自动 DB 快照；DB 损坏时提供「重建」：重扫文件、重建 asset/location。
- 理由：用户明确不需要快照；文件本身在本地，gallery-dl 旁车保留了来源元数据。
- 代价：手动标签、作品、集合只存在 DB 里，重建会丢；是否做轻量 JSON 导出见 open-questions 13。
- 状态：已定（2026-10-31）

## ADR-AND-018 缩略图自己解码，不走系统 API

> 2026-11-01 修订：原文写的是「优先 `ThumbnailUtils` /
> `ContentResolver.loadThumbnail`」，**与实际情况不符**。

- 决定：缩略图用 `BitmapFactory` **两遍解码**（先 `inJustDecodeBounds` 读尺寸，
  算 `inSampleSize`，再按采样率解码），不引入 ffmpeg、不用 Coil。
- 理由：
  - 库里的图在**真实路径**下，不是 `Uri` —— `ContentResolver` 那条路本来就不适用；
  - 库根有 `.nomedia`，这些图**不在 MediaStore 里**，
    `loadThumbnail` 根本没有对应的条目可用；
  - 本地文件直接解码比走 `ContentProvider` 的 IPC 更快；
  - 两遍解码让内存占用只与目标尺寸有关，与源图大小无关
    （一张 1280×1800 的 RGBA_8888 是 9 MB，列表里几十格直接爆）。
- 代价：不支持的视频/特殊格式需要另行处理（目前只处理图片）。
  以后如果确实需要视频缩略图，可以单独用 `MediaMetadataRetriever`。
- 实现：`app/.../library/Thumbnails.kt`（解码 + 两级缓存键）。
- 状态：已定（2026-10-31，2026-11-01 修正描述）

## ADR-AND-019 不做应用内 WebView

- 决定：至少现在不做应用内 WebView 浏览；URL 入口用 Share sheet / ACTION_VIEW。
- 理由：原生 Compose 已够；WebView 没有复用价值，且增加安全面。
- 状态：已定（2026-10-31），**2026-11-30 收窄**（见下）

### 补记（2026-11-30）：WebView 允许用于「采集入口」

- 决定：新增**一个**独立页面 `Route.Collect`，用 WebView 渲染**第三方**站点，
  用途仅限「浏览中把内容收进库」。
  **它不承担应用主 UI，不复用网页作为应用界面**——本 ADR 的原理由继续成立。
- 为什么要例外：`Share sheet` 只能拿到 URL，拿不到**页面上下文**；
  而用户的真实流程是「逛着逛着看到想要的，直接收」。每次复制再粘贴不是小摩擦，
  是采集流程的主要摩擦。
- 边界（都是硬约束）：
  - **不引入 JS bridge**：不对第三方页面 `addJavascriptInterface`；
    脚本只通过 `evaluateJavascript` 注入、结果通过轮询取回。
  - `allowFileAccess = false`、`allowContentAccess = false`、
    `mixedContentMode = NEVER_ALLOW`。
  - **不做书签 / 历史 / 多标签**；会话模型只允许 1 个（留了扩展位，见 `CollectUiState`）。
    （2026-12-01 补充：允许**固定站点导航**，仍不是书签系统，见下节）
- 明确不做：把 WebView 当作应用主 UI、用网页替代 Compose 界面、
  应用内 WebView 承载我们自己的页面。
- 状态：已定（2026-11-30）

### 补记（2026-12-01）：允许「站点导航」，仍然不是书签

- 决定：采集视图可以有**固定的已知站点列表**（`CollectSites`）：主页上平铺成
  卡片，页面里点工具条最左的按钮用半透明浮层切换。列表是**常量**，不落存储。
- 为什么不算破例：它只回答「从哪儿进」，没有收藏、编辑、排序、同步，
  所以不产生书签系统那套存储与丢失问题。想加站点就改代码，改完自动出现。
- 能力标注必须诚实：卡片上的「可采集 / 仅浏览」由 `LinkAnalyzer` 的能力判断决定
  （2026-12-28 起 `danbooru` 与 `nhentai` 都可采集：nhentai 已支持 gallery 直接下载，
  采集页走专用 `DirectDownload` → nhentai 直下载页），`CollectSitesTest` 钉住两者不许漂移。
- 仍然不做（硬约束不变）：书签管理、历史记录、多标签、下载管理器、地址补全。
- 边界提醒：**想加「收藏当前页」时先停一下**。那一步之后就需要存储、
  编辑 UI 和丢失策略，是另一个决定，不能顺手加在这个页面里。
- 状态：已定（2026-12-01）

## ADR-AND-020 分发以 GitHub Releases 为主

- 决定：GitHub Releases 为主；F-Droid 可选；不上 Play。
- 理由：全文件权限在 Play 受限；F-Droid 审核和构建要求可能不值得。
- 状态：已定（2026-10-31）

## ADR-AND-021 数据库用 SQLDelight

- 决定：Android 端用 SQLDelight；`.sq` 为权威 schema，Room 不用。
- 理由：schema 依赖 `WITHOUT ROWID`、部分索引、视图、复杂搜索 SQL；Room 的实体模型表达不了，只能 callback 绕过，迁移/校验会变脆。
- 状态：已定（2026-10-31；同日 spike 验证通过，见下）

### Spike 结果（2026-10-31 验证通过）

验证方式：`spike/sqldelight` 模块按完整 schema（asset / location / tag / tagging /
work / collection / 视图 / 搜索查询）写了一整套 `.sq`，在两层验证：

1. **编译期**——SQLDelight 2.4.1 生成器能解析并生成代码；
2. **运行期**——生成的 schema 在真实 SQLite（JDBC 内存库）上建得起来，
   且特性行为符合预期。

| 特性 | 结果 | 备注 |
|---|---|---|
| `WITHOUT ROWID` | ✅ | 建表、写入、复合主键、自引用 DAG 边都行 |
| 部分索引 | ✅ | `WHERE forgotten_at IS NULL`、`WHERE review = 'accepted'` |
| 部分**唯一**索引 | ✅ | `UNIQUE INDEX ... WHERE is_primary = 1` 真能拦住第二个 primary |
| 视图 | ✅ | 含 `LEFT JOIN` + `WHERE` 的视图可建可查 |
| BLOB 主键 / 外键 | ✅ | 但**不能带长度**（见下） |
| `HAVING COUNT(DISTINCT ...)` | ✅ | 多标签 AND 可用 |
| `NOT EXISTS` | ✅ | exclude 可用 |
| `UNION` 别名解析 | ✅ | 改名后旧输入仍可解析 |
| 游标分页 `(indexed_at, id)` | ✅ | 相同时间戳下全序稳定，不重不漏 |

**唯一发现的不兼容点：`BLOB(16)` 写不得。**
SQLDelight 2.4.1 的解析器不接受带长度的 BLOB 类型声明，会直接报
`')', ',', <column constraint real> or AS expected, got '('`，
并连带让所有引用该表的视图/查询报 `No column found`（噪音很大，根因只有这一处）。

- 影响：`docs/database.md` §2 的「ID 用 `ByteArray`（16 字节）」仍然成立，
  但 `.sq` 里必须写 `BLOB` 而不是 `BLOB(16)`；长度约束靠应用层保证。
- SQLite 本身也不强制 BLOB 长度（类型亲和性），所以无实质损失。

**结论：ADR-AND-021 选型成立，可按 SQLDelight 推进 `core:database`。**
验证代码保留在 `spike/sqldelight`，真实 schema 落地后可删除该模块。

## ADR-AND-022 库根：用户 SAF 授权的目录

> ⚠️ **已废弃（2026-11-01）** —— 被 ADR-AND-027 取代。
> 理由：SAF 下无 `fsync`、无跨卷 `rename`、`Storage` 接口需另做一套 backend；
> 且用户要手动选目录。真实路径 + `MANAGE_EXTERNAL_STORAGE` 开箱即用、语义完整，
> 而「不上 Play」使全文件权限的渠道代价归零。
> 子结论中**仍然有效**的部分：`.nomedia` 阻止 MediaStore 索引、数据放公共区域卸载不删、
> 「路径 + sidecar 为权威」的前提。

- ~~决定：库根 = 用户通过 `ACTION_OPEN_DOCUMENT_TREE` 授权并 `takePersistableUriPermission` 的目录树；根目录写 `.nomedia`；不再依赖 `MANAGE_EXTERNAL_STORAGE` 作为唯一前提。~~
- 状态：**废弃**（2026-11-01）

## ADR-AND-023 路径 + sidecar 为权威，DB 为缓存

- 决定：managed 文件的「work 归属、成员清单、顺序」以**磁盘路径 + sidecar** 为唯一真相；DB 是索引与缓存，冲突时以文件系统为准并修正 DB。
- 理由：DB 可损坏、可丢（卸载重装）；sidecar 随文件走，才能在没有 DB 的情况下恢复。
- 约束：路径必须自解释；sidecar 与 work 内聚；禁止「同一路径含义取决于 DB」的设计。
- 状态：已定（2026-11-01）；细则见 [spec/storage-layout.md](spec/storage-layout.md)

## ADR-AND-024 Sidecar 粒度 = work 粒度

- 决定：一个 work 恰好一份 sidecar。单文件 work → 与图同名的 `{work_id}.json`；多文件 work → work 目录内的 `.nexus.json`。不做「目录级聚合 sidecar」。
- 理由：一对一可独立恢复、无并发读-改-写冲突；sidecar 粒度与 work 粒度对齐后，「一个 work = 一份 sidecar」这条规则无例外。
- 状态：已定（2026-11-01）

## ADR-AND-025 托管布局按「文件数」分流

- 决定：work 有多个文件 → 独占目录；只有一个文件 → 与同级文件平铺。
- 理由：仅「多文件建目录」自然避免目录爆炸；单文件 work 再多也只平铺、不产生子目录；同时避免「组图混在散图里」。
- 状态：已定（2026-11-01）

> ⚠️ **部分废弃（2026-11-01）**：本条原带的「成员文件名用稳定 ID + 顺序写 sidecar `order`」
> 已被 **ADR-AND-028** 推翻（改为文件名原样保留、顺序靠文件名）。
> **「按文件数分流建目录」的部分仍有效。**

## ADR-AND-029 归属与形态是两个维度

- 决定：`Work` 拆成两个独立字段：
  - `ownership` = `original` / `managed` —— **决定能不能删文件**；
  - `layout` = `flat` / `folder` —— **决定删哪些路径**。
- 理由：原 `WorkLayout` 枚举（`folder_per_work` / `flat_with_sidecar` / `indexed_only`）
  把两个正交概念塑进一个维度，导致「用户指定的目录」无法表达成「就地的目录」，
  只能被当成「可以删目录」。
- 影响：`work` 表新增 `ownership` 列，`layout` 的取值改为 `flat` / `folder`；
  现有库由 `SchemaGuard` 检测结构变化后重建。
- 附带修正：`WorkDeleter` 判断「目录里有外来文件」时未把 `.nexus.json` 算入自有文件，
  导致托管作品永远删不掉。现按 `sidecarPath` 计入。
- 状态：**已被 ADR-AND-036（2026-12-28）取代**：`Ownership` 已退役，`WorkLayout` 仍保留。

## ADR-AND-026 导入不托管，用户显式「整理」才进布局

- 决定：用户手动指认 + 提交来源 URL → 拉元数据 → 就地索引（original，sidecar 只在 DB）。用户在应用里点「整理」才 copy-first 写入 managed 布局；目标冲突报错不覆盖；可撤销回原位。
- 理由：尊重用户文件原位置；避免误导入后难以反悔；「可恢复」的保证只针对已托管的文件，代价可控。
- 状态：**部分废弃（2026-12-28）**：当前 nhentai 本地导入成功后自动 organize、Danbooru 下载直接写 Nexus 布局；仅历史外部位置仍走显式整理。见 ADR-AND-036。

## ADR-AND-027 真实路径 + 全文件权限；目录只含 ID，文件名原样

- 决定：
  - 存储访问用 **真实路径 + `MANAGE_EXTERNAL_STORAGE`**（回到 ADR-AND-004），不用 SAF、不用 `MediaStore` 写入；
  - 库根默认 `Environment.getExternalStorageDirectory()/Nexus`，首次启动直接创建，允许额外 SD/OTG 根；
  - 库根放一个 `.nomedia`；
  - **目录名只允许站点固定词与稳定 ID**（`[a-z0-9_-]` 与 `/`），作者名/标题/标签**一律不进目录**；
  - **文件名原样保留**，Nexus 不做常规重命名（顺序见 ADR-AND-028）；
  - **只删除 Nexus 自己写入的文件，以及用户在「整理」流程中显式确认过的源文件**。
- 理由：
  - 真实路径让 `core-storage.md` 的 `FileStorage` / `fsync` / 跨卷 `rename` 结论原样成立，`Storage` 接口不用重做；
  - 目录只含 ID 让「非法字符」和「作者改名需搬目录」两个问题**整体消失**：改名只改 sidecar 的 `artist.name`，磁盘零操作；
  - 文件名原样保留避免“我们为什么要改名”的无谓争议，同时不会因站点文件名差异而需要维护命名规则。
  - 全文件权限在 Google Play 受限，但本项目不上 Play（ADR-AND-009/020），代价归零。
- 代价：用户在系统设置里手动开启一次；OEM 可能在系统更新后重置，启动时必须重新检查。
- 影响：ADR-AND-022 **废弃**；ADR-AND-004 **恢复有效**；open-questions 18（`SafStorage`）消解。
- 细则：见 [spec/storage-layout.md](spec/storage-layout.md) §2 / §3.6 / §4.4 / §4.6。
- 状态：已定（2026-11-01）

## ADR-AND-028 文件名原样保留，顺序靠文件名

- 决定：
  - managed 的**成员文件名一律保留下载时的原名**，Nexus 不做常规重命名；不写 `sanitizeFileName()`；
  - **sidecar 不存 `order` 字段**；work 内顺序回到 [works.md](spec/works.md) §6 / [data-model.md](spec/data-model.md) §5 的原结论：**由文件名自然排序推导**；
  - **唯一例外：Danbooru pool** 加 `{num:04}_{post_id}_{原文件名}.{ext}` 前缀，因为它的原名不含顺序（`__artist_name_danbooru_123.jpg`）；`num` 来自 `/pools/{id}.json` 的 `post_ids` 数组下标（站点权威）；
  - 撞名 **比 sha256 判定**：相同 → 幂等不写、只补 location；不同 → 回退 `{work_id}.{ext}`；极少数无法创建文件时做最小转义并报 Doctor。
- 理由：文件名已能表达顺序时，再存一份 `order` 就是冗余、就需要与磁盘同步、sidecar 就不再轻量可手改；外部工具改顺序 = 改文件名前缀，同样无需实现自己的协议。
- 影响：ADR-AND-025 中「成员文件名用稳定 ID + 顺序写 `order`」的部分**废弃**；「按文件数分流建目录」的部分**继续有效**。
- 补充事实：**Danbooru pool 是平的，不存在「父 pool」**；pool 的成员与顺序均由 `/pools/{id}.json` 的 `post_ids` 给出，`/posts.json?tags=ordpool:{id}` 也保证顺序。
- 状态：已定（2026-11-01）

> **2026-12-29 更新：** 对 managed 多来源 Work，页序现在由
> `work_asset.position` 和 sidecar `files[]` 数组顺序决定；文件名的“顺序唯一依据”
> 不再适用。文件名原样保留的规则继续有效。见 ADR-AND-039。

## ADR-AND-030 Danbooru 按 hash 离散存放，不用目录表达关系

- 决定：
  - Danbooru 的图存 `danbooru/{sha256[0:2]}/{sha256[2:4]}/{sha256}.{ext}`
    与 `{sha256}.json`（**两级 hash 分桶**，65536 个桶）；
  - **关系（parent/child/siblings/pool）只存在 sidecar 与 DB 中，不存在路径里**；
  - **sidecar 粒度跟着数据源走**：nhentai 一个 gallery 一份；
    **danbooru 一个 post 一份**；
  - **一个 post 一个 work**，work 不映射到磁盘目录（`gallerydl.md` §13.2）；
  - 一次导入拉**整棵 parent/child 树，不设节点上限**。
- 理由：
  - 一个 post 可属多个 pool（实测 20 个，13 个 series），目录周不住；
  - 关系是**动态的**（parent/child 随时可被编辑），目录一旦建成就固化了；
  - “单独导入放 `artists/`，作为某组成员时放组目录”会导致**同一张图两个位置**；
  - hash 存放天然去重，且一张图只有一个路径。
- 代价：**DB 丢失时 work 与关系需从 sidecar 推导重建**（已实现，2026-11-30）。
  work 的稳定标识是 **(site, post_id)**；关系用 `work_edge` 表达 ——
  不用目录，也不用「根 post」当身份。
- 影响：ADR-AND-028 里「Danbooru pool 加 `0001_` 前缀」**废弃**（不再按 pool 建目录）；
  ADR-AND-025 的「按文件数分流」**仅适用于 nhentai / pixiv**。
- 状态：已定（2026-11-01）；**2026-11-30 更正 work 身份**（见下）

### 更正（2026-11-30）：work 身份不是「根 post」

原文写的是「work 的稳定标识用**根 post 的 ID**（`danbooru:root:{id}`）」。
**与实现不符，已作废。**

`DanbooruTreeImporter` 从落地起就是「一个 post 一个 work」，
幂等键为 `source = (danbooru, post_id)`；`LibraryRecovery` 现在按同一套约定恢复
（每个 post 一个 work + 按 `parent_id` 连 `work_edge`）。

如果恢复改用根做身份，恢复完再导入同一棵树会**再建一批 work**，库就重了 ——
所以以实现为准。

代价：「一棵树」在库里不是单一实体，而是若干 work 加边。
要看整棵树就遍历 `work_edge`，**不能假设「一个 work 就是一个系列」**。

## ADR-AND-031 查看器：Danbooru 关系树按 DFS 先序左右切换

- 原决定（2026-11-01，已被本条修订）：左右滑翻 parent→child，上下滑切同一 parent 下的
  siblings；理由是把关系的两个维度映射到两个手势轴。
- 修订（2026-12-19，已实现）：
  - Danbooru 的 parent/child **没有用户可定义的顺序**；网站关系栏展示的是父在前、
    children 按上传顺序（post ID 升序），而且只展示直接关系。
  - Nexus 查看器使用一条确定的本地序列：从当前 work 沿父链找到**本地根**，
    children 按 Danbooru post ID 升序，整棵树 **DFS 先序**（先父、再依次完整走每个子树）。
  - 左右滑 = 沿这条序列切上一个 / 下一个 post；走到整棵树的根/末尾后继续向外滑，
    按库卡片顺序切到上一张 / 下一张卡片（系列卡内部算一个位置），没有相邻卡片才停住、
    不循环。切到上一张卡片时从它的末尾开始（系列最后一个成员 / 多页作品最后一页），
    切到下一张卡片时从根 / 第一页开始；工具栏显示「树 i / n」。非 Danbooru work 或
    孤立 work 仍按库卡片顺序，不显示树标记。
  - 原「上下滑切换 siblings」取消：siblings 已作为 children 出现在水平序列中，
    不再引入第二个手势维度。
  - 只遍历本地已有 work：缺失祖先时以本地最上面的节点为根；缺失子节点不补网络请求。
- 实现补记（2026-12-19）：work 间切换的入场动画方向由导航动作显式传入
  （下一个从右、上一个从左），**不再比较 `workPosition` 数值**——库卡片位置和
  关系树位置不可比，从单 work 进入系列时从库位置跳到「树 1/n」会误判方向。
- 理由：网站自身只给直接关系，同一父下的 children 有上传顺序；DFS 让「父在子前」
  与子树连续性同时成立，适合连续左右翻看。`gallerydl.md` §12 的「parent/child
  无自定义顺序」仍然成立，这里定义的是本地展示顺序。
- 约束：不做 RTL；不做双页并排；节点上限不做额外限制（导入时已经是整棵树/整组）。
- 状态：已定（2026-12-19 修订，已实现）

## ADR-AND-032 许可证改为 AGPL-3.0-or-later

- 决定：本仓库自写代码的许可证从 GPL-2.0 改为 **AGPL-3.0-or-later**。
  `LICENSE` 换成 AGPL-3.0 全文（FSF，2007-11-19 版），`NOTICE` 同步改写。
- 背景：改之前 `LICENSE` 是 GPL-2.0 全文（正文里没有 "or later" 的声明），
  而 `NOTICE` 写的是 `GPL-2.0-or-later` —— 两处口径本来就不一致，这次一并统一。
- 理由：要「传染性最强」的 copyleft。AGPL-3.0 比 GPL-3.0 多一条第 13 条：
  只要程序**支持通过网络与用户交互**，就要向这些用户提供源码；GPL-3.0 只管分发。
- 对本项目的影响：
  - 纯本地 Android 应用不触发 §13（没有网络交互），实际义务与 GPL-3.0 相当；
  - 以后若加「自建同步服务 / 远程 API」，那台服务必须能给出源码；
  - §6 的 Installation Information（反 Tivo 化）只在把软件预装进「用户产品」时触发，
    分发 APK 给用户自装不触发；
  - F-Droid 接受 GPL/AGPL 系；本项目不上 Play，无渠道冲突。
- 约束：
  - AGPL-3.0 与 **GPL-2.0-only 不兼容**：`repos/gallery-dl/` 只能作为独立程序
    聚合分发，`core/gallerydl` 必须坚持「独立实现、不逐行翻译」（详见 NOTICE）；
  - AGPL 只覆盖代码，不覆盖数据（tag 数据库、映射表另有许可）。
- 状态：已定（2026-12-06）

## ADR-AND-033 Pixiv 暂不实现；若实现走网页端点

- 决定：
  - **现在不做 pixiv 客户端**，可行性结论落在 [\docs/spec/pixiv.md\](spec/pixiv.md)；
  - 将来做时走**方案 B：网页端点 + 用户自己的登录态**，不用 App API；
  - 图片下载**必须**带 \Referer: https://www.pixiv.net/\（实测 403 vs 200）；
  - 动图（ugoira）不在首批范围。
- 理由：
  - gallery-dl 走的是 app-api + OAuth refresh_token，硬编码第三方 App 的
    client_id/secret 并伪造 App 头 —— 要用户跑 OAuth、secret 会失效、
    而且是在冒用 App 身份（ToS 灰色）；
  - 实测网页端点在**匿名**下就能拿到公开作品的元数据与图片，
    合规上更干净（用户以自己的身份登录）；
  - 动图需要 ffmpeg / MediaCodec，Android 上没有现成能力。
- 代价：
  - 收藏 / 关注依赖登录态，网页路径尚未验证（试过返回 404）；
  - 画师同步是 **N+1 请求**（profile/all 只给 id），需要节流且能中断；
  - 现有 \LibraryPath.Pixiv\ 的平铺布局在高产画师下会撞 FUSE 大目录问题，
    实现前必须先定新布局（见规格 §5）。
- 状态：已定（2026-12-06），待实现

> **2026-12-29 更新：** Pixiv 已纳入首期实现范围（见 ADR-AND-039）；
> “暂不实现”不再成立。网页端点、用户登录态、必须带 Referer、不用 App API、
> ugoira 暂不支持等结论继续有效；布局改为共享 gallery 的两层 UUID 分桶。

## ADR-AND-034 库页面：Danbooru 关系树是虚拟系列卡片

- 决定：
  - 本地 `work_edge` 连通的 Danbooru work 组成一棵树；库页面**一棵树一张卡**。
    卡片标题和封面取**当前本地根 work**（最接近根、有本地父链尽头的那个 post）。
  - 根本身没有封面时，按 DFS 先序找第一个有封面的成员作为兜底；补全缺失 parent
    并重新导入后，树重新推导，根与封面跟着换成新的真正根，不固定使用旧封面。
  - 点系列卡进入**系列详情页**，按 DFS 先序列出全部成员；点成员进入查看器。
    只有一个 work 的树按原逻辑直接进查看器/作品详情，不经过空的系列详情。
  - 有筛选时：系列只要任一成员命中就保留整张卡；卡片记录命中数量，系列详情
    仍展示全部成员并高亮命中的 work。
  - 删除：系列详情里可以删单张、多选删几张，也可以删整个系列；库页面多选
    选中系列卡等同于选整个系列。复用现有批量删除的预演/确认/可选删文件流程。
    删除后重新推导树：删中间节点可能让一棵树拆成多棵，根和封面随之变化。
  - 虚拟系列不是 Work/Collection：不写 DB、不占用 work 身份；它只是由
    `work + work_edge` 实时推导的展示分组。
- 理由：用户需要从一张卡进入整棵树，而不是在库里看到散落的多个版本；
  真实 work 仍保持「一个 post 一个 work」，否则导入、恢复、去重和删除都会混淆。
- 代价：筛选、排序、多选删除都要从 work 级升到卡片级；根变化时卡片 key 变化，
  滚动位置/LazyGrid 状态可能重建，这是可接受的。
- 状态：已定（2026-12-19，已实现）

## ADR-AND-036 退役 Work.ownership；文件安全由 location.kind 决定

- 决定：
  - 删除 `Work.ownership` 与 `Ownership` 枚举；`WorkLayout` 保留，仍决定删除时删成员文件还是删目录。
  - 文件位置的 `LocationKind` 是唯一安全依据：`Managed`/`Torrent` 允许默认删除文件；`Original` 外部文件默认只删 DB（旧 `includeFiles` 二次确认入口仅作历史兼容）。`WorkDeleter` 汇总成员 asset 的 location.kind，全部可删才按 WorkLayout 生成删文件计划。
  - `LibraryOrganizer` 的 `AlreadyManaged` 判断看成员位置是否全是可删的 location，不再看 ownership；导入/恢复流程不再写 ownership。
  - 旧 SQLite 的 `work.ownership` 列保留为兼容列，应用不读不写；不新增删列迁移。
  - 存储页移除“已托管”逐行列表，改为顶部汇总（作品数/文件数/在 Nexus 布局下的数量），只列仍需处理的外部位置遗留；“无 location”的异常单独计数并提示一致性检查。
- 理由：
  - 新下载与本地导入都已落入 Nexus 布局并写 sidecar；原 `Ownership` 与 `AssetLocation.kind` 重复且漂移。2026-12-28 真机只读核对：`ownership=managed` 只有 6 个 nhentai，`original=4727` 全是 Danbooru，但 5036 个 location 全是 Managed；按旧标记“已托管”只显示 6 个、并错误列出 4727 个“可以整理”。
  - 文件级位置种类比 Work 级人工标记更贴近事实；也避免“整理”对已经位于哈希分桶布局的 4727 个 Danbooru 作品重复搬运。
  - 正常作品不需要用户逐行查看；存储页保留汇总与诊断入口即可。
- 代价：旧 DB 的 ownership 列暂时留着（无害冗余）；如果以后确认不再需要，可单独做删列迁移。修改了 `WorkDeleter` 语义测试为 LocationKind × WorkLayout，并新增 `LibraryStorageClassificationTest`。
- 状态：已定（2026-12-28，已实现）

## ADR-AND-035 库搜索与排序

- 决定：
  - 搜索浮层采用**草稿 + 应用**：标题和标签只在浮层内暂存，点「应用」才提交
    一次筛选；取消/返回丢弃草稿。标签选择不再点一个就查一次库。
  - 多标签筛选保持 AND，并支持**任意数量**标签（不再写死 1/2/3 个；原实现
    超过 3 个会静默忽略后面的标签）。
  - 排序提供两组模式，每组都支持正反方向：
    - **添加时间**（我们的导入时间；系列取最近一次有新成员导入的时间，默认新→旧）；
    - **Danbooru post ID**（系列取**根 post ID**；非 Danbooru work 排在有 ID 的后面）。
  - 排序在筛选、聚合成卡片之后应用；结果稳定（同键用卡片 key 兜底）。
- 理由：我们的导入顺序与 Danbooru 站点上传顺序是两件事——后来导入的旧 post
  ID 可以更小；父贴也可以比子贴新。必须让用户显式选择，不能用一个字段假装两者等价。
- 代价：`Danbooru post ID` 排序只对 Danbooru 来源有意义；nhentai/手动 work 没有
  这个键，只能固定排在后面。添加时间目前依赖 `work.created_at`，同批导入会有相同
  时间，暂不引入手动排序字段。
- 状态：已定（2026-12-19，已实现）

## ADR-AND-037 空 Danbooru work 是持久的「待下载」状态

- 背景：收藏同步/普通导入会先写 work 树再逐个下载。11955188 的 `work` 存在
  但 0 成员，媒体/sidecar 都没落盘；收藏 meta 的 `pendingPostIds=[11955188]` 仍在，
  但普通下载队列为空，界面没有重试入口。所有 112 个 mp4 都有配对 sidecar，
  无孤儿媒体/临时文件，因此不是“媒体写完但 JSON 失败”。
- 决定：把 `source.site == "danbooru" && memberCount == 0` 的 `WorkSummary` 当作
  可重试的未完成下载；存储页顶部汇总下显示「待下载的作品（N）」卡片，逐项显示
  post ID、重试按钮、重试失败原因。重试按 `source_post` 取 post 元数据，
  复用 `DanbooruPostDownloader.download()`；成功后 `DanbooruPostImporter` 按
  source 挂回原 work。空 work 本身就是持久 pending 标记，不依赖内存队列。
- 理由：覆盖收藏同步、普通导入、写盘失败、进程被杀等所有“树写了、文件没下载”的
  情况；不需要新增表/队列文件，进程重启后自动重新发现。下载器幂等（hash 路径、
  sidecar 重写、按 source 找已有 work），重试安全。
- 验证：2026-12-28 真机点「重试下载」后 11955188 的 mp4（13,189,231 字节）与
  sidecar 落盘，work 增加 1 个 video 成员、md5 匹配，空作品数 0、文件数 5036→5037。
- 状态：已定（2026-12-28，已实现；`LibraryStorageClassificationTest` 覆盖分类）

## ADR-AND-038 多来源画廊：共享目录、多来源元数据、来源内资产身份

- 决定：
  - e-hentai 与 nhentai 都支持，互补而非二选一；e-hentai 可作图像来源、nhentai
    可作元数据/标签来源，也支持 nhentai 直接下载。
  - 一个物理 Work 独占一个来源中立目录 `/Nexus/gallery/<workId>/`（e-hentai 与
    nhentai 共用）；Danbooru 的 `danbooru/<sha 分桶>/` 不变。
  - 一个 Work 可有 0..N 条 `work_source(site, source_kind, source_id, url, metadata_json…)`；
    同一远程对象唯一归属一个 Work。增加另一来源元数据不移动/不替换文件。
  - **不做 edition/upgrade**；图片只保留实际下载的一套。
  - `asset` 加 `file_source_site`，唯一键改为 `(file_source_site, content_hash)`；
    跨来源不比较哈希/感知哈希/标题等，不复用 Asset；只做来源内去重。
  - `work_asset` 加显式 `position`，顺序不再依赖文件名。
  - `work_source_tag` 保存每个来源的原始/映射标签；`tagging` 继续做有效搜索标签
    （来源都保留；默认搜索取并集，手工优先）。来源筛选从 `work_source` 聚合。
  - 现有 nhentai 目录与 source 字段按 [spec/multi-source-gallery.md](spec/multi-source-gallery.md)
    §7 迁移；施工前保留旧列作为兼容。
- 理由：e-hentai/nhentai 的元数据和图像可以互补，同一作品不应因知道第二个来源就
  变成两个 Work；目录不应表达唯一来源。跨来源去重会产生逻辑歧义，且各站 API 是否
  提供可靠哈希不确定，所以只做来源内去重。
- 代价：数据库与导入/扫描/恢复/删除/搜索/UI 均受影响；必须一次迁移（新 `.sqm`），
  其中 asset 索引重建、可能拆分的旧 asset、目录搬迁需要 dry-run 与回退。
- 状态：**设计定稿，未实现**（2026-12-28；施工前备份提交）

> **2026-12-29 更新：** 本文的一层 gallery 路径和部分源模型会由
> ADR-AND-039 / [artist-supplement.md](spec/artist-supplement.md) 的后续设计修订
> （两层 UUID 分桶、来源 schema 统一、sidecar v3、数据库重设）。
> 当前已实现的一层布局仍按本文工作，迁移尚未开始。

## ADR-AND-039 Danbooru 作者中心的 Pixiv 补充采集与新库模型

- 决定：
  - 定位改为以 **Danbooru 作者**为中心，Pixiv 等外部来源的作品作为本地补充，服务后续
    AI 训练；Pixiv 首期只做单个 artwork，WebView 登录 + 网页 Ajax + 用户 Cookie，
    不用 App API，用户列表/收藏/搜索/小说/ugoira 首期不做；
  - 新增 Danbooru artist 实体、平台 URL（含 Pixiv userId）和 `work_artist`；
    已下载 Pixiv 作品可按 `userId` 反查 `artist_urls` 重新匹配作者，不重新下载；
    作者资料同步只取资料，不扫描作品；
  - 多来源 Work 以最早加入的 `work_source` 作为展示主来源，不保存
    `primary_source_id`；`Work.title` 独立，后来附加来源不覆盖；
  - 一个 Pixiv illust 一个 Work，多页为成员；共享 gallery 改为
    `/Nexus/gallery/<uuid[0:2]>/<uuid[2:4]>/<uuid>/`，内部 UUID 写入 sidecar；
  - 同一 Work 只保留不同内容哈希的图片；`page_count` 是来源当前页数，和本地图片数
    分开；不存在旧历史/版本模型，更新只补充新哈希，旧图保留；
  - 手动检查更新，使用 Pixiv `uploadDate`/`reuploadDate`/`pageCount` 作为图片内容
    锚点，变化或不确定时再下载全部页面按 SHA-256 比较；提供强制完整核对；
  - 统一来源模型：每个来源 payload 带 `payload_schema`，共享 source 外层，来源标签
    只放在来源级统一 `tags[]`；sidecar v3 精简为 `name + sha256` 文件、来源 metadata、
    artists、user_tags；`file_source_site`（实际字节来源）和 `sources[].site`
    （metadata 来源）都保留；
  - 用户接受**破坏性数据库更新**：新版本可删除旧 DB 重建；删掉 `external_ref`、
    collection、ownership、旧 source 字段、forgotten 状态等冗余；**保留 MD5**
    （Danbooru 下载前去重的必要缓存），重做 `work_source_tag`，补作者/来源映射表；
    `tagging_origin` 记录 canonical 标签由哪条来源贡献；
  - 各来源下载任务统一到一个队列/前台服务（先不做多作品并发，保留现有通知，
    支持暂停/继续/取消/杀进程恢复，失败保留 staging/已完成页）；
  - 标签映射直接来自 Danbooru Wiki `other_names`，支持标签改名/别名/合并的在线
    更新；未映射原始标签保留但不进训练 caption；
  - 训练数据方向：只用 Danbooru canonical 词汇，任何来源映射到 canonical 的标签
    都可作为候选，未映射原始标签、标题和描述不进入 caption；最终由用户在
    Nexus Companion 的标签审核界面逐张确认/修改/删除。只过滤 AI 生成作品，
    R-18/低分辨率/缺标签允许；保留图片可进入训练集；导出按内容哈希去重且
    Danbooru 优先，导出格式留待以后。
- 理由：作者补充和训练数据需要作者、来源、文件身份、标签 provenance 分离；
  Pixiv 文件名会随编辑复用，不能作为内容身份；用户接受破坏性升级，正好清除多轮
  迭代遗留的双重来源和死表。
- 代价：数据库、sidecar、导入/恢复/搜索/作者 UI、全部下载入口都要统一改造；
  需要一次性把旧 DB 的用户数据（手工标签、内部 UUID 等）补进 sidecar 再重建。
  多来源主来源/标签 provenance、作者页、队列细节、迁移恢复仍有未定项。
- 状态：**Phase 0 决策已冻结，Phase 1A 实施中**（2026-12-29）。完整决策与待定清单见
  [spec/artist-supplement.md](spec/artist-supplement.md)；实施顺序与各阶段完成门槛见其中 §10。
