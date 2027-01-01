# Work / Pool / Asset

> 状态：2027-01-01 · **设计已确认，实施起点**。
> 相关：[data-model.md](data-model.md)、[multi-source-gallery.md](multi-source-gallery.md)、
> [tagging.md](tagging.md)、[storage-layout.md](storage-layout.md)。
>
> 本文是 Work / Pool 重构的施工规格。实现中发现字段或约束不够用时，先改本文和测试夹具，
> 再改代码；不要用临时的 UI 行为替代这里的数据规则。

## 1. 目标和边界

把原来同时承担“本子”和“单图帖子”两种语义的 `Work` 拆成三种对象：

```text
Asset = 媒体内容 + 位置
Work  = 可选地附着在 Asset 上的单图作品
Pool  = 有序引用 Asset 的集合
```

**不统一成“一张图 = 一个 Work”**：

- nhentai / e-hentai / exhentai 本子始终是 Gallery Pool，页面默认不是 Work；
- Danbooru post 是单图 Work；
- 单页 Pixiv illust 是 Work；
- 多页 Pixiv illust 是 Pool，页面默认是裸 Asset，按需创建 Work；
- 本地文件默认是 Asset，只有用户标注、显式创建或需要建立关系时才创建 Work；
- 用户自建 Pool 只是数据库中的有序集合，不拥有媒体文件。

本规格覆盖数据模型、sidecar、用户数据备份、搜索边界和迁移；AI 批量标注、训练导出、最终 UI
布局在后续阶段实现，但不得违反这里的持久化边界。

## 2. 不可违反的约束

1. **来源域之间不去重**：Asset 身份仍是 `(file_source_site, content_hash)`；`local` 是独立
   来源域。同一内容存在于 Danbooru 和 local 时，是两个 Asset，不合并，也不合并其 Work。
2. **local 内只按哈希去重**：只检查 `Nexus/local`；local 已有同内容时复用，不复制、不移动。
3. **一张 Asset 最多一个 Work**；一个 Work 只对应一张 Asset。Pool 成员只引用 Asset，不保存
   `work_id`。
4. **Pool 与 Work 独立**：Pool 成员关系不表示 parent/child；父子关系是 Work 关系，siblings
   由共同 parent 推导，不单独存 sibling 边。
5. **来源层只读，用户层独立**：
   - 来源 Pool 的来源身份、标题/metadata、来源标签、来源 artists、来源成员及顺序只能由
     来源刷新/同步更新；
   - 用户可以在来源 Pool 上添加独立的用户标签、注释和显示标题覆盖，但不得修改来源层；
   - 用户 Pool 的标题、有序成员、标签、注释完全可编辑；
   - 用户 Pool 和本地多图 Pool 不写 Pool sidecar。
6. **用户可变数据统一为数据库 + 备份 JSON**：来源 Work/Pool 的用户标签、注释、Work 用户
   artists、用户 Work parent/child 边、用户 Pool 及成员顺序都只存数据库并备份；不进入来源
   sidecar。
7. **旧来源 sidecar 只做迁移输入**：新写入只产生 `.nexus-pool.json` 和
   `<完整图片文件名>.nexus-work.json`。
8. **自动创建严格受限**：
   - 本地多文件导入默认不创建 Pool，也不创建 Work（全部裸 Asset）；
   - 用户 Pool、页面 Work、用户标注均需用户显式操作或确认；
   - 本子页面默认不批量逐页打标。

## 3. 实体

### 3.1 Asset

| 字段 | 说明 |
|---|---|
| `id` | 内部 UUIDv4 |
| `file_source_site` | 来源域：`danbooru` / `pixiv` / `nhentai` / `e-hentai` / `local` 等 |
| `content_hash` | SHA-256 字节 |
| `media_kind` / `byte_size` / `md5` | 现有媒体信息 |

唯一身份是 `(file_source_site, content_hash)`。一个 Asset 可以有多个 `AssetLocation`；新写的
Work sidecar 跟随 primary location，其他位置只是同一 Asset 的别名，不各写一份 sidecar。

