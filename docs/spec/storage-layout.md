# 库布局与 Sidecar（`core:storage` 之上的「命名约定」）

> 状态：v1.3 · 2026-12-28 · 布局、sidecar、文件位置安全、恢复
> v1.1：写入通道改为 **真实路径 + `MANAGE_EXTERNAL_STORAGE`**（ADR-AND-027，废弃 ADR-AND-022）。
> v1.2：**成员文件名原样保留**，取消 sidecar 的 `order` 字段，顺序回到「文件名推导」；
> 仅 Danbooru pool 加 `{num:04}_` 前缀。新增 §3.6（目录/文件名分离）、§4.4.1/§4.4.2（pool 前缀与获取）。
> v1.3：**退役 Work 级 `Ownership` / “托管”用户分类**。文件能不能删由每个
> `asset_location.kind` 判断（`LocationKind.allowsFileDeletion`），不再有 Work 上的人工归属；
> `work.ownership` 旧列仅留在 SQLite 表里兼容历史 DB（代码不读不写）。见 ADR-AND-036。
> v1.4（**第 1 步已施工，2026-12-28**）：e-hentai/nhentai 共用来源中立的
> `/Nexus/gallery/<workId>/`，Work 可有多条 `work_source`；Danbooru 仍用
> `danbooru/<sha 分桶>/`。目标目录、schema、来源内去重与迁移见
> [multi-source-gallery.md](multi-source-gallery.md)（ADR-AND-038）。
> **2026-12-29 后续：** 作者补充采集的 Phase 1B 已把 gallery 改为两层 UUID 分桶、
> gallery sidecar 升到 v3，并让运行时写入 v3（旧 v2 仍可读）；目标设计见
> [artist-supplement.md](artist-supplement.md)（ADR-AND-039）。旧 schema 清理与
> 破坏性 DB 重建尚未完成，下文关于旧 schema / 单 source 的记载仅作为历史与兼容说明。
> 实际页序以已实现的 `work_asset.position` / sidecar 数组顺序为准，而不是本文部分旧段落的文件名排序。
> 现有 6 个 nhentai Work 已从旧 `nhentai/<galleryId>/` 迁到新目录；本文下文关于
> 旧 nhentai 路径、单 source 的记载仅作为历史/兼容说明，实际路径以上述说明为准。
> 相关：[storage.md](../storage.md) · [core-storage.md](core-storage.md) · [importer.md](importer.md)
> · [ingest.md](ingest.md) · [works.md](works.md) · [data-model.md](data-model.md)

## 0. 本文解决什么

**「磁盘上的路径」和「DB 里的记录」谁是真相。** 结论：

> **路径 + sidecar 是权威，DB 是缓存。**
> DB 损坏、App 被卸载重装、用户用别的工具挪了文件 —— 只要路径和 sidecar 还在，库就能重建。

这条结论对实现有三处硬性反压，贯穿全文：

1. **路径必须自解释**：从路径能看出「这是哪个来源、哪个 work、哪个成员」；
2. **sidecar 与 work 内聚**：一个 work 的 sidecar 与其文件在同一目录；
3. **不做「路径含义取决于 DB」的设计**：同一路径在任何时刻含义唯一。

---

## 1. 文件安全看 `location.kind`，不再有 Work 级“托管/就地”

**能不能动文件**是文件位置（`asset_location.kind`）的性质，不是作品或下载来源的性质。
`LocationKind` 是文件安全性的唯一来源：

| `LocationKind` | 文件在哪 / 谁来管 | 默认能否删文件 |
|---|---|---|
| `Managed` | Nexus 布局下，路径自解释；sidecar 在磁盘上 | ✅ |
| `Torrent` | BT 下载产生、由 Nexus 管理的文件 | ✅ |
| `Original` | 用户自己的外部文件，就地索引；sidecar 只在 DB | ❌（旧二次确认入口见下） |
| `Cache` | 缩略图等缓存，不属于 work 成员 | — |

### 1.1 与「形态」正交：`LocationKind` × `WorkLayout`

「能不能动文件」由上面的 `AssetLocation.kind` 回答；「删哪些路径」仍由
`WorkLayout` 回答。`Work.ownership` 与 `Ownership` 枚举已从模型与逻辑中删除。

| | `WorkLayout.Flat`（平铺） | `WorkLayout.Folder`（独占目录） |
|---|---|---|
| **成员位置含任一不可删的 `LocationKind`** | 默认只移除 DB 记录，不碰文件 | 默认只移除 DB 记录，不碰文件 |
| **全部成员位置可删（Managed/Torrent）** | 删成员文件 + sidecar，父目录保留 | 删整个目录（有外来文件则阻止） |

- `WorkDeleter.plan()` 汇总成员 asset 的所有 location.kind；全部可删才按 `WorkLayout`
  生成文件/目录删除计划；否则默认 `files = []`。历史上 `includeFiles = true` 的
  显式二次确认入口仍保留，仅用于外部位置的旧流程。
- `LibraryOrganizer` 的幂等判断也看 location：所有成员位置都已是可删位置则
  `AlreadyManaged`，不重复搬运。
- nhentai 本地导入成功后会自动 organize（copy-first → 写 sidecar → 删源）；
  Danbooru 下载直接写 `/Nexus/danbooru/<hash 分桶>` + sidecar，location 从一开始就是
  `Managed`。**两者物理上都在 Nexus 布局下，不再有“托管 vs 下载”的状态差别**；
  剩下的区别只是来源（`source.site`）、`WorkLayout` 和 sidecar 格式。
- 需要保护的是真正位于外部的 `Original` 文件（例如旧版就地索引）。整理这些历史
  遗留时才写入 Nexus 布局。新导入不再产生这类“本地导入=就地”的状态。
- `work.ownership` 旧列留在 SQLite 表中，仅为不丢旧数据/不触发删列迁移；新插入走
  默认值，**应用不读取**。Work 上不再有 `ownership` 字段。

> **存储页不再逐行列出“已托管作品”。** 页面顶部只显示汇总（作品数、文件数、多少
> 在 Nexus 布局下）；只有仍存在外部位置的历史作品才出现“可以整理”，无 location
> 的异常数量会单独提示。**空 Danbooru work（有 work 行但 0 成员）视为持久的
> “待下载”标记**：存储页显示「待下载的作品」并可重试，按 source_post 重新取元数据、
> 复用幂等下载器，成功后挂回原 work（ADR-AND-037）。
> §6、§10、§11 中出现的 Ownership / “托管”字样是 2026-11-01
> 当时的实现记录；当前权威语义以本节和 ADR-AND-036 为准。

---

## 2. Nexus 根与写入通道

### 2.1 访问方式：真实路径 + `MANAGE_EXTERNAL_STORAGE`

```xml
<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />
```

```kotlin
// 启动 / 恢复 / 每次进前台都要检查，权限可能被系统或用户撤销
if (!Environment.isExternalStorageManager()) {
    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:$packageName")))
}
```

