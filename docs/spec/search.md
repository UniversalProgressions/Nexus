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

- 默认：入库时间倒序（最近导入在前）；
- 可选：文件时间、名称；以后再加相关度；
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

- 搜索框：标签前缀建议、已选标签 chips、AND/NOT 切换；
- 空结果区分「没有匹配」和「标签不存在」；
- 结果点击：asset → 详情/播放；work → 作品页；
- 从作品页可以回到命中成员；
- 多选结果可以批量打标/加入集合。

## 8. 验收

- 两个标签 AND 只返回同时命中的目标；
- exclude 能排除 work 及其折叠卡片；
- 成员命中只出 work 卡片，不出 asset 卡片；
- 多父 asset 出多张 work 卡片；
- 未知标签返回明确错误；
- 分页不重复、不丢项。