裸 Asset 没有自己的标签。它可以被 Pool 引用；只有创建 Work 后才能有 Work 级标签、注释和
parent/child 关系。

### 3.2 Work

Work 是单图作品，0..1 附着在 Asset 上：

```text
Asset ──0..1── Work
```

Work 可以：

- 有自己的来源记录（Danbooru post、单页 Pixiv 等）；
- 有来源层和用户层；
- 作为多个 Pool 的成员 Asset 的 Work 被看到（通过 Asset）；
- 参与 `work_edge`（parent/child）；siblings 由共同 parent 推导。

Work 没有“多个成员 Asset”的能力。旧多 Asset Work 在迁移时转成 Pool。

### 3.3 Pool

Pool 是 `Asset` 的有序集合：

```text
Pool ──ordered──< Asset
```

Pool 没有媒体所有权。`PoolMember(pool, position, asset)`；同一 Asset 在同一个 Pool 中最多
出现一次。Pool 的来源 metadata、来源标签、来源 artists 在来源层；用户标签、注释、显示标题在
用户层。

## 4. Pool 分类

`kind` 和 `authority` 是两个维度，不能混用：

| authority | kind | 含义 | sidecar |
|---|---|---|---|
| `source` | `gallery` | nhentai / e-hentai / exhentai 本子 | `.nexus-pool.json` 与图片同目录 |
| `source` | `pixiv_illust` | 多页 Pixiv illust | `.nexus-pool.json` 与图片同目录 |
| `source` | `danbooru_pool` | Danbooru pool | `danbooru/pools/<pool_id>/.nexus-pool.json`，目录只放 sidecar |
| `user` | `local_collection` | 本地多图用户 Pool | 无 |
| `user` | `custom_collection` | 用户从已有 Asset 创建的逻辑集合 | 无 |

来源型 Pool 永远保留 `authority = source`，即使有用户层。用户给来源 Pool 加标签不会把它变成
用户 Pool。用户想重排、增删成员时，创建自己的 Pool 引用同一批 Asset；“加入全部成员”只复制
Asset 引用，不嵌套来源 Pool，也不会自动跟随来源 Pool 后续刷新。

## 5. 来源层和用户层

### 5.1 来源型对象

来源 Work / Pool 都有两个逻辑层：

```text
来源层：只读，来自来源 sidecar / API，可被来源刷新替换
用户层：可编辑，数据库 + 备份 JSON
```

来源层包含来源身份、来源 metadata、来源标签、来源 artists、来源成员/顺序。用户层包含用户
标签、注释、显示标题覆盖、Work 用户 artists、用户 Work 关系。

来源 Work 的用户标签、备注、显示标题和手动 Work artists 都是用户层。来源 Pool 的用户标签、
注释、显示标题覆盖和**该 Pool 自己的用户 artists 补充**也都是用户层；Pool 不聚合成员的
artists，用户对来源 Pool 加的 artist 只属于 Pool 用户层。

删除来源型 Pool 时，其用户层标签和注释随 Pool 一起删除；成员 Asset、Work 和 Work sidecar
不因此删除。

### 5.2 用户 Pool

用户 Pool 的标题、标签、注释、成员和顺序只存在于数据库 + 备份 JSON。删除用户 Pool 只删除
数据库中的 Pool 和成员引用，不删除 Asset / Work / 文件。

本地多图 Pool 加入来源型 Asset：

```text
local 已有同 hash Asset → 复用该 local Asset
local 没有同 hash       → 复制来源文件到 local hash store
                          → 新建 local 域 Asset
                          → 来源 Asset / Work 不动
                          → 本地副本从裸 Asset 开始，不继承来源 Work
```

自定义用户 Pool 添加成员只引用已有 Asset，不复制文件。

## 6. 标签和搜索

继续复用 canonical `tag` 和 `tagging`；新增 `target_kind = pool`。`source = import` 表示
来源断言，`source = manual` 表示用户断言；两者可以是同一 canonical tag，但不是同一条
`tagging` 记录。来源标签不能被用户标签覆盖。

两个搜索域互不混合：

- **Work 搜索**：只查 Work 标签，返回 Work；来源 Work 与用户 Work 都可命中；Work 结果可直接
  作为训练候选。