- `WRITE_EXTERNAL_STORAGE` 在 API 30+ 是 no-op，**不要**依赖它；
- 覆盖范围：主存储、SD 卡、OTG 根目录（[storage.md](../storage.md)）；
- 不覆盖：其他 App 的 `Android/data`、`Android/obb`、`/data`、`/system`；
- 代价：用户需在系统设置里手动开启一次；OEM 可能在更新后重置，属已知风险。
- **“目录存在”不等于可访问**：重装后 `MANAGE_EXTERNAL_STORAGE` 可能被重置；此时部分 ROM 上目录和标识文件仍可 stat，但 `listFiles()` 返回 `null`。库根就绪检查（`LibraryRoot.ensure`）必须验证真的能列出目录；恢复遇到不可读目录要报告问题，不能返回“恢复 0 个”的空成功。

> **发布渠道**：`MANAGE_EXTERNAL_STORAGE` 在 Google Play 几乎不会被批准，
> 本项目不上 Play（ADR-AND-009 / ADR-AND-020），侧载与 F-Droid 均可接受。

**为什么不用 SAF / MediaStore**（记录取舍，避免反复）：

| 方案 | 问题 |
|---|---|
| `MediaStore.Images` / `Downloads` | 只能写固定根；`.nomedia` 写不进去（非媒体 MIME）；写入即被索引 |
| SAF（`OPEN_DOCUMENT_TREE`） | 用户需手动选目录；无 `fsync`、无跨卷 `rename` 语义；`Storage` 接口要另做一套 backend |
| **真实路径 + 全文件权限** | 开箱即用（根可直接创建）；`File` 语义完整；`core-storage.md` 的接口设计原样成立 |

### 2.2 库根

- **默认根**：`Environment.getExternalStorageDirectory()/Nexus`，首次启动**直接创建**，无需用户操作；
- **允许多根**（[ingest.md](ingest.md) §2）：用户可加 SD 卡 / OTG 根；重叠时按**最深的根**归属；
- **可移动卷**（SD/OTG）：按卷 ID 识别，未挂载时整根离线 → `RootUnavailable` → **不标 missing**（[core-storage.md](core-storage.md) §5）。

### 2.3 `.nomedia`

- 在**库根**创建 `.nomedia`（`File.createNewFile()`，真实路径下完全合法）；
- 若是已有目录、之前被扫过，需 `MediaScannerConnection.scanFile` 触发重扫清除旧索引；
- **只在根放一个，子树自动继承** —— 2026-11-01 在 Xiaomi 2312CRAD3C
  （Android 14）做了对照实验：

  | 文件 | 位置 | MediaStore |
  |---|---|---|
  | 同一 jpg | `/Download/nexuscontrol/`（无 `.nomedia`） | ✅ 已索引 |
  | 同一 jpg | `/Nexus/nhentai/111111/`（祖父目录有 `.nomedia`） | ❌ 未索引 |

  不需要在每个 work 目录里重复放 —— 一库几万个作品目录，每个放一个既丑又慢。

### 2.4 卸载与重装

| 位置 | App 卸载后 |
|---|---|
| 库根（共享存储） | **保留** |
| `.nomedia`、sidecar、媒体文件 | **保留** |
| DB、缓存、缩略图 | 删除 |

重装后：重新授予全文件权限 → 库根路径仍在 → **按路径 + sidecar 全量重建**（见 §7）。

### 2.5 删除权限的硬约束

> [!CAUTION]
> 全文件权限意味着**我们能删任何文件**。因此：
> **只删除 Nexus 自己写入的文件，以及用户在「整理」流程中显式确认过的源文件。**
> 绝不扫描式删除、绝不清理「看起来像我们的」目录、绝不在没有用户确认的情况下删源。

---

## 3. 布局

### 3.1 一棵树

```
{Nexus 根}/                        ← 默认 /storage/emulated/0/Nexus
├─ .nomedia                       ← 只在根放一个（§2.3）
├─ .nexus-root.json               ← 库根标识（见 §4.3）
├─ nhentai/
│   └─ {gallery_id}/
│       ├─ 1.jpg                      ← 原文件名（站点给的）
│       ├─ 2.jpg
│       └─ .nexus.json
├─ danbooru/
│   ├─ pools/
│   │   └─ {pool_id}/
│   │       ├─ 0001_{post_id}_{原名}.jpg    ← ★ 唯一加前缀的地方（§4.4.1）
│   │       ├─ 0002_{post_id}_{原名}.webm
│   │       └─ .nexus.json
│   └─ ab/cd/                        ← ★ hash 分桶（sha256 前 4 位）
│       ├─ abc123….jpg
│       └─ abc123….json              ← 每张图一份 sidecar（§4.1）
└─ pixiv/
    └─ {user_id}/                    ← Pixiv 的画师 ID
        ├─ {illust_id}_p0.jpg
        ├─ {illust_id}_p0.json
        └─ {illust_id}/              ← 多页时才是目录
            ├─ {illust_id}_p0.jpg
            ├─ {illust_id}_p1.jpg
            └─ .nexus.json
```

### 3.2 来源 → 布局规则

| 来源 | 顶层目录 | 粒度 | 分流依据 |
|---|---|---|---|
| nhentai | `nhentai/{gallery_id}/` | work | 一个 gallery 一个目录 |
| **danbooru** | `danbooru/{hh}/{hh}/` | **asset** | **按 sha256 两级分桶**（§3.2.1）|
| pixiv | `pixiv/{user_id}/` | work | 按页数分流 |

**路径中的名字一律用 ID**（§3.6）：`{artist_id}`、`{user_id}`、`{illust_id}` ——
**不是** `{artist_slug}`、`{artist_name}`、`{title}`。

关于 nhentai **不建画师层**：这使「同一画师的作品无法按目录成组浏览」，
归并展示交给 DB 的 `external_ref` / tagging（画师本身就是一个 tag）。
若将来需要目录级成组，只能加一层 `nhentai/{artist_id}/{gallery_id}/`，属向后兼容的插入。

### 3.2.1 Danbooru 为什么按 hash 离散存放

**早期方案（已废弃）**：`danbooru/pools/{pool_id}/` + `danbooru/artists/{artist_id}/`。

它推导不下去，因为 Danbooru 的「组」不是单一概念：

| 关系 | 语义 | 有边界吗 |
|---|---|---|
| **siblings**（同 parent 的兄弟）| 同一张图的不同版本 | ✅ 同一 `parent_id` |
| **parent → child** | 先后顺序（看图就是按这个顺序）| ✅ 向上/向下唯一定义 |
| **pool** | 用户维护的具名集合 | ✅ `post_ids` |
| **artist** | 标签匹配 | ❌ 无权威边界 |

麻烦在于：

- **一个 post 可同时属于多个 pool**（实测一条 post 属 20 个 pool，其中 13 个是 series）；
- **关系是动态的**——parent/child 随时可被编辑，目录一旦建成就固化了；
- **同一张图会在两个位置**——单独导入时想放 `artists/`，作为某组成员时又想放组目录。

所以 Danbooru 的图**不用目录表达关系**：

