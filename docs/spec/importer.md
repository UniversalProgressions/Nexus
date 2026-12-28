# 手动导入器（`core:importer`）

> 状态：v1 · 2026-10-31 · 文件夹 + 旁车 → asset / work / tagging
> 相关：[data-model.md](data-model.md) · [works.md](works.md) · [nhentai.md](nhentai.md)

## 1. 做什么

用户手上已经有一个 gallery 文件夹（来源不限），旁边有 `nhentai.json`。
导入器把它**登记进库**：

```
目录里每个图片文件 → 算 hash → 一个 Asset + 一条 AssetLocation
整个目录          → 一个 Work（kind = Sequence）
旁车里每个 tag     → 一条 Tagging，打在 **Work** 上
旁车本身          → 一条 ExternalRef
```

**不下载任何东西，不移动文件**（就地索引，ADR-AND-016）。

## 2. 关键决定

### 2.1 标签打在 Work 上，不打在 Asset 上

一本漫画的标签（原作、画师、角色）描述的是**整本**，不是某一页。

打在 18 个 asset 上会产生 18 倍冗余，而且搜索时「命中成员 → 归并成 work 卡片」
的逻辑会变复杂（见 [search.md](search.md) §1「不自动继承」）。

有测试钉住：`tags are not attached to individual assets`。

### 2.2 词表里没有的标签：建成「来源标签」，不丢

nhentai 的标签用空格（`big breasts`），Danbooru 词表用下划线（`big_breasts`）。
`TagRepository.resolve()` 会先规范化，大部分能匹配上。

匹配不上的**新建为来源标签**：名字仍按词表规则规范化，分类用来源站点给的
artist / copyright / character / general / meta，`post_count = 0`，
ID 用 `IdFactory.forTagName` 确定性生成。这样元数据里能看到它、也能点它搜索。

内置词表以后更新到同名标签时，`insertIfAbsent` 按名字忽略，**不会覆盖**已有行
（ID 由名字决定，两边一致）。

有测试钉住：`unknown tags are stored as source tags`。

> 历史：2026-12-07 之前这里是「跳过，不新建」，理由是不想让词表随导入漂移。
> 实测发现这会让新画师/新角色在元数据里消失（例如 post 12700185 的 `mimizukuro`
> 不在内置快照里），而且用户无法按它搜索，所以改成来源标签方案。
> 已入库的旧作品由 `WorkTagBackfill` 在打开时从 `external_ref.payload` 补全。

### 2.3 每个 asset 最多一个 primary location

这是 schema 的部分唯一索引 `location_one_primary` 强制的，不是可选优化。

**复用的 asset 可能已经在别处有一个 primary**，所以导入时只给「第一个位置」置位。
第一版漏了这个判断，导致跨目录复用同一内容时直接抛
`UNIQUE constraint failed: asset_location.asset_id`。

### 2.4 ExternalRef 挂在第一张图上

schema 里 `external_ref.asset_id` 指向 asset，但 gallery 级溯源在语义上属于 work。
折中：挂在第一张图上，`page = 0` 表示「gallery 级」。

`payload` 存原始 JSON，以后重新解析不必重新请求网络。

### 2.5 页序用自然排序

用户解压出来的命名可能是 `1.jpg`、`001.jpg`、`page-12.jpg`。
字符串排序会把 `10` 排在 `2` 前面，所以按**文件名里第一段数字**的数值排序；
没有数字的文件排在后面。

## 3. 幂等性

| 情况 | 行为 |
|---|---|
| 内容相同的文件 | hash 命中 → 复用 asset，只新增 location |
| 同一 `(site, post, page)` 的 ref | 更新而不是新增 |
| 同一 work 重复导入 | **会新建一个 work**（work 没有天然唯一键） |

最后一条是**故意的**：删除旧 work 有数据丢失风险，策略应留给调用方。
重导前要不要清理旧数据，是 UI 层要问用户的事。

## 4. 失败处理

单个文件失败**不终止整次导入**，收集在 `ImportResult.skipped` 里：

| 原因 | 触发 |
|---|---|
| `Unreadable` | 无权限、文件不存在 |
| `HashFailed` | 读取中断 |
| `DatabaseFailed` | 入库异常 |

**不静默丢弃** —— 与扫描的语义一致（`docs/spec/core-storage.md` §4）。

## 5. 未实现

- **不删旧 work**（见 §3）
- **不校验图片数量与 nhentai 页数** —— 去广告版数量本就不同（[nhentai.md](nhentai.md) §1.1）
- **不处理多父 work**（DAG）—— 当前每个 gallery 一个独立 work
- **不识别封面** —— 所有成员 role 都是 `Page`，没有 `Cover`
- **不处理非图片文件**（zip、视频）—— 只扫图片扩展名
