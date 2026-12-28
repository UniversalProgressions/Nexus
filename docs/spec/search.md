# 搜索（宏观）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[tagging.md](tagging.md) · [data-model.md](data-model.md)

## 1. 搜索单位

- 标签打在**展示单位**上：单件/并列 → asset；整体作品 → work；
- **不自动继承**：work 的标签不影响成员 asset；
- 命中 work 内的成员时，返回 **work 卡片**，并标注命中的成员/页/轨；
- 命中独立 asset 时，返回 asset 卡片。

## 2. 词表解析

- 输入先解析成标签实体：当前名优先，其次活跃别名；
- 解析不到的标签：不静默忽略，返回「未知标签」列表；
- 多标签输入做规范化（小写、空格→下划线、折叠重复）；
- 别名/改名后旧输入仍可解析。

## 3. 查询语义

- **include**：多个标签是 AND；必须全部命中；
- **exclude**：带这些标签的目标不返回；
- 只认 `review=accepted` 的断言；
- 结果按目标去重；
- 未知标签 → 错误，不返回空结果假装成功。

## 4. 结果归并

```text
asset 命中 → 它属于 work 吗？
  ├─ 否 → asset 卡片
  └─ 是 → work 卡片（Via = 命中的 asset）
work 命中 → work 卡片
```

规则：

- 同一个 work 既被成员带出、又被自己的标签命中 → 只出一张；
- 一个 asset 属于多个 work → 每个 work 各出一张（不设主作品）；
- **exclude 也作用于折叠出的 work**：成员命中 include，但 work 带 exclude 标签，仍然不返回；
- 卡片至少包含：kind（asset/work）、id、标题/文件名、主路径、work 类型、命中成员。

## 5. 排序与分页

- 默认：添加时间倒序（最近导入在前）；
- 可选排序（两组各自支持正反方向）：
  - 添加时间：`work.created_at`；虚拟系列取最近一次新成员导入的时间；
  - Danbooru post ID：虚拟系列取根 post 的 ID；没有 post ID 的 work 排在后面；
- 以后再加文件名、相关度等排序；
- 分页用**游标**（`(indexed_at, id)`），不用 offset；
- 同一时间戳用 id 兜底，保证全序稳定。

## 6. 性能

- 依赖索引：tagging 的 `(tag_id, review)`、location 的 `(asset_id, is_primary)`、asset 的 `(indexed_at)`；
- 多标签 AND 用分组 + `COUNT(DISTINCT tag_id)`；
- exclude 用 `NOT EXISTS`；
- 前缀补全走当前名索引；
- 先不做 FTS；标签搜索为主，全文搜索以后再说；
- 结果集分页后再取路径/封面，避免大 join。

## 7. UI 行为

- 搜索浮层：标签前缀建议、已选标签 chips；标题和标签先存为草稿，点「应用」才一次性提交；
- 标签筛选为 AND，支持任意数量（不再限制 3 个）；
- 多标签 AND 的任意数量在内存里求交（`selectAcceptedWorkTaggings` + Kotlin 求交），
  库规模增大后再换 SQL 方案；
- 搜索命中 work 后按虚拟系列卡片归并：系列任一成员命中就显示整张卡，
  系列详情仍列出全部成员并高亮命中的 work；
- 空结果区分「没有匹配」和「标签不存在」；
- 结果点击：asset → 详情/播放；work → 作品页；
- 从作品页可以回到命中成员；
- 多选结果可以批量打标/加入集合。

## 7.1 来源筛选（2026-12-24 实现，库页面）

- 数据来源 = `WorkSummary.source?.site`；`source == null`（手动导入/无外部来源）作为
  单独的「手动 / 无来源」选项；
- **选项不写死站点列表**：从当前库 `allWorks` 中实际出现的 source.site 动态生成，带
  work 数；已知站点显示 `Danbooru / nhentai / Pixiv`，未来新增站点原样显示。只有
  实际存在的来源才出现；手动来源没有作品时不显示；
- **多选 OR**：选 `danbooru + nhentai` 表示二者并集；**不选 = 全部来源**；
- 与标题筛选、标签 AND 筛选组合时是 **AND**（来源内部 OR，整体条件之间 AND）；
- 搜索浮层里来源与标题/标签一样是草稿，点「应用」一次提交；活跃筛选摘要显示
  「来源 · Danbooru」chips，可单独移除，也随「清除筛选」清空；
- `Route.Library.sourceFilters` 保存已应用来源筛选（进程回收不丢）。
  无来源筛选时编码仍为旧的 `library:<tags>`；有来源时用 `library!<sources>\u0002<tags>`，
  老路由/`savedState` 可兼容解码。
- 这一轮只给 Android 库页面加来源筛选；手机只读 API 的 `library/query` 尚未加入来源参数。

## 8. 验收

- 两个标签 AND 只返回同时命中的目标；
- exclude 能排除 work 及其折叠卡片；
- 成员命中只出 work 卡片，不出 asset 卡片；
- 多父 asset 出多张 work 卡片；
- 未知标签返回明确错误；
- 分页不重复、不丢项。
- 来源筛选：多选来源是 OR，且与标题/标签 AND 叠加；未选来源时显示全部；未知未来 source
  自动作为选项出现。