```
danbooru/{sha256[0:2]}/{sha256[2:4]}/{sha256}.{ext}
danbooru/{sha256[0:2]}/{sha256[2:4]}/{sha256}.json
```

**关系只存在 sidecar 与 DB 里，不存在路径里。** 好处：

| 好处 | 说明 |
|---|---|
| 一张图一个路径 | 不会出现「同一张图两个位置」|
| 关系变化零成本 | 改 sidecar / DB 即可，不动文件 |
| 天然去重 | 同 hash = 同一份内容，不论从哪来 |

**分桶用两级（`ab/cd`，65536 个桶），不用三级：**

| 层级 | 桶数 | 100 万张时平均每桶 |
|---|---|---|
| 一级 `ab/` | 256 | ~3900 |
| **两级 `ab/cd/`** | **65,536** | **~15** |
| 三级 `ab/cd/ef/` | 16,777,216 | ~0.06（99.9% 空目录）|

三级的代价：备份/同步工具遍历上千万空目录很慢，文件管理器也翻不动，
而收益已递减（两级下平均 15 个/目录已经很好）。

> [!NOTE]
> 这条只适用于 **Danbooru**。nhentai 仍然是「一个 gallery 一个目录」，
> 因为一个 gallery 天然就是一个完整的、有页序的作品（ADR-AND-030）。

### 3.3 「按文件数分流」适用于哪些来源

> **work 有多个文件 → 独占一个目录；work 只有一个文件 → 与同级文件平铺。**

| 来源 | 适用这条吗 | 原因 |
|---|---|---|
| nhentai | ✅（但永远是“多文件”）| 一个 gallery 就是一组页 |
| pixiv | ✅ | 单页 / 多页两种都存在 |
| **danbooru** | ❌ | 按 hash 分桶（§3.2.1），与文件数无关 |

- 多文件 work 天然数量少、每目录内容多 → **不会造成目录爆炸**；
- 单文件 work 数量可能上万，但它们**平铺**在 `{artist_id}/` 下，不额外产生目录。

### 3.4 目录条目数的实测边界

| 情形 | 条目数量级 | 处置 |
|---|---|---|
| `nhentai/` 下 gallery 目录 | 数千~数万 | 可接受；`f2fs`/`ext4` 目录索引支撑百万级 |
| `pixiv/{uid}/` 下文件 | 数百~数千 | 可接受 |
| **`danbooru/{hh}/{hh}/`** | **平均 ~15**（100 万张时）| ✅ 两级分桶就是为了这个 |

**nhentai / pixiv 不按日期/年份分桶。** 分桶会让「路径自解释」多一层与语义无关的噪音，
而分桶要解决的问题（`readdir` 太慢）只在极端情况下出现。

> **Danbooru 是例外**：它按 hash 分桶，但那**不是为了性能** ——
> 是因为关系不能进路径（§3.2.1）。性能只是附带的好处。

### 3.5 预留：分桶（不做，但路径不许堵死）

若将来必须分桶，只能**在 work 标识之上插入一层**：
`danbooru/artists/{id}/{bucket}/{post_id}.jpg`。
因此 **sidecar 中禁止出现「与目录层级耦合」的字段**（如「在第 N 层」），
所有定位信息一律写完整相对路径（§4.2）。

### 3.6 字符集：目录只含 ID，文件名原样保留

**目录**和**文件名**适用不同规则：

#### 目录：只允许站点固定词与稳定 ID

> **任何用户可提供的字符串（作者名、标题、标签）都不进目录名。**

原因：作者名可以包含 `/`（如 `fate/stay night`）、`:`、`?`、`*`、`|`、结尾空格/点、
Windows 保留名（`CON`/`PRN`/`NUL`/`COM1`…）、或超长日文；且**可以随时改名**。
一旦名字入路径，就同时在「合法字符」和「改名后搬目录」两个问题上破产。

目录名允许出现的字符集因此是封闭的：

```
[a-z0-9_-]  和  /        （大小写一律小写）
```

允许的目录成分仅三类：

| 类型 | 例 | 说明 |
|---|---|---|
| 站点固定词 | `nhentai`、`danbooru`、`pools`、`artists`、`pixiv` | 代码内常量 |
| 站点数字/固定 ID | `gallery_id`、`pool_id`、`post_id`、`illust_id`、`artist_id`、`user_id` | 站点侧不可变 |
| 我们生成的固定词 | `.nexus.json`、`{id}.json`、`.nomedia`、`.nexus-root.json` | 代码内常量 |

因此 `{artist_id}` 而不是 `{artist_slug}`，`{work_id}` 而不是 `{work_title}`。
展示用的名字一律只存在 sidecar 与 DB 中。

#### 文件名：**原样保留**，Nexus 不改名

> **下载下来叫什么就是什么。**（唯一例外：Danbooru pool 加 `{num:04}_` 前缀，见 §4.4）

| 来源 | 文件名 |
|---|---|
| nhentai | 站点给的名字（`1.jpg`、`2.jpg`…） |
| pixiv | 站点给的名字（`{illust_id}_p0.jpg`…） |
| danbooru 散图 | 站点给的名字（`__artist_danbooru_1234567.jpg`） |
| danbooru pool | `{num:04}_{post_id}_{原文件名}.{ext}` |

规则：

- **不写 `sanitizeFileName()` 做常规重命名**。文件名由站点决定，我们原样保存。
- **撞名回退**：目标位置已有同名文件时，**先比 sha256**：

  | 情况 | 动作 |
  |---|---|
  | sha256 相同 | 同一内容 → **不写**，只补一条 location（幂等） |
  | sha256 不同 | 回退到 `{work_id}.{ext}`（站点 ID，与本目录内其他 work 不冲突） |

  代价：撞名时多一次全文件 hash 读取。撞名是**异常路径**（常态下文件名来自不同 post_id，不会撞），
  因此这个代价可接受 —— 换来的是「不会把不同内容误判成已存在而静默跳过」。
- **极少数无法创建文件的情况**（超 255 字节、含 `\0`）→ 最小转义后重试，并记录到 Doctor。

> 这与上面的「目录只含 ID」并不矛盾：**目录由我们决定（用 ID），文件名不由我们决定（用原名）**。
> 文件名的合法性由「站点生成的文件名本来就能落盘」这个经验保证，不需要我们干预。

---

## 4. Sidecar

### 4.1 粒度跟着数据源走

> **sidecar 的粒度 = 数据源天然的实体粒度**，不强行统一。

| 来源 | sidecar 粒度 | 位置 |
|---|---|---|
| **nhentai** | **一个 gallery 一份** | `nhentai/{gid}/.nexus.json` |
| **danbooru** | **一个 post 一份** | `danbooru/{hh}/{hh}/{sha256}.json`（与图同名）|
| pixiv | 一个 illust 一份 | 单页：`{iid}.json`；多页：`{iid}/.nexus.json` |

为什么不能统一成「一个 work 一份」：

