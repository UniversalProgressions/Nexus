# 多来源画廊与来源内资产身份（e-hentai / nhentai）

> 状态：v1 · 2026-12-28 · **主体已实现；Phase 1 已升级布局与 sidecar v3**。
> **2026-12-29 后续：** 作为后续作者补充采集的基础，新的
> [artist-supplement.md](artist-supplement.md) 将 gallery 升级为两层 UUID 分桶，并统一
> 来源 schema、sidecar v3 和数据库重设。本页记录已实现的一层布局与多来源基础；
> 运行时已切到两层 gallery 与 sidecar v3；旧 schema 清理、真实库副本 dry-run 与空库重建验证已完成，
> 涉及未来布局/模型的冲突以新页为准。
> 施工进展（2026-12-28）：**第 1–5、7 步已完成；第 6 步 torrent 已取消**（2027-01-01）。3.sqm 已落地并真机迁移成功——
> `asset.file_source_site` + `(file_source_site, content_hash)` 唯一、
> `work_source`/`work_source_tag` 建表并回填、`work_asset.position` 及唯一索引、
> `/Nexus/gallery/<workId>/` 与旧 nhentai 迁移、sidecar v2 读写均已完成。
> 第 2 步已完成：来源查找改走 `work_source`；nhentai 导入把原始标签写入
> `work_source_tag`；`WorkSourceMetadataService` 支持给已有 Work 追加另一来源的
> metadata/tags（冲突拒绝、幂等、不移动文件）；旧 nhentai Import 标签已回填
> `work_source_tag`。UI 多来源入口留在后续 UI 收尾；
> 第 3 步已完成：nhentai v2 `pages` 已进入领域模型；直接下载器把页面下载到
> `.nexus-staging/`，成功后经 GalleryImporter/Organizer 提交到统一 gallery，失败清理
> staging；导入首页有「nhentai 直接下载」入口。
> 第 4 步已完成：新增 `core:ehentai`（URL 解析、gallery HTML 解析、namespace 标签、
> 全部分页页列表、cookie 客户端、加密 cookie 存储），并映射到
> `WorkSourceMetadataService` 的 source/tag 输入。
> 第 5 步已完成：单页 `#img` 显示图直链下载（`fullimg` 原图需登录，留作后续）、
> `.nexus-staging` → EhentaiGalleryImporter → Organizer 的共享 gallery 流程、
> file_source_site=e-hentai 的来源内资产身份；exhentai 复用 e-hentai/gallery/gid；
> 下载页有 Cookies 设置对话框（加密保存）。
> 第 6 步 torrent 已取消（2027-01-01）：仓库没有现有 BT sidecar/引擎（仅设计文档），
> 用户权衡 torrent 文件的修改/迁移限制与投入产出比后决定不纳入 Nexus，改由独立工具
> 手动下载/解压后导入。
> 第 7 步已完成：多来源筛选/徽标/详情、WorkMetadataSheet 多来源显示；查看器元数据
> 浮层新增添加来源入口，可粘贴 nhentai/e-hentai URL 调 WorkSourceMetadataService attach，
> 冲突/失败提示并刷新详情；手动标签不被覆盖。
> 完整进展见 [../todo.md](../todo.md)。
> 相关：[data-model.md](data-model.md) · [storage-layout.md](storage-layout.md) ·
> [nhentai.md](nhentai.md) · [decisions.md](../decisions.md)（ADR-AND-038）

## 0. 结论速览

- e-hentai 和 nhentai **都支持**，不是二选一。
- 一个逻辑作品（Work）只占**一个物理目录**；该目录不再属于单一来源。
- e-hentai / nhentai 共用来源中立的 `/Nexus/gallery/<workId>/`；Danbooru 仍使用
  `/Nexus/danbooru/<sha 分桶>/`，两者不混目录。
- 一个 Work 可挂**多条来源元数据记录** `work_source`；e-hentai 与 nhentai
  可以分别提供元数据，不需要“升级/迁移成另一个来源”。
- **不做 edition / upgrade 模型**：图片仍只保留实际下载的那一套；追加另一来源只追加
  元数据，不移动、不替换现有文件。
- 自动去重**只限同一来源内部**。跨来源不比较 SHA-256/MD5/感知哈希/标题/作者，
  不自动关联；把两个来源挂到同一个 Work 是用户明确操作。
- 为实现来源内资产身份，`asset` 的唯一键从全局 `content_hash` 改为
  `(file_source_site, content_hash)`。
- 成员顺序改由 `work_asset.position` 显式保存，不再依赖文件名自然排序。

## 1. 为什么这样分

### 1.1 e-hentai / nhentai