- **Pool 搜索**：若命中 Pool 的来源标签、来源 metadata、用户标签或用户注释，只返回 Pool。
  Pool 用户层参与搜索；不会自动下发到成员 Work。

Pool 标签或 Work 标签都不跨域聚合。Pool 自身不是训练样本。

第三个界面是 **Asset 展示/管理页**，不是标签搜索域：展示 Asset 总数、无 Work Asset 数、未归属
Asset 数（无 Work 且不属于任何 Pool），支持提升为 Work、加入/移出用户 Pool、删除 Asset
等管理动作。裸 Asset 不进入 Work/Pool 搜索结果，只可能在所属 Pool 详情和 Asset 管理页看到。

## 7. 本地存储

来源型目录继续遵循来源布局。本地媒体使用独立的两级哈希目录：

```text
Nexus/local/<sha256[0:2]>/<sha256[2:4]>/<sha256>.<ext>
```

有 Work 时，Work sidecar 在图片旁边：

```text
Nexus/local/<sha256[0:2]>/<sha256[2:4]>/<sha256>.<ext>.nexus-work.json
```

本地多图 Pool 没有自己的目录，也没有 Pool sidecar。本地文件默认彼此独立，不按目录或导入批次
推导 Pool / parent-child / sibling。

本地多文件导入默认只放 Asset，不自动创建 Pool，也不自动创建 Work。用户可在导入时或导入后
创建本地用户 Pool。要建立 parent/child，必须先为端点创建 Work，再写 `work_edge`；siblings
由共同 parent 推导。

本地导入流程不使用全库哈希去重；只在 `Nexus/local` 内按 SHA-256 复用已有内容。库外文件
命中 local 已有内容时只引用本地 Asset，不移动/删除库外文件。无来源本地文件在 local 没有同
hash 时移动进 local；来源型文件加入本地多图 Pool 且 local 没有同 hash 时复制成新的 local
Asset（见 5.2）。

## 8. Sidecar v4

### 8.1 通用规则

- `schema = 4`；
- 顶层 `type = "work" | "pool"`，用于打开后的结构校验；
- 文件后缀先决定类型，扫描不靠打开 JSON 判断；
- 来源 sidecar 只保存来源事实和结构，不保存用户标签、用户注释、用户 artists、用户边；
- 不保存 canonical 标签映射；canonical 映射由数据库/恢复流程计算；
- 旧 `.nexus.json` 和 Danbooru `<image>.json` 仅迁移读取。

### 8.2 Work sidecar

文件名：`<完整图片文件名>.nexus-work.json`，与 Work 的主图片位置同目录。

```json
{
  "schema": 4,
  "type": "work",
  "work": {
    "id": "work-uuid",
    "title": "来源/默认标题",
    "created_at": 1780000000000
  },
  "asset": {
    "file_source_site": "danbooru",
    "sha256": "abcdef...",
    "name": "abcdef....jpg"
  },
  "sources": [
    {
      "site": "danbooru",
      "source_kind": "post",
      "source_id": "12345",
      "url": "https://danbooru.donmai.us/posts/12345",
      "fetched_at": 1780000000000,
      "metadata": { "payload_schema": "danbooru.post.v1" },
      "tags": [
        { "raw_name": "fox_ears", "raw_category": "general" }
      ]
    }
  ],
  "artists": [
    { "artist_id": 148975, "origin": "danbooru_tag" }
  ],
  "source_parents": [
    { "site": "danbooru", "source_kind": "post", "source_id": "12344" }
  ]
}
```

字段约束：

- `work.id` 是 Work 的稳定 UUID；迁移时有旧内部 ID 就保留；
- `work.title` 是来源/默认标题，不保证覆盖用户 `display_title`；
- `asset` 是 Asset 身份；`name` 只作文件定位提示，不作为身份；
- `sources[]` 沿用 [GallerySidecarV3.kt](../../core/importer/src/main/kotlin/io/github/universalprogressions/nexus/importer/layout/GallerySidecarV3.kt)
  的来源结构；