- nhentai 的 gallery **就是一个完整作品**，成员是它的页 —— 一份 sidecar 描述整个作品；
- danbooru 的**每个 post 都是独立实体**（自己的 `post_id`、tags、rating），
  一个 post 就是一个 work；而「一棵树」的归组是**从关系推导出来的**（§7.1.2），
  所以 work 不需要有自己独立的 sidecar —— post 的那一份就是它的。

> [!IMPORTANT]
> 这不违背 §0 的「sidecar 与 work 内聚」原则 —— 只是「内聚的对象」按数据源定义。
> Danbooru 内聚到 **post**，而不是 work。

**不采用「目录级聚合 sidecar」**（一个 `.nexus.json` 装整个目录的所有图）：
并发导入会争抢同一文件，且单张图损坏时整份聚合失效。
Danbooru 按 hash 分桶后，一个目录里可能混着完全无关的图，
更不可能共用一个 sidecar。

旧规则（已废弃）：nhentai 以外的多文件 work 用 `.nexus.json`、单文件用 `{work_id}.json`。
Danbooru 现在既不属于「多文件 work」也不属于「单文件 work」，它属于
**「一图一实体」**，所以规则简化为「一图一 sidecar」。

### 4.2 字段

```jsonc
{
  "schema": 1,                       // sidecar 格式版本，独立于 DB schema
  "site": "danbooru",                // nhentai | danbooru | pixiv | local
  "work_id": "1234567",              // gallery_id / pool_id / illust_id / post_id
  "kind": "pool",                    // pool | artist_post | gallery | illust（提示性）
  "title": "…",
  "url": "https://danbooru.donmai.us/pools/1234567",
  "fetched_at": 1735689600000,       // 元数据抓取时刻（epoch ms）

  "artist": {                        // 可空；见 §4.6
    "id": "98765",                  // ★ 稳定身份，目录名的来源
    "name": "some_artist",          // 仅展示用，可变
    "url": "https://danbooru.donmai.us/artists/98765",
    "aliased_to": null,             // 站点侧改名/合并后的新 ID（可空）
    "merged_into": null             // 合并目标 work 目录的 artist id（可空）
  },

  "files": [                         // ★ 成员清单 + 成员顺序，恢复以它为准
    { "name": "0001_1234567__artist_danbooru_1234567.jpg", "size": 842133, "sha256": "…", "page": null },
    { "name": "0002_1234568__artist_danbooru_1234568.webm", "size": 2103441, "sha256": "…", "page": null }
  ],

  "tags": [                          // 站点原始标签，规范化后
    { "name": "big_breasts", "category": "general" }
  ],
  "raw": { /* 站点原始响应的裁剪版，可选 */ }
}
```

硬性要求：

| 字段 | 用途 | 恢复时的行为 |
|---|---|---|
| `schema` | 格式演进 | 不认识 → 视为不可解析，报给人看 |
| `site` + `work_id` | **唯一身份** ⇒ 同一 work | 与 DB 的 `external_ref (site, post)` 对应 |
| `files[].name` | 相对本 sidecar 的文件名 | 相对路径**禁止**含 `..` 或绝对路径 |
| `files[].sha256` | 内容身份，可校验 | 缺失时按 size 校验并标记「未验证」 |
| `files[]` 的**数组顺序** | work 内顺序 | **仅在文件名无法表达顺序时使用**，见 §4.4 |

### 4.3 `.nexus-root.json`

根目录放一份最小标识：

```json
{ "schema": 1, "kind": "nexus-root", "created_at": 1735689600000 }
```

不是重建的必要条件（sidecar 已经够），但能让「这是一个 Nexus 库根」变成 O(1) 判断，
也能在用户把库根选到某个 `artists/{id}` 子目录时立即报错。

### 4.4 顺序：**靠文件名，不靠 sidecar 的 `order`**

[nhentai.md](nhentai.md) / [works.md](works.md) / [data-model.md](data-model.md) §5 的
「不存 position、顺序由文件名推导」**全部继续成立**，本文不再做例外。

| 场景 | 顺序来源 |
|---|---|
| `original`（用户自己的文件） | 文件名自然排序（[importer.md](importer.md) §2.5） |
| `managed`：nhentai / pixiv / danbooru 散图 | 站点文件名自然排序（这些来源的文件名本身就带序号） |
| `managed`：danbooru pool | 我们加的 `{num:04}_` 前缀 |
| 以上都不成立（极端） | `files[]` 的数组顺序兜底 |

**为什么不存 `order`**：

- 会变成一份需要与磁盘保持同步的冗余数据 —— 多一份必须正确的东西，就多一个损坏源；
- sidecar 就失去了「轻量、可手改」的性质；
- 顺序本来就可以用文件名表达，多存一份是重复。

**排序在哪一层做**：

| 层 | 做什么 | 为什么 |
|---|---|---|
| `core:common` 的 `NaturalOrder` | 唯一的比较器实现 | importer 与 database 都要用，而 database 不能依赖 importer |
| SQL（`selectWorkMembers`） | 按 `role, path` **粗排** | 让结果尽量接近正确；不能在 SQL 里做自然排序 |
| `WorkRepository.members()` | 按 role 分组 + **自然排序精排** | 文件名里的数字要按数值比 |

> [!WARNING]
> **曾经按 `asset_id` 排 —— 那是随机 UUID。**
> 真机上表现为「导入的漫画顺序乱套」。导入与整理时其实都按文件名排过，
> 但那只影响**写入顺序**；读取时又按 UUID 排了一遍，前面的功夫全白费。
> 现在由 `WorkMemberOrderTest` 钉住（含「字典序与自然序不一致」的用例）。

### 4.4.1 Danbooru pool：为什么必须加 `{num:04}_` 前缀

其他来源的文件名**天然有序**：

| 来源 | 文件名例 | 自然排序是否正确 |
|---|---|---|
| nhentai | `1.jpg`、`2.jpg`… | ✅ |
| pixiv | `{illust_id}_p0.jpg`、`_p1.jpg`… | ✅ |
| danbooru 散图 | 单文件，无所谓 | — |
| **danbooru pool** | `__artist_a_danbooru_123.jpg`、`__artist_b_danbooru_456.jpg` | ❌ **按画师名排，不是 pool 顺序** |

所以 **只有 danbooru pool** 需要前缀：

```
0001_{post_id}_{原文件名}.{ext}
0002_{post_id}_{原文件名}.{ext}
…
```

- `num` 来自站点权威（§4.4.2），宽度 4，保证字典序 = 数值序；
- 带上 `{post_id}` 保证同一目录内**天然不撞名**；
- 原文件名完整保留在后半段（与上游 `filename_fmt` 一致）；
- pool 重排 → **rename 那些文件**；因为文件名含 `{post_id}`，rename 可精确对应，且崩在中途也只是「部分行新、部分行旧」，下次刷新可修复。

### 4.4.2 Danbooru pool 的获取方式（顺序从哪来）

Danbooru API 把「哪些 post 属于这个 pool」和「它们的顺序」**直接给出**，不需要推断：

| 需要的信息 | 请求 | 字段 |
|---|---|---|
| pool 元数据 + **顺序权威** | `GET /pools/{id}.json` | **`post_ids` 数组**（下标即 `num`） |
| 批量拉文件 | `GET /posts.json?tags=ordpool:{id}` | 分页返回，**顺序已由 API 保证** |

