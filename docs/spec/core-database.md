# core:sqlite / core:database 设计

> 状态：v1 · 2026-10-31 · 分层与 driver 注入
> 相关：[database.md](../database.md) · [data-model.md](data-model.md) · [tag-vocabulary.md](tag-vocabulary.md)

## 1. 为什么是两个模块

SQLDelight 生成两类东西：

| 产物 | 依赖 | 放在哪 |
|---|---|---|
| `.sq` schema 与生成的 `NexusDb` / `*Queries` | 纯 JVM | `core:sqlite` |
| driver 实现（JDBC / Android） | 各自平台 | **不放在这里**，由调用方注入 |

所以：

```
core:sqlite      ← 只有 schema 和生成的 Queries 接口
    ↑
core:database    ← repository 实现，只依赖上者 + SqlDriver 接口
    ↑
app              ← 装配时注入 AndroidSqliteDriver
```

`core:database` **不含任何 driver 依赖**，所以它的单测能在 JVM 上用
`JdbcSqliteDriver` 跑真实 SQLite，不需要设备。

## 2. Driver 注入

```kotlin
// 单测
val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)

// Android（在 :app 装配）
val driver = AndroidSqliteDriver(NexusDb.Schema, context, "nexus.db")

val database = NexusDatabase(driver)   // 之后 repository 都可以用了
```

`NexusDatabase` 是唯一需要 driver 的地方，其余都是纯逻辑。

## 3. SQLDelight 2.4.1 的两个语法限制

都是实测出来的，文档里写一遍省得下次再踩：

| 限制 | 报错 | 绕法 |
|---|---|---|
| `BLOB(16)` | `')', ',', <column constraint real> or AS expected, got '('` | 写 `BLOB` |
| `ON CONFLICT ... DO UPDATE` | `',' expected, got ...` | 拆成两条语句 |

第一个的报错还会**连锁**——引用该表的所有视图和查询都报 `No column found`，
噪音几十条，但真因只有一处。见 ADR-AND-021 的 spike 结果。

另外 `key` / `value` 是 SQLite 关键字，不能用作列名（`meta` 表用的是
`meta_key` / `meta_value`）。

## 4. 词表导入的 upsert 策略

**tag 表不能用 `INSERT OR REPLACE`。**

```
INSERT OR REPLACE INTO tag(id, name, ...) VALUES (...)
  ↓ SQLite 内部
  DELETE FROM tag WHERE name = ?   ← 触发 ON DELETE CASCADE
  INSERT INTO tag ...
  ↓
tagging 表里引用这个 tag 的行**全被删掉**
```

导入词表时这会静默清空用户的所有标签断言。所以：

```kotlin
val affected = insertIfAbsent(tag)   // INSERT OR IGNORE
if (affected == 1L) inserted++ else { updateStats(...); updated++ }
```

用 `changes()` 拿影响行数，避免「先 SELECT 查重再决定」带来的 12.7 万次额外查询
（实测 8.2 s → 6.7 s）。

别名可以 REPLACE —— 没有东西引用别名。

## 5. 性能

### 5.1 真机实测（小米，MIUI）

| 操作 | JVM | 真机 |
|---|---|---|
| CSV 解析 | 100 ms | 2.4 s |
| 启动时全量导入 | 6.7 s | **44–66 s** |
| **拷贝预编译库** | — | **25–80 ms** |
| SHA-256 (64 MB) | — | 350–820 MB/s |

启动时导入的拆分（真机）：解析 14 s / SQL 24 s / 提交(含 fsync) 6 s。
fsync 只占 13% —— 主因是 16 万条语句的逐条开销，不是手机存储慢。

### 5.2 结论：预编译

44 秒对首次启动不可接受，所以改为构建期生成预编译库，
运行时只拷贝文件。**运行时不再保留 CSV 导入器**。

详见 [tag-vocabulary.md §4](tag-vocabulary.md)。

## 6. 当前范围

已实现：

- schema：asset / asset_location / tag / tag_alias / tagging / work /
  work_edge / work_asset / collection / collection_member / meta / 视图
- `TagRepository`：查重、前缀补全、按名字或别名解析
- `AssetRepository`：按 hash 查、插入、墓碑、location 增删改、primary 提升
- `PresetDatabase`：首次启动把预编译库从 assets 拷到私有目录

已删除：

- `TagVocabularyImporter` —— 词表在构建期预编译，运行时无需导入

**未实现**（后续按需）：

- `TaggingRepository`（写断言、审核流转）
- `WorkRepository` / `CollectionRepository`
- 搜索查询的 Kotlin 封装（`.sq` 里的查询已在编译期验证，但还没有 repository）
- 迁移脚本（`.sqm`）—— 当前是 version 1，还没有要迁移的改动