- e-hentai 内容广、更新及时，能拿到高清图，也允许通过种子文件下载 gallery；
- nhentai 的标签体系接近 Danbooru，且部分在 e-hentai 下架的作品仍可找到；
- 但 nhentai 只有本子、图片通常经过压缩，更新也比 e-hentai 慢。
- 因此：**e-hentai 适合作为图像来源，nhentai 适合作为元数据/标签来源；nhentai
  直接下载本子也可以支持；两者互补，不互斥。**

### 1.2 不再按来源分物理目录

旧布局 `nhentai/<galleryId>/` 在只存在 nhentai 时没问题；一旦同一 Works 又有了
e-hentai 元数据，文件在 `nhentai` 目录就产生“目录来源 vs 元数据来源”的歧义。
所以来源不再写进目录名：两者统一用来源中立的 gallery 目录。

## 2. 概念模型

```text
Work（物理作品）
  id、title、layout、folderPath、sidecarPath、...
   │
   ├─ WorkAsset 1..N ── Asset 1..N ── AssetLocation 1..N
   │     (role, position)                 (路径/缺失/位置类型)
   │
   ├─ WorkSource 0..N（来源元数据记录）
   │     └─ WorkSourceTag 0..N（引用 tag 词表）
   │
   └─ WorkEdge（已有 DAG，不变）
```

- **Work**：实际存在的那一件作品，独占一个目录/一套成员，是删除与恢复的单位；
- **WorkSource**：这个 Work 在一处站点的身份（站点、kind、站点内 ID、URL、原始元数据）；
- **WorkSourceTag**：某个 WorkSource 带来的来源标签（保留原始名字/分类）；
- **Asset.file_source_site**：实际图像文件来自哪个来源的文件命名空间；
- **Tagging**：仍然只表示用于搜索/展示的有效标签断言（manual / import / ai）；
- **ExternalRef**：仍然是 asset 级别的页面级来源记录；不承担 Work 级多来源职责。

同一 Work 有 e-hentai 和 nhentai 两条 `work_source` 是正常状态；不是两个 Work。

## 3. 目标目录布局

```text
/Nexus/
├─ danbooru/<sha[0:2]>/<sha[2:4]>/<sha>.<ext>     ← 保持不变
│                     /<sha>.json
├─ gallery/<workId>/                               ← e-hentai 与 nhentai 共用
│     0001.jpg
│     0002.jpg
│     ...
│     .nexus.json                                  ← files + sources[]
├─ favorites/                                      ← 不变（文本）
└─ backups/                                        ← 不变
```

- e-hentai、nhentai **不再新建**各自来源的根目录；两者新导入都落 `/Nexus/gallery/`。
- 目录名用 Work 的稳定内部 UUID。它不依赖 nhentai gallery id、e-hentai gid/token，
  因为同一 Work 可能先有其中一个 ID，之后再知道另一个。
- 一个目录只能属于一个 Work；`WorkLayout.Folder` 删除时整目录删除的规则保持不变。
- 以后真的拿到另一个来源的文件集，不在同一目录混放两套文件；这次不做自动升级。
  若需要替换，只作为未来独立的“替换当前文件集”操作，另行设计。
- 现有 6 个 nhentai Work 的 `/Nexus/nhentai/...` 目录迁移到 `/Nexus/gallery/<workId>/`
  （迁移步骤见 §7）。

## 4. 目标数据库表（SQLite / SQLDelight 施工草案）

> 这是冻结构思，不是已经实施的 schema。迁移时用一个新的 `.sqm` 加表/重建索引；
> 具体编号与 SQL 在施工时按 SQLDelight 规则确定。

### 4.1 `work`（目标形态）

```sql
work(
    id BLOB PRIMARY KEY,
    title TEXT NOT NULL,
    work_kind TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    layout TEXT NOT NULL DEFAULT 'flat',
    folder_path TEXT,
    sidecar_path TEXT
);
```

- `source_site` / `source_post` 不再作为 Work 的字段被业务读取；施工过渡期可暂时
  保留旧列，全部查询切到 `work_source` 后再移除；
- `ownership` 之前已退役，仍按 ADR-AND-036 作为历史兼容列，不参与逻辑。

### 4.2 新增 `work_source`

```sql
CREATE TABLE work_source (
    id          BLOB NOT NULL PRIMARY KEY,
    work_id     BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
    site        TEXT NOT NULL,       -- danbooru / nhentai / e-hentai
    source_kind TEXT NOT NULL,       -- post / pool / gallery
    source_id   TEXT NOT NULL,       -- 站点内稳定 ID（post id / gallery id / gid）
    url         TEXT,
    metadata_json TEXT,              -- 原始元数据快照
    fetched_at  INTEGER,
    created_at  INTEGER NOT NULL
) WITHOUT ROWID;

CREATE UNIQUE INDEX work_source_identity
    ON work_source(site, source_kind, source_id);
CREATE INDEX work_source_work ON work_source(work_id);
```

