# 数据模型（宏观）

> ⚠️ 2026-12-28 施工前变更：多来源画廊改造将调整本文的部分**当前实现**描述
> （asset 的全局 content hash 唯一、Work 单 source、成员排序靠文件名等）。
> 目标数据模型、表草案与迁移以 [multi-source-gallery.md](multi-source-gallery.md) 为准；
> 在该文实施完成前，本文仍描述当前代码行为。
>
> **2026-12-29 更新：** Phase 1 的干净 schema（v8）、sidecar v3 和两级 gallery 已落地；
> `collection`、`external_ref`、`forgotten_at`、位置表旧字段等已从 schema 删除。
> 数据模型与迁移的最新基线以 [artist-supplement.md](artist-supplement.md) 和 §10 为准。
>
> 状态：v1 · 2026-10-31 · **不写 DDL**；具体表结构在实现时按 SQLDelight 编写。
> 本文只回答：有哪些实体、它们怎么关联、谁是身份、什么时候删、什么能重建。

## 1. 原则

- **文件是资产，DB 是索引与策展**：文件丢了 DB 救不回来；DB 丢了可以从文件重建一部分。
- **内容身份 = SHA-256**；路径不是身份，路径只是位置。
- **单写者**：Kotlin 核心是唯一写 DB 的人；Go BT sidecar 不碰 DB。
- **不存派生数据**：顺序、缩略图、搜索索引不落成「真相」，需要时推导/缓存。
- **时间统一 epoch 毫秒**；ID 策略见下方「ID 生成」。

### ID 生成

16 字节（UUID 长度），存为 `BLOB`。分两类，因为**稳定性要求不同**：

| 实体 | 版本 | 为什么 |
|---|---|---|
| Asset / Work / Collection | **v4（随机）** | 身份由内容 hash 或用户行为决定，本身没有「确定性种子」；不需要跨设备一致 |
| Tag（词表） | **v5（名字哈希）** | 重建/跨设备要得到同一个 ID，否则 tagging 引用全断 |

两点澄清：

- 版本号是**格式**编号，不是质量等级。v5 的价值是**确定性**，v4/v7 都做不到。
- 曾考虑 v7（随机但按时间有序，B-tree 友好），但词表只有十几万行、写入只在导入时发生，
  不值得为此引入时间戳耦合——那反而会破坏「同一 tag 在不同设备上 ID 相同」这个更重要的性质。
- 实现见 `core:model` 的 `IdFactory`；改名后 ID 不变的后果见 [tagging.md](tagging.md)。
- **删除有语义**：移出、遗忘、删文件是三件事，不能混。

## 2. 实体与关系

```
Asset 1 ── N AssetLocation
Asset N ── M Work            （通过 WorkAsset，带 role）
Work  1 ── N Work            （parent/child，DAG）
Collection N ── M Asset/Work （curated membership）
Tag   N ── M Asset/Work      （通过 Tagging，多态）
Asset 1 ── N ExternalRef     （来源）
```

| 实体 | 角色 | 关键关系 |
|---|---|---|
| **Asset** | 一份内容 | hash 唯一；有多个 location；可属于多个 work；可被打标 |
| **AssetLocation** | 内容在某个设备上的位置 | 属于一个 asset/device/root；`kind` 区分 original/managed/cache/torrent；最多一个 primary |
| **Work** | 有边界的作品 | 可嵌套（DAG）；成员通过 WorkAsset 带 role；默认单父，不设主作品 |
| **WorkAsset** | 作品成员 | 同一 asset 可在同一 work 里担任多个 role |
| **Collection** | 策展集合 | 可同时装 asset 和 work；有封面；不定义作品边界 |
| **Tag** | 词表实体 | 名字历史、别名、蕴含、废弃标记 |
| **Tagging** | 标签断言 | 多态（asset/work）；来源 manual/import/ai；有 review 与墓碑 |
| **ExternalRef** | 来源记录 | site/post/page/url/payload；一个 asset 可有多条 |
| **Audit** | 审计 | 标签改名/合并/废弃等破坏性操作 |
| **Job** | 后台任务 | 扫描/下载/导入/做种；状态、租约、错误 |
| **Torrent/Seed** | BT 元数据 | 由 Kotlin 侧持有，Go sidecar 只做运行时 |