上游的做法（`repos/gallery-dl/.../danbooru.py` L189-L238）就是用 `post_ids` 的下标编号：

```python
self.post_ids = collection.pop("post_ids", ())
pid_to_num = {pid: num for num, pid in enumerate(self.post_ids, 1)}
```

**关键事实：Danbooru 的 pool 是平的，没有父子层级。**

| 概念 | 有层级吗 |
|---|---|
| Danbooru `pool` | ❌ 平铺；一个 post 可属于多个 pool（多对多） |
| Danbooru `artist` | ❌ 平铺（只有 `other_names` 别名） |
| nhentai `gallery` | ❌ 本身就是单个 work |
| Pixiv `illust` | ❌ 没有真正的「系列」容器 |
| **我们自己的 `work` 嵌套** | ✅ 自己定义的模型，与站点无关（[works.md](works.md) §4） |

因此**不存在「父 pool」这个概念**，也不需要为它建目录或存字段。

### 4.6 作者改名 / 合并：**磁盘零操作**

目录名用 `artist.id` 的直接收益就在这里：

| 事件 | 磁盘上的动作 | sidecar 的动作 |
|---|---|---|
| 作者改名 | **无** | 更新 `artist.name` |
| 作者合并（A → B） | **无**（不搬任何文件） | 旧 ID 的 sidecar 写 `artist.aliased_to = "B"` |
| 作者被删 | **无** | 保持原样，UI 显示 ID |

若目录名含作者名（`{id}_{name}` 也不行），改名就会变成「成百上千次 rename」，
且中途崩溃会留下半迁移状态，直接违背 §0 的「路径权威 + 崩溃安全」。

**合并不搬文件**：旧 ID 目录原地保留，新下载落到新 ID 目录，两个目录并存。
扫描时按 sidecar 的 `artist.id` + `aliased_to` 归并展示（归并是**展示层**的事，不是磁盘层的事）。

### 4.5 sidecar 不是 asset

sidecar 是 work 级元数据，**不参与扫描的媒体白名单、不算 asset、不参与打标**。
它由「布局/恢复层」消费；标签最终仍落在 DB 的 `tagging` 表上（[importer.md](importer.md) §2.1）。

但 sidecar 里的 `tags` 是**恢复 tag 的唯一来源**：DB 重建时用它重建 tagging。
因此 `site` + `tags` 一起构成了「DB 损坏时不丢元数据」的保证。

> [!NOTE]
> 用户手动打的标签、手动建的 collection、自定义排序 —— **sidecar 不承载**。
> 它们在 DB 损坏时仍会丢（与 [ADR-AND-017](../decisions.md) 一致）。
> 想彻底消除这一缺口，需要 open-questions 13 的「用户数据 JSON 导出」，那是另一件事。

---

## 4.7 Danbooru 的关系模型（实测于 2026-11-01）

Danbooru 的「关系」有四种，**语义完全不同**，不能混：

| 关系 | 语义 | 有边界吗 | 有顺序吗 |
|---|---|---|---|
| **siblings**（同 parent 的兄弟）| 同一张图的**不同版本** | ✅ 同一 `parent_id` | ❌ 并列 |
| **parent → child** | **先后顺序**（看图顺序）| ✅ | ✅ |
| **pool** | 用户维护的具名集合 | ✅ `post_ids` | ✅ 站点权威 |
| **artist** | 标签匹配 | ❌ | ❌ |

### 关键区认

> **纵向（parent → child）是顺序；横向（siblings）是同一位置的不同版本。**

所以一个 parent/child 树**就是一个作品**：

```
        12175617          ← 第 1 层
          │
      12201102            ← 第 2 层
        ╱     ╲
  12132894   12201500     ← 第 3 层（siblings）
```

- **纵向 = 翻页方向** → work 的成员顺序
- **横向 = 版本切换** → 同一成员的多份 asset

### 官方定义（[help:post_relationships](https://danbooru.donmai.us/wiki_pages/help:post_relationships) / [help:pools](https://danbooru.donmai.us/wiki_pages/help%3Apools)）

> "Unlike tags or parent/child relationships, the posts in a pool have a specific order."

> "Generally, parent/child relationships should be used for minor variations of the same image.
> For comics or other series of posts meant to be viewed in order, use a Pool instead."

### 拉取整棵树的算法

用户贴一个 post 链接，要拉全“整棵树”：

```
1. 向上：沿 parent_id 走到根               （层数次请求）
2. 向下：从根开始 BFS，每层一次
         GET /posts.json?tags=parent:{id}    （每层一次请求）
```

**不设节点上限**（2026-11-01 决定）。理由：用户明确要求“一次拉整棵树”，
硬上限会让大作品无法导入；代价（请求数多）由进度条与可中断性承担。

### 反面案例：pool 不能当入口

实测 post `1718172` 属于 **20 个 pool**（13 个 series，7 个 collection）：

| pool id | 类型 | 大小 | 名字 |
|---|---|---|---|
| 32646 | series | 5 | `Original_-_...[Sample]_[Muripoyo]` |
| 7868 | collection | 188 | `Touhou_-_Sekibanki's...` |
| 32652 | series | 32 | `Blue_Archive_-_Kei_x_Sex_Machine` |
| 17304 | series | 1529 | `Umamusume_-_Umabiyori` |
| … | | | |

**“贴一个 post 链接就拉整个 pool”不可行** —— 13 个 series pool 该选哪个？
而 `post_count=1529` 的 pool 也不是一次导入的单位。

所以**pool 不是 Danbooru 导入的入口**，parent/child 树才是。

### 一个有用的备用接口

```
GET /pools.json?search[post]={post_id}
```

返回该 post 所属的所有 pool，**每个都带完整的 `post_ids`**。
以后若真要做 pool 导入，用这个。

> ⚠️ **单帖接口里没有 pool 字段**：`GET /posts/{id}.json` 不返回
> `pool_string` / `pool_ids`，即使写 `?only=pool_string,pool_ids` 也会被忽略。

---

## 5. 写入流程（copy-first，永不先删源）

```
写入 managed 位置：
  1. 目标剩余空间检查
  2. 写 media → {name}.part → fsync → rename（原子可见）
  3. 逐个校验 size / sha256
  4. 写 sidecar → .nexus.json.part → fsync → rename   ← 必须最后
  5. （若来自原地）删源文件           ← 只在 4 成功之后
  6. DB 事务：asset / location / external_ref / tagging
```

不变量：

- **sidecar 出现 ⇒ 该 work 的文件已经完整落盘**。外部工具可以以此为信号；
- **源文件删除发生在 sidecar 落盘之后**，因此任何时刻崩溃，源都在；
- 崩溃残留的 `*.part` 由启动清理，不进扫描白名单。

与 [ingest.md](ingest.md) §8 的写入顺序表一致，本文只是把「sidecar 必须最后写」明确成硬约束。

---

## 6. 就地 → 托管：整理（organize）

