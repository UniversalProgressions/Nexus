package io.github.universalprogressions.nexus

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * 数据库 schema 的兼容守卫。
 *
 * ## 现在靠 `user_version`，不再靠结构指纹
 *
 * 引入 `.sqm` 迁移之后（见 `docs/spec/schema-migration.md`），
 * SQLDelight 的 `schema.version` 会随迁移文件数量增长，
 * `AndroidSqliteDriver` 自己会按 `user_version` 跑迁移。
 *
 * 所以这里只判断一件事：**库的版本是不是比代码还新**。
 * 那种情况（降级安装）SQLDelight 无法回退，只能重建。
 *
 * 以前那套「算 `sqlite_master` 结构指纹、不一致就重建」的机制已经删除。
 * 它会让**每一次合法的 schema 变更都清空用户数据**，而且两个连接读写 WAL
 * 的时机差异会导致「读不到指纹 → 判定陈旧 → 又重建」的死循环
 * （真机验证时踩到，见 storage-layout.md §11.1）。
 *
 * ## 为什么用 android.database 而不是 JDBC
 *
 * `java.sql.DriverManager` + `jdbc:sqlite:` 在 **Android 上不存在**
 * （那是 JVM 的驱动）。踩过一次：`runCatching` 吞掉 `ClassNotFoundException`，
 * 读到的版本永远是 null，于是**每次启动都重建库**。
 *
 * `SQLiteDatabase.openDatabase` 是 Android 自带的，在 driver 创建之前就能用 ——
 * 而这恰恰是这个检查需要的时机。
 *
 * ## ⚠️ 这个类里的失败必须能观测到
 *
 * 踩过两次同一个坑，两次都是「失败被当成没有数据」：
 *
 * 1. JDBC driver 不存在 → 异常被 `runCatching` 吞掉 → 版本读成 null；
 * 2. 用 `OPEN_READONLY` 读指纹 → 不会回放 WAL → 读到 null。
 *
 * 写这一类代码时：读失败 **不等于**「没有数据」，
 * 未提交到主库的 WAL 内容必须能被读到（这里用 `OPEN_READWRITE`）。
 */
object SchemaGuard {

    /**
     * 库文件是否需要**删除重建**。
     *
     * 只有一种情况需要：库的版本**高于**代码版本（降级安装）。
     * 其他情况都交给 SQLDelight 的 `.sqm` 迁移。
     *
     * @param expectedVersion 当前代码的 schema 版本（= `.sqm` 文件数 + 1）。
     */
    fun isStale(dbFile: File, expectedVersion: Long): Boolean {
        if (!dbFile.exists() || dbFile.length() == 0L) return false // 还没建

        val stored = readUserVersion(dbFile)
        return SchemaDecision.needsRebuild(stored, expectedVersion)
    }

    /**
     * 读库的 `user_version`；读不出来返回 `null`（视为损坏）。
     *
     * ## 为什么用 `OPEN_READWRITE`
     *
     * 库开了 WAL。`user_version` 在 WAL 里还没 checkpoint 时，
     * `OPEN_READONLY` 在部分实现上不会回放 WAL，读到 0 —— 会被误判成
     * 「全新库」。`OPEN_READWRITE` 会触发 WAL 恢复。
     *
     * 这不是写操作，只是打开模式不同。
     */
    fun readUserVersion(dbFile: File): Long? {
        if (!dbFile.exists()) return null

        return runCatching {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { db ->
                db.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else null
                }
            }
        }.getOrNull()
    }

    /**
     * 算库的结构指纹。
     *
     * **不再参与重建判断**（那件事交给 `user_version` + `.sqm`）。
     * 保留它只是为了排查：「两个库的结构到底一不一样」。
     *
     * 只看表和索引的定义，跳过 `sqlite_%` 内部对象与 `meta` 自己。
     */
    fun structureFingerprint(dbFile: File): String? {
        if (!dbFile.exists()) return null

        return runCatching {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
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
