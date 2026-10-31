# Schema 变更与迁移

> 状态：v2 · 2026-10-31 · 迁移机制已建立
> 相关：[database.md](../database.md) · [decisions.md](../decisions.md)

## 1. 规则

**所有 schema 变更都写 `.sqm` 迁移，不重建库。**

```
core/sqlite/src/main/sqldelight/.../migrations/<起始版本>.sqm
```

- `1.sqm` 把 schema 从 1 变成 2，`2.sqm` 从 2 变成 3，依此类推；
- 每个文件**只写增量**，不重复 `.sq` 里已有的建表语句；
- `sqldelight { verifyMigrations = true }` 已在 `build.gradle.kts` 里开启，
  迁移写错会在构建期报错；
- **当前 schema 是 version 1**，还没有任何 `.sqm` 文件。

AndroidSqliteDriver 会自动执行 `migrate()`：库的 `user_version` 低于
`schema.version` 时执行对应的 `.sqm`，不需要手写迁移调度。

## 2. 写迁移的注意事项

- **不要删表重建**。用户数据（asset / work / tagging）会丢。
- SQLite 的 `ALTER TABLE` 只支持 `ADD COLUMN` / `RENAME` / `DROP COLUMN`。
  改类型或加约束需要四步：建新表 → 拷数据 → 删旧表 → 改名。
- 加 `NOT NULL` 列必须给 `DEFAULT`，否则已有行插入失败。
- 预编译词表库 `nexus-preset.db` 也要跟着重新生成（它的 schema 会变）。
  构建时会自动跑 `:core:sqlite:generateVocabularyDb`。

## 3. `SchemaGuard` 只做一件事：兼容开发期遗留库

引入 `.sqm` 之前，schema 是直接改 `.sq` 的，`schema.version` 恒为 1。
那些库的 `user_version` 是 1，但结构可能是**任何**一个历史版本 ——
SQLDelight 会认为「version 1 已是最新」而不迁移，接着查询就 `no such column`。

所以 `SchemaGuard.needsRebuild` 的判断是：

| 库的 `user_version` | 处理 |
|---|---|
| 文件不存在 / 空 | 不重建（交给 `installIfNeeded`） |
| 0（从没设置过） | 不重建（全新库或首次建库中途失败） |
| 等于当前 schema 版本 | 不重建 |
| **低于**当前版本 | **不重建** —— SQLDelight 会跑迁移 |
| **高于**当前版本 | **重建** —— 降级安装，无法回退 |
| 读不出来 | 重建（视为损坏） |

判断逻辑在 `SchemaDecision` 里，纯函数，有 JVM 单测。

## 4. ⚠️ 踩过的坑：JDBC 在 Android 上不存在

第一版用 `java.sql.DriverManager` + `jdbc:sqlite:` 读 `user_version`。
那套 API **在 Android 上根本不存在**（是 JVM 的驱动），
`runCatching` 吞掉了 `ClassNotFoundException`，读到的版本永远是 `null`。

后果：`needsRebuild` 保守返回 `true`，**每次启动都删库重建**。
实测发现时，`nexus.db` 的修改时间每次启动都在变。

修法：用 `android.database.sqlite.SQLiteDatabase.openDatabase(..., OPEN_READONLY)`。
它是 Android 自带的，在 SQLDelight driver 创建**之前**就能用 ——
而 `needsRebuild` 恰恰需要在那之前判断。

**教训**：`runCatching` 包住一个「在某个平台上根本不存在」的 API，
会让失败表现得像「读到了空值」，而不是明确的错误。这类地方要么不用
`runCatching`，要么在 catch 里区分「预期失败」和「不该发生」。

## 5. 排查工具

`SchemaGuard.structureFingerprint(dbFile)` 算 `sqlite_master` 的结构哈希
（排除 `meta` 表）。**不参与重建判断**，只用于确认「两个库的结构是否一致」。

## 6. 已知不足

- 重建发生时**不告知用户**。正式版应该在重建前弹确认，或至少重建后提示。
  目前只在开发期发生（遗留库），所以暂缓。
- 迁移没有集成测试。`verifyMigrations` 只验证语法与 schema 一致性，
  实际数据搬迁没测。有真实用户数据后应该补。