用户明确触发，**不自动**。

```
用户在应用里点「整理」→ 选目标 work（来源已知，sidecar 已在 DB）
  ↓
按 §3 计算目标路径
  ↓
目标已存在？── 是 ──▶ 停止，报冲突给用户（不覆盖、不合并、不静默跳过）
  ↓ 否
copy-first（§5）
  ↓
原 location 更新为 missing / 删除记录（保留 asset 与 tagging）
```

| 决策 | 值 |
|---|---|
| 是否自动触发 | **否**，必须用户点击 |
| 「整理」范围 | 以 **work** 为单位（不是单个文件、不是整个目录） |
| 目标冲突 | **报错并中止**，绝不覆盖 |
| 是否可撤销 | **可**：保留 `source_uri`，提供「移回原位置」 |
| 非媒体文件 | **不接管**（`.txt`/`.zip`/`.url` 留在原处），源目录因此通常是「部分搬走」 |

> 「部分搬走」意味着**不要搬完就删整个源目录**，只删已搬走的文件。

撤销语义：`managed → original` 在本文里被禁止，但「撤销**本次整理**」是例外 —— 它是把
刚搬走的文件按 `source_uri` 搬回，恢复成整理前的状态，而不是把托管文件散落回用户目录。

---

## 7. 恢复与冲突

### 7.1 重建（DB 丢失 / 损坏 / 重装）

```
库根（真实路径）→ 遍历 → 识别 sidecar（*.json / .nexus.json）
  ↓
按 sidecar 校验 files[] 的 size / sha256
  ↓
资产：sha256 → asset；路径 → location（kind = managed）
  ↓
work：site + work_id → external_ref → work；files[] → 成员；顺序由文件名推导（§4.4）
  ↓
tags → tagging（source = import）
  ↓
无 sidecar 的媒体文件 → 散装 asset（kind = managed 但「来源未知」）
```

不需要额外写回 sidecar：**sidecar 已是权威**，重建只修正 DB。

### 7.1.1 Danbooru pool 重建的特殊性

pool 目录内的文件名自带 `{num:04}_` 前缀，因此**仅凭文件名就能恢复顺序**。
但「这个目录是一个 pool」需要 sidecar 判定：

| 目录内容 | 判定 |
|---|---|
| 有 `.nexus.json` 且 `site = danbooru`、`kind = pool` | pool work |
| 有 `.nexus.json` 但 `kind ≠ pool` | 嵌套 work（如 danbooru 多图 post） |
| 无 sidecar | 不是托管 work，按散图处置 |

### 7.1.2 Danbooru：每个 post 一个 work，关系用边表达（DB 丢失时）

Danbooru 的 work **不在路径里**（ADR-AND-030），所以恢复时得**从 sidecar 推导**：

```
1. 遍历 danbooru/**/*.json → 每个 sidecar 是一个 post
2. 每个 post → 一个 asset（按 sha256）+ 一个 location
3. 每个 post → 一个 work（source = (danbooru, post_id)）
4. 按 sidecar 的 parent_id 连 work_edge（父 → 子）
5. 同一 parent 下的多个孩子 = siblings（无顺序）
```

> [!IMPORTANT]
> **本节曾写作「每棵树的根 → 一个 work」，2026-11-30 更正。**
>
> 原方案想让「一棵树」成为一个 work、用 `danbooru:root:{id}` 做身份。
> 但 `DanbooruTreeImporter` 从落地起就是「一个 post 一个 work」，
> 幂等键是 `(danbooru, post_id)`。恢复若改用根做身份，恢复完再导入同一棵树
> 会**再建一批 work**，库就重了 —— 所以**以实现为准**。
>
> 结果：「一棵树」不是单一实体，而是若干 work + 边；
> 查看器里的「整棵树」靠遍历 `work_edge` 得出。

**sidecar 必须包含的字段**（否则无法重建 work）：

```jsonc
{
  "site": "danbooru",
  "post_id": "12201102",
  "parent_id": "12175617",     // ★ 关系的唯一来源
  "has_children": true,        // 提示性，用于早期判断
  "sha256": "abc123…",
  "file": "abc123….jpg",       // 图片文件名；恢复时靠它在同目录找到文件
  "url": "…",
  "tags": [...],
  "fetched_at": …
}
```

**work 的稳定身份 = `(danbooru, post_id)`。**

每个 post 都有自己的 `post_id`（与 nhentai 的 `gallery_id` 一样稳定），
work 就是这个 post 本身，不需要额外锚点：

```
source_site = "danbooru"
source_post = "12201102"
```

这也是**导入时的幂等键** —— 恢复与导入必须用同一套，否则同一棵树会有两份 work。

> [!NOTE]
> 因为身份是 post 自己的 id，**不存在「根变了导致 work 变孤儿」的问题**：
> 关系变了只是边变了，work 还是那个 work。
> 早先文档担心的那种情况，在当前模型下不会发生。

**用户手动改的标题**：work 的标题在重建时会丢（它是从 tags 拼出来的、不入 sidecar）；
但每个 post 的 `post_id` 不变，所以 **tag 不会丢**（从 sidecar 恢复）。

**孤儿 post**（`parent_id` 指向一个不在本地的 post）怎么处理：

- **不报错**。那是正常的：用户可能只导入了子树的一部分；
- 它自己就是一个 work，只是没有父边；
- sidecar 里保留 `parent_id` 原值，以后导入到那个父时边会自动补上。

### 7.2 冲突裁决

| 冲突 | 裁决 |
|---|---|
| sidecar 与 DB 记录的 work 不一致 | **sidecar 赢**，修正 DB |
| sidecar 的 `files[]` 里有磁盘上不存在的文件 | 该成员标 missing；**不删 work** |
| 磁盘上有文件但 sidecar 的 `files[]` 没列 | 算「多余文件」：登记为 asset，`code = unlisted`，报给 Doctor |
| 磁盘文件 sha256 与 sidecar 不符 | 内容被替换：新 asset + 旧 asset 的 location 标 missing + 报 Doctor |
| 同一 work 的 sidecar 出现在两个目录 | 一处为真，另一处标 `duplicate` 交 Doctor；不自动删 |

> 原则：**文件系统永远优先于 DB；但文件系统内部矛盾（两份 sidecar）不自动裁决，只报告。**

### 7.3 一个目录里既有 work 又有散图

合法。`artist/` 目录下可以同时有：

- `{原文件名}.jpg` + `{work_id}.json`（单文件 work，sidecar 用 work_id 命名）
- `{work_id}/`（多文件 work 目录，内含 `.nexus.json`）

扫描时**目录自身不是 work**（[works.md](works.md) §3「目录最多映射为 collection」）。
只有「含 sidecar 的目录」或「有同名 json 的文件」才被判定为 work 的托管容器。

> **单文件 work 的 sidecar 命名**：因为文件名是原样保留的、可能撞名或被外部工具改，
> sidecar **不用图片名**，而用 `{work_id}.json`（站点 ID，稳定）。
> 恢复时通过 sidecar 内的 `files[]` 反查图片，而不是靠文件名配对。

