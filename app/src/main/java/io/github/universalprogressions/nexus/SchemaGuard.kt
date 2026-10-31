package io.github.universalprogressions.nexus

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * 数据库 schema 的兼容守卫。
 *
 * ## 正常路径：SQLDelight 迁移
 *
 * 今后所有 schema 变更都写成 `core/sqlite/src/main/sqldelight/.../migrations/<版本>.sqm`，
 * 由 SQLDelight 的 `migrate()` 自动执行，**不需要本类参与**。
 * 写法见 `docs/spec/schema-migration.md`。
 *
 * ## 本类只处理一种情况：开发期遗留库
 *
 * 在引入 `.sqm` 之前，schema 是直接改 `.sq` 的，`schema.version` 恒为 1。
 * 那些库的 `user_version` 是 1，但结构可能是**任何**一个历史版本。
 * SQLDelight 会认为「version 1 已经是最新」而不迁移，接着查询就 `no such column`。
 *
 * ## 为什么用 android.database 而不是 JDBC
 *
 * `java.sql.DriverManager` + `jdbc:sqlite:` 在 **Android 上不存在**
 * （那是 JVM 的驱动）。第一版用了它，`runCatching` 吞掉 `ClassNotFoundException`，
 * 读到的版本永远是 null，于是**每次启动都重建库** —— 实测踩过。
 *
 * `SQLiteDatabase.openDatabase` 是 Android 自带的，在 driver 创建之前就能用。
 *
 * 判断逻辑本身在 [SchemaDecision] 里，纯函数，可以脱离 Android 单测。
 */
object SchemaGuard {

    /**
     * 库是否需要重建。
     *
     * @param expectedVersion 当前 schema 的版本（`NexusDb.Schema.version`）。
     */
    fun needsRebuild(dbFile: File, expectedVersion: Long): Boolean {
        if (!dbFile.exists() || dbFile.length() == 0L) return false // 还没建

        return SchemaDecision.needsRebuild(
            storedVersion = readUserVersion(dbFile),
            expectedVersion = expectedVersion,
        )
    }

    /**
     * 读 SQLite 的 `user_version`；读不到返回 null。
     *
     * 用 `OPEN_READONLY`：这个检查只读，不该顺手创建或升级库。
     */
    fun readUserVersion(dbFile: File): Long? {
        if (!dbFile.exists()) return null

        return runCatching {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                db.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else null
                }
            }
        }.getOrNull()
    }

    /**
     * 库的结构指纹，用于**排查问题**。
     *
     * `meta` 表被排除在外 —— 它存的是元数据，不是业务结构。
     * 只有 `meta` 的库会返回 null。
     *
     * **它不参与「是否重建」的判断。**
     */
    fun structureFingerprint(dbFile: File): String? {
        if (!dbFile.exists()) return null

        return runCatching {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                db.rawQuery(
                    """
                    SELECT type, name, sql FROM sqlite_master
                    WHERE sql IS NOT NULL
                      AND name NOT LIKE 'sqlite_%'
                      AND name <> 'meta'
                    ORDER BY type, name
                    """.trimIndent(),
                    null,
                ).use { cursor ->
                    val sb = StringBuilder()
                    while (cursor.moveToNext()) {
                        sb.append(cursor.getString(0)).append('|')
                            .append(cursor.getString(1)).append('|')
                            .append(cursor.getString(2)).append('\n')
                    }
                    if (sb.isEmpty()) return@use null

                    java.security.MessageDigest.getInstance("SHA-256")
                        .digest(sb.toString().toByteArray())
                        .take(16)
                        .joinToString("") { "%02x".format(it) }
                }
            }
        }.getOrNull()
    }
}

/**
 * 「要不要重建」的**纯逻辑**。
 *
 * 抽出来是因为：读 `user_version` 需要 Android 的 SQLiteDatabase，
 * 但这套判断规则本身没有任何 Android 依赖 —— 放这里就能在 JVM 上单测。
 *
 * 这是数据安全相关代码：判错一次就是用户库被清。
 */
object SchemaDecision {

    /**
     * @param storedVersion 库里记录的 `user_version`；null 表示读不出来。
     * @param expectedVersion 当前 schema 版本。
     */
    fun needsRebuild(storedVersion: Long?, expectedVersion: Long): Boolean {
        // 读不出来 → 保守重建。
        // 注意：调用方**已经**排除了「文件不存在」，走到这里说明文件在但读不了，
        // 那基本就是损坏了。
        if (storedVersion == null) return true

        // 0 = 从没设置过。全新库或首次建库中途失败，重建没有意义。
        if (storedVersion == 0L) return false

        // 高于当前 → 降级安装，无法回退。
        // 等于或低于 → 结构可信 / SQLDelight 会迁移。
        return storedVersion > expectedVersion
    }
}