- `artists[]` 只保存来源派生的 artists；`origin = manual` 的用户 artists 在用户数据备份；
- `source_parents[]` 保存 Danbooru `parent_id` 等**来源**父子引用，由恢复流程解析成 Work
  parent/child；用户的 parent/child 边只在用户备份；
- 空来源 Work（本地单图 Work）可以没有 `sources` / `artists` / `source_parents`，但仍有
  `work` 和 `asset`。

非来源 Work 的 Work sidecar 不表示“用户数据备份”；它的存在只保证 Work 身份、单图结构和
来源来源信息可恢复。用户标签/注释等仍需恢复用户数据备份。

### 8.3 Pool sidecar

文件名：`.nexus-pool.json`。

- gallery / pixiv_illust：与 Pool 图片同目录；
- Danbooru pool：`Nexus/danbooru/pools/<pool_id>/.nexus-pool.json`，目录不包含图片。

```json
{
  "schema": 4,
  "type": "pool",
  "authority": "source",
  "pool": {
    "id": "pool-uuid",
    "kind": "pixiv_illust",
    "title": "来源标题",
    "created_at": 1780000000000
  },
  "sources": [
    {
      "site": "pixiv",
      "source_kind": "illust",
      "source_id": "115093123",
      "url": "https://www.pixiv.net/artworks/115093123",
      "fetched_at": 1780000000000,
      "metadata": { "payload_schema": "pixiv.illust.v1" },
      "tags": [
        { "raw_name": "狐耳", "raw_category": null }
      ]
    }
  ],
  "artists": [
    { "artist_id": 148975, "origin": "pixiv_user_id" }
  ],
  "members": [
    {
      "file_source_site": "pixiv",
      "sha256": "aaaa...",
      "name": "115093123_p0.jpg"
    }
  ]
}
```

字段约束：

- `members[]` 的数组顺序就是 Pool 顺序；
- 成员只引用 Asset，没有 `work_id`；页面是否拥有 Work 由 Asset 的 0..1 Work 关系决定；
- 成员身份是 `(file_source_site, sha256)`，`name` 只是定位提示；
- `artists[]` 是来源 Pool artists；Danbooru Pool 不继承/关联成员 artists；
- Pool sidecar 不写 `user_tags` / 用户注释 / 用户标题覆盖；
- 用户 Pool 和本地多图 Pool 永不写此文件。

## 9. 用户数据备份 v1

文件名建议：`Nexus/backups/user-data-<UTC时间>.json`。格式标识固定为 `nexus-user-data`，
schema 1，UTF-8，支持原子写入和恢复前完整解析。

```json
{
  "format": "nexus-user-data",
  "schema": 1,
  "exported_at": 1780000000000,
  "works": [
    {
      "id": "work-uuid",
      "user_tags": [
        { "name": "待临摹", "category": "general" }
      ],
      "note": "用户注释",
      "display_title": null,
      "user_artists": [
        { "artist_id": 148975, "confirmed": true }
      ]
    }
  ],
  "source_pools": [
    {
      "id": "source-pool-uuid",
      "user_tags": [],
      "note": "用户注释",
      "display_title": null,
      "user_artists": []
    }
  ],
  "user_pools": [
    {
      "id": "user-pool-uuid",
      "kind": "local_collection",
      "title": "本地合集",
      "created_at": 1780000000000,
      "user_tags": [],
      "note": "",
      "members": [
        {
          "file_source_site": "local",
          "sha256": "aaaa...",
          "name": "page_1.jpg"
        }
      ]
    }
  ],
  "work_edges": [
    {
      "parent_id": "work-parent-uuid",
      "child_id": "work-child-uuid",
      "position_hint": 0
    }
  ]
}
```

备份内容仅包括用户可变信息：

- Work 用户标签、注释、显示标题覆盖、用户 artists（来源 artists 不在此备份）；
- 来源 Pool 的用户标签、注释、显示标题覆盖、用户 artists 补充；
- 用户 Pool 的定义、有序成员、用户标签、注释；
- 用户定义的 Work parent/child 边；siblings 不保存，恢复时推导。

不包含：

