# 数据库框架

> 状态：v1 · 2026-10-31
>
> **2026-12-29 更新：** schema v8 已采用作者补充采集的干净模型；集合、
> `external_ref`、work 旧 source/ownership 列、asset 墓碑和位置表旧字段已删除。
> 迁移方式与当前表结构以 [spec/artist-supplement.md](spec/artist-supplement.md) 为准；
> 本文保留 SQLDelight 选型与框架约定的历史说明。

## 结论：SQLDelight

我们的 schema 不是「一堆实体的 CRUD」，而是**SQLite 特性用得很重**：

- `WITHOUT ROWID` 的 `tagging`；
- 部分索引（`WHERE is_current = 1`、`WHERE is_primary = 1`）；
- 视图（`name_index`、`collection_member`）；
- `HAVING COUNT(DISTINCT ...)`、`NOT EXISTS` 的搜索；
- `BLOB(16)` 主键、epoch 毫秒、多态 `tagging`；
- 未来还可能有 FTS。

这类 schema 用 **SQL 优先**的框架最顺；SQLDelight 的 `.sq` 文件可以几乎原样承接 DDL。

## 对比

| | Room | SQLDelight | 裸 SQLiteOpenHelper |
|---|---|---|---|
| 复杂 DDL（WITHOUT ROWID / 部分索引 / 视图） | ❌ 实体表达不了；只能 callback 里 execSQL，游离于 schema 校验 | ✅ 直接写 SQLite DDL | ✅ 但全靠手写 |
| 编译期 SQL 校验 | ✅ 注解 + 查询校验 | ✅ 对 `.sq` 做编译期校验 | ❌ |
| CRUD 便利 | ✅ 最好 | 中（写 SQL） | 低 |
| 迁移 | ✅ 自动/手写 | ✅ `.sqm` + `verifyMigrations` | 手写 |
| Flow / Paging | ✅ | ✅（coroutines/paging 扩展） | 自己包 |
| BLOB / Long | 需要 TypeConverter 或 `ByteArray` 支持 | 直接 `ByteArray` / `Long` | 手动 |
| AI 熟悉度 | 高 | 中 | 低 |
| 适合我们 | 低（schema 会被迫变形） | **高** | 中 |

### Room 的具体问题

- `@Entity` 不支持 `WITHOUT ROWID`；
- `@Index` 不支持 `WHERE` 部分索引；
- 只能在 `RoomDatabase.Callback` 里 `execSQL` 建特殊表/索引，但这些对象不在 Room 的 schema 校验里，迁移和校验会变得很脆；
- 如果强行用 Room，等于把 schema 改成「Room 能表达的样子」，这违背「schema 是核心资产」。

### 其他选项

- **Exposed / Ktorm**：JVM ORM/DSL，不是 Android-first；
- **ObjectBox / Realm**：NoSQL，不适合我们的 SQL/join/view；
- **裸 SQLiteOpenHelper**：可控，但没有编译期校验、样板代码多；只作为 SQLDelight 解析不了时的退路。

## 设计约定

1. `.sq` 文件是 Android 的权威 schema，与 [spec/data-model.md](spec/data-model.md) 的宏观模型保持一致；CI 里跑 SQLDelight 的 schema 校验。
2. ID 用 `ByteArray`（16 字节），时间用 `Long`（epoch ms），不需要 TypeConverter。
   ⚠️ **`.sq` 里必须写 `BLOB`，不能写 `BLOB(16)`** —— SQLDelight 2.4.1 的解析器
   不接受带长度的 BLOB，会直接报语法错（已验证，见 ADR-AND-021 的 spike 结果）。
   长度约束靠应用层保证；SQLite 本身也不强制 BLOB 长度。
3. 连接参数：`foreign_keys=ON`、`journal_mode=WAL`、`busy_timeout=5000`。
4. 单写者：Kotlin 核心是唯一写者；Go BT sidecar 不碰 DB。
5. 迁移用 `.sqm`，从 version 1 开始；禁止 destructive migration。
6. 视图、部分索引、`WITHOUT ROWID` 直接写在 `.sq` 里；用 JVM `JdbcSqliteDriver` 做 schema/查询测试。
7. 搜索先用普通 SQL；FTS 以后再加。

## 风险

- ~~**SQLDelight 对 `WITHOUT ROWID` / 部分索引 / 视图的解析支持**要在第一个 spike 里验证~~
  ✅ **已验证通过**（2026-10-31）。四类特性全部支持；唯一的坑是 `BLOB(16)` 写法非法。
  详见 [ADR-AND-021 的 spike 结果](decisions.md)；验证代码在 `spike/sqldelight`。
- AI 对 SQLDelight 的熟悉度不如 Room，但 SQL 是标准，生成代码也稳定；
- 多模块下把 SQLDelight 放在 `core:database`，其他模块只依赖生成的 Queries/Repository。