---

## 8. 对现有文档的修订

| 文档 | 变更 |
|---|---|
| [storage.md](../storage.md) | 保持 `MANAGE_EXTERNAL_STORAGE`（与 [core-storage.md](core-storage.md) §2 一致）；补 `.nomedia` 只在库根放一个、成员只用 ID 入路径 |
| [core-storage.md](core-storage.md) | **无需变更**。`FileStorage` + 真实路径的结论继续成立（当时未采纳 SAF backend 是对的） |
| [works.md](works.md) §6、[data-model.md](data-model.md) §5 | **无需变更**。v1.2 已取消 `order`，重新回到「顺序由文件名推导」的原结论 |
| [importer.md](importer.md) | 补「导入 = 就地（original）」；「整理 = 就地→托管」是独立动作 |
| [ingest.md](ingest.md) §5 | 「不复制，移动整个 Work 文件夹」→ 补 managed 写入的 copy-first 流程 |
| [decisions.md](../decisions.md) | ADR-AND-004 **恢复有效**；ADR-AND-022 废弃；新增 ADR-AND-027（真实路径 + 全文件权限 + 只删自己写的）、ADR-AND-028（文件名原样、顺序靠文件名、取消 `order`） |

> [!NOTE]
> 把 SAF 换成真实路径后，[core-storage.md](core-storage.md) §2「不做 SAF backend」的结论
> 重新成立，`Storage` 接口**不需要改** —— 这是本次修订的最大收益。

---

## 9. 未定 / 延后

| 项 | 说明 |
|---|---|
| `.nomedia` 子树继承 | **已验证**（Android 14，对照实验）：向子树继承，只在库根放一个就够。见 §2.3 / open-questions 20 |
| 撞名回退的判定 | 已定：**比 sha256**。相同 → 幂等不写；不同 → 回退 `{原名}_{n}.{ext}`（§3.6） |
| pool 同步 | 已定：**不自动同步**，只手动刷新 |
| 更低 Android 版本的 `.nomedia` 行为 | 未测（同一套 MediaProvider 逻辑，风险低） |

---

## 10. 实现进度（2026-11-01）

已落地，纯 JVM 可单测（`core:importer/.../layout/`）：

| 文件 | 内容 | 对应章节 |
|---|---|---|
| `LibraryPath.kt` | 四个来源的路径计算（纯函数）+ 固定词常量 | §3.1–3.3 |
| `LibrarySidecar.kt` | `.nexus.json` / `{work_id}.json` 的格式与容错解析 | §4.1–4.3 |
| `LibraryWriter.kt` | copy-first 写入 + sidecar 最后写 + 撞名比 sha256 | §3.6、§5 |
| `LibraryRoot.kt` | 库根建目录、`.nomedia`、`.nexus-root.json` | §2.2–2.3、§4.3 |
| `LibraryOrganizer.kt` | 「整理」：就地 → 托管，写盘 + 迁 location + 改归属 | §6 |
| `LibraryRecovery.kt` | **恢复**：扫库根 → 读 sidecar → 重建 work/asset/location/tagging | §7.1 |
| `Ownership` + `WorkLayout` | 归属与形态拆成两维（`core:model`，schema 同步改） | §1.1 |
| `NaturalOrder.kt` | 文件名自然排序（顺序推导的唯一规则） | §4.4 |

**实现时发现并修正的两处规则：**

1. **不能复用 `Storage.move`**。它的语义是「移动」：同卷会直接 `rename`，
   源**必然消失**，`deleteSource` 对同卷无效。这与 §5 的「删源只发生在 sidecar
   落盘之后」相矛盾。所以 `LibraryWriter` 自实现复制（`{name}.part` → fsync →
   ATOMIC_MOVE），**绝不碰源**。代价是多一次完整读写，这正是 copy-first 的本意。
2. **撞名回退名用 `{原名}_{n}.{ext}`，不是 `{work_id}.{ext}`**。因为单文件 work 的
   `work_id` 是站点 post_id，不一定等于目录名，从文件系统反推不可靠；
   `{原名}_{n}` 同样确定、同样可预测，且不需要额外信息。

**重构已完成（2026-11-01）：**

`WorkLayout` 拆成 `Ownership`（original / managed）× `WorkLayout`（flat / folder），
`work` 表新增 `ownership` 列。迁移靠 `SchemaGuard` 检测结构变化 → 重建库
（会丢用户数据，但当前无真实用户）。

拆完后查出并修掉一个旧 bug：`WorkDeleter` 判断「目录里有外来文件」时
**没把自己写的 `.nexus.json` 算作自己的** —— sidecar 不是 asset、不在成员列表里，
于是托管的作品永远删不掉。已修，`WorkDeleterOwnershipTest` 钉住二维语义。

**整理流程已落地（2026-11-01）：**

`LibraryOrganizer.organize()` 串起了整条链：算路径 → `LibraryWriter` copy-first →
写 sidecar → 改 DB 归属 → 迁 location。几个刻意的取舍：

- **默认不删源**（`deleteSource = false`）。用户点「整理」是让我们纳管，
  不是让我们删他原来的东西；是否清源由 UI 单独问。
- **先写盘再改 DB**（与 `WorkDeleter` 相反，因为这里是创建）。
  中途崩溃最坏是「磁盘多一份副本、DB 还说它是 original」，重试时 sha256 命中幂等跳过。
- **部分失败不动 DB**。已写下去的文件保留，用户重试即可。
- **成员顺序自己算，不用 `works.members()` 的顺序**。SQL 那边是
  `ORDER BY role, asset_id`，而 `asset_id` 是随机 UUID —— 顺序随机。
  对 Danbooru pool 是致命的（序号前缀必须来自站点）。现改为按文件名自然排序。

**恢复已完成（2026-11-01）：**

`LibraryRecovery.recover(root)` 只需磁盘就能重建 DB：遍历库根 → 识别 sidecar →
校验 sha256 → 建 asset / location / work / external_ref / tagging。
行为要点：

- **不删任何东西**。磁盘是权威，恢复只往 DB 里补。
- **一个坏 sidecar 不中断整次恢复**。解析不了的计入 `problems`，继续下一个。
- **内容不符（sha256 对不上）的成员不入库** —— 文件被替换过，不能冒充旧 asset；
  但同目录的其他成员照常恢复。
- **没被任何 sidecar 列出的媒体文件**登记为散装 asset，并列在 `unlistedFiles` 里
  交给 Doctor —— 可能是用户手动放的，也可能是 sidecar 被删了。
- **幂等**：重跑不会新建 work（按 `site + work_id` 去重）或 asset（按 sha256）。

**UI 已完成（2026-11-01）：**

库列表右上角「存储」→ 存储管理页（`app/.../storage/`）：

| 区块 | 内容 |
|---|---|
| 库根 | 路径 + 是否已初始化（`.nomedia` 是否就位） |
| 从磁盘恢复 | 手动触发，带进度（找到 N 个 sidecar / 恢复作品 i/N），完成后弹报告 |
| 可以整理的作品 | 逐个「整理」，带写入进度 |
| 已托管 | 只读列表，带路径 |

