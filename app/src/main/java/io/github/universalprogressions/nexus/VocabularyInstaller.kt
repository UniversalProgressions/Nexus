package io.github.universalprogressions.nexus

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * 词表自愈：迁移把 `tag` / `tag_alias` DROP 掉之后，把它们从内置预编译库补回来。
 *
 * ## 为什么需要它
 *
 * 词表（约 12.7 万行）是**构建期**预编译进 `nexus-preset.db`、首次启动整体拷贝过去的。
 * 而 [io.github.universalprogressions.nexus.database.PresetDatabase.installIfNeeded]
 * 的策略是「目标已存在就什么都不做」—— 于是 `.sqm` 迁移里的 `DROP TABLE tag`
 * 会留下一个**永久没有词表**的库，而且完全没有症状：
 * 应用照常启动、作品照常显示，只是 `tags.resolve(name)` 全部返回 null，
 * 标签被一条条跳过，标签筛选/补全/计数全在空转。真机上就是这么坏的。
 *
 * ## 为什么不用 SQLDelight 的 driver
 *
 * `ATTACH` 是**连接级**的：附着之后，同一个连接才看得见 `preset.tag`。
 * 先在 SQLDelight driver 上 ATTACH、再走它的 `transaction {}`，会切到另一个连接，
 * 报 `no such database: preset`（实测过）。
 * `android.database.sqlite.SQLiteDatabase` 只有一个连接，`ATTACH` 与后续语句同源，
 * 所以这里用它，并且**必须在创建 driver 之前**跑完（避免两个句柄同时打开库文件）。
 *
 * ## 判定信号
 *
 * `meta.tag_vocabulary_version`：预编译库写它，迁移不会。
 * 它缺失 ⇒ 这个库不是从预编译库来的 ⇒ 需要补。
 */
object VocabularyInstaller {

    /** 词表版本所在的 meta 键，与 `VocabularyDbGenerator` 写入的一致。 */
    const val VERSION_KEY = "tag_vocabulary_version"

    /** 这个库需不需要补词表。 */
    fun needsRepair(dbFile: File): Boolean {
        if (!dbFile.exists() || dbFile.length() == 0L) return false

        return runCatching {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { db ->
                db.rawQuery(
                    "SELECT meta_value FROM meta WHERE meta_key = ?",
                    arrayOf(VERSION_KEY),
                ).use { cursor -> !cursor.moveToFirst() }
            }
        }// 读不出来 ≠ 缺词表。读失败时不要乱修，交给别的机制。
            .getOrDefault(false)
    }

    /**
     * 从预编译库把词表补进来。用户数据一行不动。
     *
     * @return true 表示确实补进了标签。**只有真的补进了才写版本标记**，
     *   否则下次启动会重试（预编译库损坏时不能把失败标记成成功）。
     */
    fun repair(dbFile: File, presetFile: File): Boolean {
        val db = SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        try {
            // ATTACH 不接受事务、也不能和后续语句分连接，所以显式开、显式关。
            val escaped = presetFile.absolutePath.replace("'", "''")
            db.execSQL("ATTACH DATABASE '$escaped' AS preset")
            try {
                var inserted = 0L
                // 12 万行必须在一个事务里，否则每条语句各自提交，慢到不可用。
                db.beginTransaction()
                try {
                    // 列顺序两边一致（同一份 `.sqm` 建的），`SELECT *` 是安全的。
                    db.execSQL("INSERT OR IGNORE INTO tag SELECT * FROM preset.tag")
                    db.execSQL("INSERT OR IGNORE INTO tag_alias SELECT * FROM preset.tag_alias")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }

                db.rawQuery("SELECT COUNT(*) FROM tag", null).use { cursor ->
                    if (cursor.moveToFirst()) inserted = cursor.getLong(0)
                }
                if (inserted <= 0L) return false

                // 版本标记一起搬过来，下次启动就不会再触发补写。
                db.execSQL(
                    "INSERT OR REPLACE INTO meta(meta_key, meta_value) " +
                        "SELECT meta_key, meta_value FROM preset.meta WHERE meta_key = '$VERSION_KEY'",
                )
                return true
            } finally {
                runCatching { db.execSQL("DETACH DATABASE preset") }
            }
        } finally {
            db.close()
        }
    }
}