- 图片/视频字节；
- 来源 metadata、来源标签、来源 artists；
- Work 身份/存在性（由 Work sidecar 和 source metadata 恢复）；
- 词表 canonical 映射；
- 来源型 Pool 的成员顺序。

恢复规则：

1. 先完整解析并校验 format / schema；非法文件不产生任何数据库修改。
2. 只写用户层表，不修改来源层、不移动媒体、不改 sidecar。
3. Work / 来源 Pool 的目标不存在时，该项记为 unresolved，不创建假的来源对象。
4. 用户 Pool 若不存在则创建；成员 Asset 找不到时跳过该成员并记录报告，其余成员仍恢复。
   已存在时按合并恢复：备份中的有序成员在前，当前数据库里备份没有的成员保留并追加在后。
5. 用户边两端 Work 不存在时跳过并报告。
6. 默认是合并式恢复（按稳定 ID upsert），不是删除式镜像；同一 ID 的冲突按用户备份中的值
   更新用户字段。
7. 恢复报告必须列出：已恢复、已更新、已跳过、unresolved 引用。

**实现顺序要求**：必须在把现有 `user_tags[]` 从 sidecar 移除之前，先实现并验证本格式的导出。

## 10. 目标 schema 草图

SQLDelight 的具体 DDL和迁移脚本在 schema v10 实现时写；这里冻结逻辑表和约束。

### 10.1 保留

- `asset`：身份仍为 `(file_source_site, content_hash)`；不改跨来源身份；
- `asset_location`：可多个位置，仍以主位置为 Work sidecar 的物理落点；
- `work_source` / `work_source_tag`：来源 metadata 记录；
- `work_artist`：来源 artists 与用户 artists 的来源字段必须能区分；`origin = manual` 属于用户
  层并进入用户备份。

### 10.2 Work

逻辑字段：`id`、`title`、`created_at`、可选 `sidecar_path`。不再用 `work_kind` / 多成员来表达
Pool。

`Work` 与 `Asset` 的 0..1 约束在数据库层强制：

```text
work_asset(work_id, asset_id)
UNIQUE(work_id)
UNIQUE(asset_id)
```

（具体保留旧 `role` / `position` 列只是迁移兼容，不能再允许一个 Work 有多个成员。）

### 10.3 Pool 和用户层

- `pool(id, title, kind, authority, created_at, sidecar_path?)`
- `pool_member(pool_id, position, asset_id)`，`UNIQUE(pool_id, asset_id)`
- `pool_source(id, pool_id, site, source_kind, source_id, url, metadata_json, fetched_at,
  created_at)`，来源身份唯一键；
- `pool_source_tag` 或通用 source tag 表；
- `pool_source_artist(pool_id, artist_id, origin, confirmed, created_at)`：来源型 Pool 自己
  的来源 artists，不是成员 artists 聚合；
- `pool_user(pool_id, note, display_title)`；
- `work_user(work_id, note, display_title)`；
- `pool_user_artist(pool_id, artist_id, confirmed, created_at)`：用户对来源 Pool 自己的
  artist 补充，不聚合成员 artists；
- `tagging` 增加 `target_kind = pool`；来源标签与用户标签通过 `source` 和来源引用分开；
- 保留 `work_edge` 表达来源派生的 parent/child（例如 Danbooru `parent_id`）；
  用户定义的边另存 `work_user_edge(parent_id, child_id, position_hint)`。用户边进入用户备份，
  来源边由 Work sidecar / 来源刷新恢复；siblings 一律由共同 parent 推导。

用户 Pool 没有 sidecar，不能从来源 sidecar 恢复；它的全部结构都来自数据库/用户数据备份。

## 11. 旧数据迁移映射