## 3. 身份与生命周期

- **Asset**：内容 hash 相同即同一 asset；多个副本/路径只增加 location。
- **AssetLocation**：`(device, path)` 唯一；文件移动 = 新 location + 旧 location 标 missing。
- **Primary**：每个 asset 最多一个 primary，用于展示路径/排序；primary 可以暂时不存在。
- **Work/Collection/Tag**：ID 稳定；改名/合并不改变已有引用的身份（词表标签例外：确定性 ID 由名字派生，重建时按名字匹配）。
- **ExternalRef**：`(site, post, page)` 定位来源；重复导入更新而不是新增。

## 4. 删除三态

| 操作 | 含义 | 对文件 | 对 DB |
|---|---|---|---|
| **Unlink** | 从库里移出这个位置 | 不删 | 删除/关闭 location；asset 可能变孤儿 |
| **Forget** | 遗忘这份内容 | 不删 | 写 `forgotten_at` 墓碑；搜索默认不返回 |
| **Delete file** | 真删文件 | 只删 `managed` 文件 | 删除 location；asset 视情况清理 |

规则：

- **不删用户原始文件**；只有 App 自己创建/托管的文件才允许「删文件」。
- work/collection 的成员关系随容器删除；asset 不因为离开 work 而被删除。
- 墓碑用于「用户拒绝/主动遗忘」，防止导入或扫描复活。

## 5. 排序

- **不存 position**；
- 默认顺序：文件名自然排序 → mtime → 完整路径；
- work 成员、collection 成员都按同一规则推导；
- 用户要自定义顺序时，未来再引入显式排序字段（当前不做）。

## 6. 打标与搜索

- 来源优先级：**manual > import > ai**；
- `review`：pending / accepted / rejected；搜索只认 accepted；
- 拒绝的 import/AI 标签留墓碑，重复导入不复活；manual 可以覆盖；
- 词表：一个 tag 一个当前名；别名解析到 tag；改名/合并保留历史；
- 搜索：多标签 AND / NOT；asset 命中若属于 work，归并成 work 卡片；多父分别成卡；
- 标签作用域：打在 asset 或 work 上，**不自动继承**。

## 7. 导入与扫描的一致性

- **文件领先，DB 跟随**：先落盘/移动，再写 DB；
- 批量提交；清单/旁车最后写；
- 每次扫描有单调 `run_id`；missing 只在完整走完之后清扫；
- sidecar JSON 不进 Asset；由导入器消费，写 ExternalRef + Tagging；
- 导入幂等：按 hash 去重、按 (site,post,page) 更新 ref、拒绝墓碑保留。

## 8. 存储与 DB 的边界

- DB 不存媒体 blob；文件在共享存储；
- 缩略图/缓存不进 DB；按内容 hash 放 app cache；
- DB 放 app 目录；**不做自动快照**；
- DB 损坏 → 重建：重扫文件得到 asset/location；**手动标签、作品、集合、审核状态会丢**（是否做轻量导出仍是待定）。

## 9. 迁移、审计与医生

- SQLDelight `.sqm` 迁移，从 version 1 开始；禁止 destructive migration；
- 破坏性标签操作写 audit；
- Doctor 负责：孤儿 asset、missing location、重复 location、无 primary、无效引用；
- 重建/清理都要可重入、可中断。

## 10. 非目标

- 多端同时写、同步协议；
- 把媒体存进 DB；
- 用 position 列存顺序；
- 把缩略图/搜索索引当真相；
- 用路径当内容身份。
