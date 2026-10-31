# Schema 变更与迁移

> 状态：v1 · 2026-10-31 · 开发阶段的策略
> 相关：[database.md](../database.md) · [decisions.md](../decisions.md)

## 1. 问题

SQLDelight 的 `schema.version` 在**没有 `.sqm` 迁移文件时恒为 1**。
而项目一直在改 `.sq`（加表、加列），生成的建库 SQL 变了，库里的结构却没跟着变。

实测踩过两次：

| 现象 | 原因 |
|---|---|
| `no such column` | 加了新列但旧库没有 |
| `NullPointerException`（无消息） | 子查询列被推断成非空，运行时读到 NULL |

第一条是结构不同步，第二条见 §3。

## 2. 当前策略：指纹 + 重建

`app/SchemaGuard.kt`：

1. 打开库后，把 `sqlite_master` 里的**实际结构**算一个 SHA-256 指纹；
2. 存进 `meta.schema_fingerprint`；
3. 下次启动时对比 —— 不一致就删库重建。

**为什么读 `sqlite_master` 而不是生成的建库 SQL**：SQLDelight 没把那段 SQL 暴露成公开 API，
而 `sqlite_master` 反映的是**库里真实的形状**，比「代码以为的形状」更可靠。

### 代价

重建会丢 `asset` / `work` / `tagging`。
这与 ADR-AND-017「不做自动快照、损坏时重建」是同一个取舍，
且**只在 schema 变了时发生**，也就是升级 App 版本时。

**发布前必须换成真正的 `.sqm` 迁移。** 现在没有真实用户，
维护迁移脚本的成本高于重建。

## 3. SQLDelight 的可空性推断陷阱

**标量子查询的列可能被推断成非空。**

```sql
-- 危险：source_post 被推成 String（非空），但运行时可能是 NULL
(SELECT er.post FROM ... LIMIT 1) AS source_post
```

SQLDelight 生成了 `source_post: String`，读到 NULL 直接 `NullPointerException`，
而且 **message 是 null** —— 界面上只显示「读取失败：null」，极难排查。

### 解法：改用 LEFT JOIN + 聚合

```sql
SELECT
    w.id,
    MIN(er.post) AS source_post   -- LEFT JOIN 后 MIN 保留 NULL 语义
FROM work AS w
LEFT JOIN external_ref AS er ON er.asset_id = wa.asset_id
GROUP BY w.id;
```

生成的是 `source_post: String?`，正确。

**判断标准**：`core/sqlite/build/generated/**/WorkQueries.kt` 里 mapper 的参数类型。
标量子查询出来的列要逐个检查。

## 4. 换成正式迁移时要做什么

1. 在 `core/sqlite/src/main/sqldelight/` 下加 `1.sqm`（从 version 1 到 2）；
2. `sqldelight { verifyMigrations = true }` 已经在 `build.gradle.kts` 里开了；
3. 预编译词表库 `nexus-preset.db` 也要跟着重新生成（它的 schema 会变）；
4. 去掉 `SchemaGuard` 的重建分支，改成 SQLDelight 自动迁移。

## 5. 已知不足

- 指纹只看表和索引，**不看视图定义**。视图变了不会触发重建。
  影响到的话把 `sqlite_master` 查询里的 `type` 条件加上 `'view'`。
- 重建没有告知用户。正式版应该在重建发生前弹确认框，
  或者至少重建后提示「库已重建，需要重新导入」。