| 旧对象 | 新对象 | 规则 |
|---|---|---|
| Danbooru post Work | Work | post 原本单图；保留内部 UUID；来源 payload/tags/artists/父边迁入 Work |
| 单页 Pixiv Work | Work | 以来源 `page_count == 1` 判定，不用本地文件数 |
| 多页 Pixiv Work | Pool(`pixiv_illust`) | 旧 Work UUID 复用为 Pool id；成员成为 Asset；页面默认裸 Asset；`user_tags` 迁入 Pool 用户层；来源 tags/artists 在 Pool 来源层 |
| nhentai / e-hentai / exhentai Work | Pool(`gallery`) | 即使 1 页也始终是 Gallery Pool；页面默认裸 Asset |
| 本地多图旧 Work | Pool(`local_collection`)（若确实是多图组） | 旧 UUID 可复用；本地不带来源 sidecar；本地多图新导入默认不自动建 Pool |
| 旧 Work 级 `user_tags[]` | Work 或 Pool 用户层 | 多页来源对象迁到 Pool 用户层；单页 Work 迁到 Work 用户层 |
| 旧 Danbooru post sidecar | Work sidecar v4 | 旧 `parent_id` → `source_parents`；旧 `raw`/tags 保留；DB 中 Work UUID 与用户 artists 补入 |
| 旧 Danbooru Pool 导入 | Pool(`danbooru_pool`) | 当前成员/顺序未持久化；有本地 pool 证据或用户重新导入时查 API metadata，不重下图片 |
| 同一 Asset 被多个旧 Work 引用 | 迁移冲突报告 | 不能静默丢 Work；新模型每 Asset 最多一个 Work，先报告并人工/规则处理 |
| 同一 Asset 多个物理位置 | 保留/清理迁移项 | 不自动删文件；保留位置并选择 primary，或经引用检查后清理 |

分类规则：

- Pixiv：`page_count == 1` → Work，`> 1` → Pool；
- nhentai / e-hentai / exhentai：永远 Gallery Pool；
- Danbooru post：Work；
- Danbooru pool：Pool；
- 本地单图：Work（如果该本地对象是单图 Work）；
- 本地多图：新导入默认不自动创建 Pool；旧的多图组按 MigrationReport 人工确认。

旧 gallery v3 的 `user_tags[]` 按确认映射迁移；新来源 sidecar 不写它。旧 `artists[]` 中
`origin = manual` 的项进入用户备份，其他来源项进入 Work/Pool 来源层。

## 12. 实现顺序和验收夹具

总顺序见 [todo.md](../todo.md) 和本次实施计划：

1. 冻结本规格 + 夹具；
2. 用户数据备份 + 纯 Kotlin v3/Danbooru → v4 转换；
3. schema v10 + repository + 旧 DB 迁移；
4. 导入/写入路径（Danbooru post → Pixiv → nhentai/e-hentai → Danbooru pool → local）；
5. Work/Pool 搜索、Asset 管理页和用户 Pool 编辑；
6. 旧库迁移彩排和真机验证。

必须覆盖的测试夹具：

- 单页 Pixiv（Work）；
- 多页 Pixiv（Pool；含多页顺序和 page_count）；
- nhentai 1 页和 5 页（始终 Gallery Pool）；
- Danbooru post（含 parent_id、tags、artists、raw）；
- Danbooru pool（独立目录、只引用 Asset）；
- 本地单图 Work（hash store + Work sidecar）；
- 本地多图不创建 Pool（裸 Asset）；
- 本地多图创建用户 Pool（DB-only）；
- 同一内容在 Danbooru 与 local 各有一个 Asset（不合并）；
- 同一 Asset 多个物理位置（迁移报告）；
- 旧 gallery v3 `user_tags[]`（多页 → Pool 用户层，单页 → Work 用户层）；
- 107 页 Pixiv Pool（顺序、page_count、缺失/重复页）；
- 旧 Work 被多个 Work 引用、Asset 多 Work 的冲突样例；
- 用户数据备份 round-trip、非法 JSON、unresolved 引用、恢复失败零修改。

## 13. 非阻塞的后续项

- AI 批量打标：用户发起 → 预览 → 用户修正 → 确认后创建 Work/写标签；不恢复旧 `pending`
  作为默认流程，除非另行设计异步草稿。
- Work-only 训练导出：Pool 不是训练样本；Pool 标签不自动进入 Work caption；具体逐页导出
  规则在 Phase 6 定。
- Danbooru 旧 Pool 的本地证据来源和恢复入口。
- Asset 管理页的具体 UI 布局、筛选和默认排序。