两个动作都是**手动**：恢复会读遍全库、算所有 hash，库正常时跑它没有意义。

---

## 11. 真机验证（2026-11-01）

设备：Xiaomi 2312CRAD3C（Android 14）。按完整链路跑了一遍：

| 步骤 | 结果 |
|---|---|
| 库根初始化 | `/storage/emulated/0/Nexus` + `.nomedia` + `.nexus-root.json` ✅ |
| 目录浏览器 | 正确识别 `Download/mygallery`（3 张图片）✅ |
| **整理**：就地 → 托管 | 文件搬进 `nhentai/777777/`，sidecar 完整（含 sha256），**源文件保留** ✅ |
| **`pm clear` 清空应用数据** | sidecar 与图片仍完整存在于磁盘上 ✅ |
| **恢复**：磁盘 → DB | `恢复了 1 个作品`、`登记了 2 张图片`，无问题报告 ✅ |
| 恢复后库列表 | `库 · 1`、标题、`2 页`、来源标签均正确 ✅ |

结论：**「数据库完全丢失，仅凭磁盘 sidecar 重建」这条主路径成立。**

### 11.1 真机跑出来三个 bug（已修）

**① `SchemaGuard` 每次启动都重建库（严重）**

指纹写在 WAL 里，但 `readStoredFingerprint` 用 `OPEN_READONLY` 打开 ——
部分实现上不会回放 WAL，读到 `null` → `isStale` 判定为陈旧 → **删库重建**。
表现是用户数据每次启动都没了。

修法两处：
- 读指纹改 `OPEN_READWRITE`（不是写操作，只是会触发 WAL 恢复）；
- 写指纹改用 `SchemaGuard.stampViaDriver(driver)`，与业务查询共用
  **同一个已打开的 driver**，避免两个 WAL 连接互相看不见对方写入。

验证：修复后连续两次启动 stamp 同一指纹，库不再重建。

> [!CAUTION]
> 这类“静默吞掉失败”的代码（`runCatching { ... }.getOrNull()`）在
> **数据安全路径**上非常危险：失败被当成“没有数据”，然后被当作“该重建”的理由。
> 以后碰 `SchemaGuard` / `PresetDatabase` 这类代码时，错误必须能观测到。

**② 界面直接显示 Markdown 星号**

`"**不会删除任何文件。**"` —— Compose 的 `Text` 不渲染 Markdown。
已在 `StorageScreen` 里删掉星号。
（这是通用规则：字符串一律按字面量写，不混入 Markdown。）

**③ 种子数据反复消失**

不是独立 bug，是 ① 的表现。修 ① 后自然消失。

### 11.2 遗留技术债

Schema 变更（本次加了 `ownership` 列）会触发 `SchemaGuard` 重建库。
当前无真实用户，可接受；但 **首次 Release 前必须换成 `.sqm` 迁移**，
否则真实用户升级会丢库。见 [schema-migration.md](schema-migration.md)。

**未实现（下一步）：**

- Doctor 的**修复**动作（目前只报告，不修）；
- `.nomedia` 在 Android 11–13 上的行为（已在 14 上验证，低版未测）。

---

## 12. 后续四项增量（2026-11-01）

真机验证完成后，一次性做了四件事：

### 12.1 Schema 迁移（`.sqm`）

**这是最重要的一项。** 以前 schema 一改就重建库，用户数据全丢。

改动：

- 建表的唯一权威改为 `core/sqlite/.../sqlite/1.sqm`；`.sq` 只放查询；
- `deriveSchemaFromMigrations = true` —— SQLDelight 会从空库顺序应用迁移，
  推出「当前 schema」，再用它解析 `.sq` 里的查询；
- `SchemaGuard` 从「算结构指纹”改为**只看 `user_version`**：
  只有**降级安装**（库比代码新）才重建，其余交给 `.sqm`。

> [!IMPORTANT]
> `.sqm` 必须放在 **sqldelight 源的根目录**，不能建 `migrations/` 子目录。
> 放子目录会让生成的表类型跑到 `...sqlite.migrations` 包里，`.sq` 解析不到（踩过）。

### 12.2 批量整理

`StorageViewModel.organizeAll()`：逐个跑，**不并行** —— 写盘本来就受 I/O 限制，
并行只会打爆 FUSE，而且中途失败时用户更容易看懂“卡在哪一个”。
单个失败不中断后续，最后给「成功 N / 失败 M」汇总。

### 12.3 Doctor 页面

`DoctorChecker` + `core/sqlite/.../Doctor.sq`。七项检查：

| 检查 | 严重级别 |
|---|---|
| 孤儿图片（无 location） | 提示 |
| 文件不见了（missing location） | 提示 |
| 缺少主路径 | **阻塞** |
| 悬空标签（目标不存在） | **阻塞** |
| 空作品（无成员） | 提示 |
| 自己当父作品（环） | **阻塞** |
| 重复路径 | **阻塞** |

**只报告，不修复**（audit-doctor.md §3）。单项检查抛异常时记成「检查失败」并继续其他项。

### 12.4 `.nomedia` 子树继承 —— 已验证

对照实验（Android 14）：

```
/sdcard/Download/nexuscontrol/control.jpg   无 .nomedia  → 已索引（Row 33568）
/sdcard/Nexus/nhentai/111111/a.jpg          祖父有 .nomedia → 未索引
```

**结论：只在库根放一个就够了。** open-questions 20 关闭。

### 12.5 四项的真机验证结果

| 验证项 | 结果 |
|---|---|
| 迁移：旧 v1 库启动 | 首次报 `table meta already exists`（见下），加 DROP 后正常启动、无崩溃 |
| Doctor：干净库 | `✓ 没有发现问题（0 张图片，0 个位置）` |
| Doctor：注入坏数据 | `发现 2 类问题 / · 孤儿图片：1 / · 悬空标签：1`，能报出具体类型与数量 |
| 批量整理：2 个 original work | `已整理 2 个作品。`，磁盘上出现 `nhentai/800001/` 与 `nhentai/800002/`，各含 `.nexus.json` + 图片，**源文件保留** |

> [!WARNING]
> **迁移在真机上踩到一个构建期发现不了的 bug**：
> `1.sqm` 既是「v1→v2 的迁移」又是「v2 的完整建立」，对**已有 v1 库**
> 会重复建表（`table meta already exists`）。修法是在 `1.sqm` 开头
> `DROP TABLE IF EXISTS` 全部表 —— 对全新库是 no-op，对遗留库则清空重建。
> 这只在**已有库**上才会触发，`verifyMigrations` 只从空库验证，所以查不出来。
> 后续的 `2.sqm`、`3.sqm` … 都是真增量，不会有这个问题。
| 作者合并后的展示归并 | 磁盘不搬，展示层按 `aliased_to` 归并（§4.6）；归并 UI 细节未定 |
| 分桶 | 预留，暂不做（§3.5） |
| 用户数据（手动 tag / collection）导出 | 见 open-questions 13 |