- `(site, source_kind, source_id)` 全局唯一：同一远程对象只能挂到一个 Work；
- `source_kind` 必要：post id、pool id、gallery id 不能混为同一命名空间；
- e-hentai：`source_id = gid`，token 放 `url` / `metadata_json`；
- 暂无 `is_primary` / `role` 列。来源标签与文件来源用 `work_source_tag` 与
  `asset.file_source_site` 表达；UI 可显示多个来源徽标。
- 一条 WorkSource 的标签/其他 payload 以这一行的 `id` 为归属。

### 4.3 新增 `work_source_tag`

```sql
CREATE TABLE work_source_tag (
    work_source_id BLOB NOT NULL REFERENCES work_source(id) ON DELETE CASCADE,
    tag_id         BLOB NOT NULL REFERENCES tag(id) ON DELETE CASCADE,
    raw_name       TEXT NOT NULL,
    raw_category   TEXT,
    PRIMARY KEY (work_source_id, tag_id)
) WITHOUT ROWID;
CREATE INDEX work_source_tag_tag ON work_source_tag(tag_id);
```

- 每个来源的原始标签都保留，不互相覆盖；
- `raw_name/raw_category` 是来源形态，`tag_id` 是适配器映射后的统一词表；
- `tagging` 仍是有效/可搜索标签（manual 优先；来源同步不能覆盖手工修改）。
  默认库搜索按**所有有效来源标签的并集**；同时保留来源信息供筛选/展示。
- e-hentai 的 `female/male/mixed/other`、language、reclass 等 namespace 与
  Danbooru 不一一对应；映射属于适配器层，不能直接硬塞成 Danbooru 标签。
  nhentai 的 parody/character/artist/language 等也按同一规则做类别映射。

### 4.4 `asset` 加入 `file_source_site`

```sql
CREATE TABLE asset (
    id              BLOB NOT NULL PRIMARY KEY,
    file_source_site TEXT NOT NULL DEFAULT 'unknown', -- danbooru / nhentai / e-hentai / local / unknown
    content_hash    BLOB NOT NULL,
    indexed_at      INTEGER NOT NULL,
    forgotten_at    INTEGER,
    byte_size       INTEGER NOT NULL DEFAULT 0,
    media_kind      TEXT NOT NULL DEFAULT 'image',
    md5             TEXT
) WITHOUT ROWID;

CREATE UNIQUE INDEX asset_source_hash
    ON asset(file_source_site, content_hash);
-- 旧的 UNIQUE asset(content_hash) 必须删除
```

- `file_source_site` 表示**文件字节实际来自哪里**，不是元数据的来源；
- 唯一键含来源：同一来源只保留一个相同内容 Asset，跨来源相同 hash 也是两条独立
  Asset（以及各自文件/location）；
- 所有 `findByHash` 必须变成 `findByHash(fileSourceSite, hash)`；
- `external_ref` 保持原样（asset 级页面来源）；来源内去重也仍受其
  `(site, post, page)` 唯一约束；
- 内部 `file_source_site` 取 `unknown` / `local` 的来源互不参与站点去重。

### 4.5 `work_asset` 增加显式页序

```sql
work_asset(
    work_id  BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
    asset_id BLOB NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
    role     TEXT NOT NULL DEFAULT 'page',
    position INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (work_id, asset_id, role)
);
CREATE UNIQUE INDEX work_asset_order
    ON work_asset(work_id, role, position);
```

- 成员顺序不再依赖文件名自然序；
- 迁移时按现有 `(work_id, role)` 的文件名自然排序回填 `position`（0-based 或
  1-based 由实现统一；文档不约定起点，只约定稳定唯一）。

## 5. 去重与关联规则

### 5.1 可以自动做

1. 同一来源、同一对象（相同 `site + source_kind + source_id`）→ 同一条 `work_source`
   /同一个 Work；
2. 同一 `file_source_site` 内相同 content hash → 复用 Asset（唯一键
   `(file_source_site, content_hash)`）；
3. Danbooru 内部保留现有 post/MD5 去重规则；e-hentai / nhentai 只有在各自 API
   或源内文件明确提供可靠哈希时，才在各自来源内部使用；没有就只做 gallery/post
   身份级去重。

### 5.2 禁止自动做

