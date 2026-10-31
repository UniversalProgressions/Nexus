package io.github.universalprogressions.nexus.sqlite.tools

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.common.tag.DanbooruTagCsv
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.util.Properties

/**
 * 构建期工具：把 schema + Danbooru 词表预编译成 SQLite 文件。
 *
 * 由 Gradle 任务 `:core:sqlite:generateVocabularyDb` 调用。
 *
 * ## 为什么在构建期做
 *
 * 真机实测启动时导入 12.7 万 tag 需 44 秒。预编译后 App 首次启动只需
 * 把文件从 assets 拷到私有目录，是百毫秒级。
 *
 * ## 产物内容
 *
 * - 完整 schema（与 `.sq` 完全一致，由 SQLDelight 生成）；
 * - `tag` / `tag_alias` 填满；
 * - `meta.tag_vocabulary_version` 写上版本号，运行时据此判断是否需要重导；
 * - **不写任何 `asset` / `tagging`** —— 那些是用户数据，必须从零开始。
 *
 * ## 幂等
 *
 * 每次运行都删掉旧输出、从零构建。不做增量 ——
 * 构建期几秒钟的代价不值得引入增量逻辑的复杂度。
 */
fun main(args: Array<String>) {
    require(args.size >= 3) {
        "usage: VocabularyDbGenerator <csv-path> <output-db-path> <vocabulary-version>"
    }

    val csvFile = File(args[0])
    val outputFile = File(args[1])
    val version = args[2]

    require(csvFile.exists()) { "CSV not found: ${csvFile.absolutePath}" }

    outputFile.parentFile?.mkdirs()
    if (outputFile.exists()) {
        check(outputFile.delete()) { "cannot delete existing ${outputFile.absolutePath}" }
    }

    val started = System.currentTimeMillis()
    var inserted = 0L
    var aliases = 0L
    var skipped = 0

    val driver = JdbcSqliteDriver(
        "jdbc:sqlite:${outputFile.absolutePath}",
        Properties(),
        NexusDb.Schema,
    )

    try {
        // 与运行时一致的连接参数（docs/database.md §3）
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)

        val db = NexusDb(driver)
        val parser = DanbooruTagCsv { _, _, _ -> skipped++ }

        // 整个导入一个事务 —— 构建期没有崩溃恢复需求，速度优先
        db.transaction {
            csvFile.bufferedReader().use { reader ->
                parser.parse(reader).forEach { raw ->
                    val normalized = IdFactory.normalizeTagName(raw.name)
                    val id = IdFactory.forTagName(raw.name).toByteArray()

                    db.tagQueries.insertTagIfAbsent(
                        id,
                        normalized,
                        raw.category.wireName,
                        raw.postCount,
                        0L,
                    )
                    inserted++

                    raw.aliases.forEach { alias ->
                        val normalizedAlias = alias.trim().lowercase()
                        if (normalizedAlias.isNotEmpty() && normalizedAlias != normalized) {
                            db.tagQueries.insertOrReplaceAlias(normalizedAlias, id)
                            aliases++
                        }
                    }
                }
            }

            // 版本标记：运行时据此判断是否需要重导词表
            db.metaQueries.upsertMeta("tag_vocabulary_version", version)
        }

        // 压实到单个文件
        driver.execute(null, "VACUUM", 0)
    } finally {
        driver.close()
    }

    // 万一有 WAL 旁文件，产物只要主文件
    File("${outputFile.path}-wal").delete()
    File("${outputFile.path}-shm").delete()

    check(outputFile.length() > 0) { "generated db is empty" }

    val elapsed = System.currentTimeMillis() - started
    println(
        "generateVocabularyDb: $inserted tags, $aliases aliases, $skipped skipped, " +
            "version=$version, ${outputFile.length() / 1024} KB, ${elapsed} ms",
    )
}
