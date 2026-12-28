# Schema 变更与迁移

> 状态：v3 · 2026-11-01 · **迁移已落地并启用**
> 相关：[database.md](../database.md) · [decisions.md](../decisions.md) · [storage-layout.md](storage-layout.md)

## 1. 规则

**建表的唯一权威是 `.sqm`，`.sq` 只放查询。**

```
core/sqlite/src/main/sqldelight/io/github/universalprogressions/nexus/sqlite/
├─ 1.sqm      ← v1 → v2（同时也是 v2 的完整 schema）
├─ 2.sqm      ← v2 → v3：asset 增加 md5（来源内容哈希）
├─ 3.sqm      ← v3 → v4（施工中，ADR-AND-038）：asset 增加 file_source_site 并改
│                (file_source_site, content_hash) 唯一；新增 work_source /
│                work_source_tag（并从旧 work.source_* 回填）；work_asset 增加 position
├─ Asset.sq   ← 只有查询
├─ Work.sq
└─ …
```

- `1.sqm` 从空库建出 **v2** 的全部表；后续每个 `.sqm` 只写增量；
- `2.sqm` 只做 `ALTER TABLE asset ADD COLUMN md5 TEXT;` + 索引，不重建任何表；
- `deriveSchemaFromMigrations = true`：SQLDelight 从空库依次应用迁移，
  推出「当前 schema」，再用它解析 `.sq`；
- `verifyMigrations = true`：迁移跑完的结构必须与期望一致，否则**构建期**报错；
- `NexusDb.Schema.version` = `.sqm` 文件数 + 1；
- `AndroidSqliteDriver` 自动按 `user_version` 跑迁移，不需要手写调度。

> [!IMPORTANT]
> **`.sqm` 必须放在 sqldelight 源的根目录。**
> 建 `migrations/` 子目录会让生成的表类型跑到 `...sqlite.migrations` 包里，
> 而 `.sq` 在 `...sqlite` 包，于是整个模块编译不过（踩过）。

## 2. 写迁移的注意事项

- **不要删表重建**。用户数据（asset / work / tagging）会丢。
- SQLite 的 `ALTER TABLE` 只支持 `ADD COLUMN` / `RENAME` / `DROP COLUMN`。
  改类型或加约束需要四步：建新表 → 拷数据 → 删旧表 → 改名。
- 加 `NOT NULL` 列必须给 `DEFAULT`，否则已有行插入失败。
- **旧枚举值到新枚举值的映射要想清楚「错了会怎样」。**
  例：`folder_per_work` 映射成 `original` 而非 `managed` —— 错成前者最坏是
  「用户要重新整理一次」，错成后者最坏是**删掉用户的目录**。
- 预编译词表库 `nexus-preset.db` 也要重新生成（它由 `NexusDb.Schema` 建库，
  会自动带上新版本号）：`:core:sqlite:generateVocabularyDb`。

## 3. `SchemaGuard` 只做一件事：处理降级安装

迁移落地后，正常的 schema 升级不再需要重建。`SchemaDecision.needsRebuild` 的判断是：

| 库的 `user_version` | 处理 |
|---|---|
| 文件不存在 / 空 | 不重建（交给 `installIfNeeded`） |
| 0（从没设置过） | 不重建（全新库或首次建库中途失败） |
| 等于当前版本 | 不重建 |
| **低于**当前版本 | **不重建** —— SQLDelight 会跑 `.sqm` |
| **高于**当前版本 | **重建** —— 降级安装，迁移无法回退 |
| 读不出来 | 重建（视为损坏） |

判断逻辑在 `SchemaDecision`，纯函数，有 JVM 单测。

> 以前那套「算 `sqlite_master` 结构指纹、不一致就重建」的机制**已删除**。
> 它会让每一次合法的 schema 变更都清空用户数据。

## 4. ⚠️ 踩过的坑

**① JDBC 在 Android 上不存在**

第一版用 `java.sql.DriverManager` + `jdbc:sqlite:` 读 `user_version`。
那套 API 在 Android 上根本不存在（是 JVM 的驱动），`runCatching` 吞掉了
`ClassNotFoundException`，读到的版本永远是 `null` → **每次启动都删库重建**。

修法：用 `android.database.sqlite.SQLiteDatabase`。

**② `OPEN_READONLY` 读不到 WAL 里的数据**

库开了 WAL。指纹/版本写在 WAL 里还没 checkpoint 时，`OPEN_READONLY`
在部分实现上不会回放 WAL，读到 0/null → 同样导致反复重建。

修法：读的时候用 `OPEN_READWRITE`（不是写操作，只是会触发 WAL 恢复）。

**③ 两个连接互相看不见对方写入**

写指纹时另开一个 `SQLiteDatabase`，与 `AndroidSqliteDriver` 同时持有 WAL，
写入可能不落盘。现已不需要写指纹；若以后要写 meta，
**必须用已打开的 driver**。

**④ `1.sqm` 对已有库重复建表**（真机跮到）

`1.sqm` 既是「v1→v2 的迁移」又是「v2 的完整建立」。对**全新库**没问题；
对**已存在的 v1 库**，表已经在了，直接 `CREATE` 会报
`table meta already exists (code 1 SQLITE_ERROR)`，App 一启动就「读取库失败」。

修法：在 `1.sqm` 开头 `DROP TABLE IF EXISTS` 全部表（含视图）。
对全新库是 no-op，对遗留库则清空重建。

> [!WARNING]
> `verifyMigrations` **只从空库验证**，所以这个 bug 构建期发现不了，
> 必须在已有库上实测。后续的 `2.sqm`、`3.sqm` … 都是真增量，没有这个问题。

**共同教训**：这几处失败都表现为「读到了空值」或「启动即失败」，
而前三个还会被当成「该重建」的理由默默吞掉。数据安全路径上，
`runCatching { … }.getOrNull()` 必须慎用。

## 5. 排查工具

`SchemaGuard.structureFingerprint(dbFile)` 算 `sqlite_master` 的结构哈希
（排除 `meta` 表）。**不参与重建判断**，只用于确认「两个库的结构是否一致」。

## 6. 已知不足

- **v1→v2 的数据搬迁没有真实用例。** `1.sqm` 目前直接建出 v2 结构，
  因为当时没有真实用户。如果将来遇到遗留库，需要补一个真正的
  `ALTER TABLE … ADD COLUMN` + `UPDATE` 迁移，把旧的 `folder_per_work` /
  `flat_with_sidecar` / `indexed_only` 映射成新的两个维度。
- 迁移没有真实数据搬迁的测试，只有结构与默认值的断言
  （`SchemaMigrationTest`）。有真实用户数据后应该补。
- 重建发生时**不告知用户**。降级安装是罕见场景，暂缓。