- 不跨来源比较 SHA-256、MD5、感知哈希、缩略图、标题、作者、页数；
- 不因为 e-hentai 图片和 Danbooru 图片相同就复用 `Asset`；
- 不自动把 e-hentai 的元数据挂到 nhentai Work，反之亦然；
- 跨来源合并成同一个 Work 必须由用户显式选择（例如在 Work 上“添加来源”）。

## 6. 导入/使用流程（目标）

- **e-hentai 图像导入**：直接下载页图片或 torrent 解出的目录 → 建 Work（或复用已有
  同来源 Work）+ `work_source(e-hentai, gallery, gid)` + 资产/页序；元数据先来自
  e-hentai 自身。
- **nhentai 直接下载**：同样支持，文件落到 `/Nexus/gallery/<workId>/`，
  `work_source(nhentai, gallery, id)`。nhentai 元数据/标签可直接用。
- **后续关联另一来源元数据**：例如 nhentai 下载的本子后来在 e-hentai 出现对应
  gallery → 用户给同一 Work 加一条 `work_source(e-hentai, ...)`。不移动文件、
  不替换文件、不做 edition。
- **手动解压 e-hentai → 用 nhentai 元数据导入**：同一个 Work 同时挂两条
  `work_source`；文件来源字段仍是实际文件所在来源。
- **只有本地的解压目录**：先以本地/无来源建立 Work 和资产；以后找到任何站点来源时
  通过显式操作追加元数据。
- 现有 Danbooru 下载/收藏流程不变；Danbooru 仍用原目录与 MD5 逻辑。

## 7. 迁移步骤（施工时按顺序）

1. 新 schema 迁移文件（`.sqm`）：加 `work_source`、`work_source_tag`、`asset.file_source_site`、
   `work_asset.position`；先保留旧列，允许回退。
2. 回填 `work_source`：现有 `work.source_site/source_post` 各生成一条记录
   （Danbooru→`post`，nhentai→`gallery`）。
3. 回填 `asset.file_source_site`：按 managed location 的顶层目录/来源判断
   （danbooru / nhentai）；有歧义或手动扫描资产用 `unknown`。
   若发现一个旧 asset 同时被不同来源 Work 引用，按来源拆成多个 Asset，重新挂
   `asset_location`/`work_asset`/`external_ref`，再切到新唯一索引。
4. 重建 index：移除 `asset_hash`，建立 `asset_source_hash`；改所有 `findByHash` 调用。
5. 回填 `work_asset.position`：按原排序规则一次性写入。
6. 迁移现有 nhentai 目录：`/Nexus/nhentai/...` 搬到 `/Nexus/gallery/<workId>/`；
   更新 `work.folder_path/sidecar_path` 与 `asset_location.path`，把 sidecar 改成
   `sources[]` 形态并保证 WorkSource 与磁盘互相可重建。
7. 代码切换：
   - Work 模型/仓库不再以 `source` 单值做来源断言；
   - 库来源筛选、统计、详情、source badges 从 `work_source` 聚合；
   - importers/scanner/recovery/organizer/WorkDeleter 使用新路径与新身份规则；
   - 最后才考虑移除旧 `work.source_*` 列与旧 `work.ownership` 列。

任何涉及“拆分旧 asset / 搬目录”的迁移都必须先做 dry-run、备份及可回退方案。

## 8. 受影响模块（施工清单）

- 模型/数据库：`Work`、`WorkSource`、`WorkSourceTag`、`Asset.file_source_site`、
  `WorkAsset.position`、相关 SQLDelight 查询/迁移；
- 目录：`LibraryPath` 新增来源中立的 Gallery 路径；Danbooru 路径不变；
- 导入：`GalleryImporter`、`DanbooruTreeImporter` / `DanbooruPostImporter`、
  `LibraryWriter`、`DanbooruLibraryWriter`、`LibraryOrganizer`、`LibraryRecovery`、
  `LibraryScanner` 及以后 e-hentai/nhentai 下载器；
- 删除/校验：`WorkDeleter`（目录独占语义保持）、Doctor、归档；
- UI：来源筛选改为按 `work_source`（多来源卡片显示多个站点）、Work 详情来源区、
  import/sidecar 展示；
- 测试：来源内去重、跨来源不合并、多来源同一 Work、目录迁移、恢复与页序。

## 9. 不在本轮实现范围

- 实际的 e-hentai 下载器、torrent 流程、nhentai 直接下载器；
- 跨来源自动匹配、感知哈希或任何跨来源图像比较；
- edition/upgrade/回退/高清替换；
- e-hentai 标签到 Danbooru 词表的完整映射表（由适配器阶段定义）。

先冻结这份设计，作为施工前备份点。
