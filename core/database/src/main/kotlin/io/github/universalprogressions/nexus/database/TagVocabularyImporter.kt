package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.tag.DanbooruTagCsv
import io.github.universalprogressions.nexus.model.TagVocabularyImport
import java.io.BufferedReader

/**
 * 把内置的 Danbooru tag CSV 导入数据库。
 *
 * ## 为什么会重复导入
 *
 * CSV 随 APK 更新，所以「导入过没有」不能只看有没有数据，要看**导的是哪一版**。
 * 版本标记写在 `meta` 表里（[VERSION_KEY]），值是 CSV 的标识
 * （通常是文件名里的日期）。
 *
 * ## 幂等
 *
 * 重复导入同一版不会产生重复 tag：
 * - tag 先 `INSERT OR IGNORE`（保住已有 ID 与它被 tagging 引用的关系），
 *   再 `UPDATE` 统计字段；
 * - 别名直接 REPLACE（别名没有东西引用它）。
 *
 * **不能用 INSERT OR REPLACE 写 tag** —— 它先 DELETE 再 INSERT，
 * 外键 cascade 会把引用这个 tag 的 tagging 行一起删掉。
 *
 * @param database 目标库。
 * @param clock 时间源，测试可注入。
 */
class TagVocabularyImporter(
    private val database: NexusDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * 导入结果。
     *
     * @param inserted 新增的 tag 数。
     * @param updated 已存在、只更新了统计字段的 tag 数。
     * @param aliases 写入的别名数。
     * @param skippedRows 解析失败的 CSV 行数。**非零不代表失败**，
     *   只是提示 CSV 里有格式异常的行。
     * @param elapsedMillis 耗时，用于观察首次启动的导入开销。
     */
    data class Result(
        val inserted: Long,
        val updated: Long,
        val aliases: Long,
        val skippedRows: Int,
        val elapsedMillis: Long,
        val version: String,
    ) {
        val total: Long get() = inserted + updated
    }

    /**
     * 是否需要导入。
     *
     * 版本不一致就重导 —— 这样可以「补上新增的 tag」，而不是整表重建。
     */
    fun needsImport(version: String): Boolean =
        database.db.metaQueries
            .selectMeta(VERSION_KEY)
            .executeAsOneOrNull() != version

    /**
     * 执行导入。
     *
     * 整个导入在**一个事务**里跑：中途失败会整体回滚，不会留下半套词表。
     * 调用方负责关闭 [reader]。
     *
     * 性能：12.7 万行在 JVM 上解析约 100 ms，插入预计几百毫秒到数秒。
     * 首次启动可以同步做，不需要后台任务（见 docs/spec/tag-vocabulary.md §2）。
     */
    fun import(reader: BufferedReader, version: String): Result {
        val started = clock()

        var inserted = 0L
        var updated = 0L
        var aliases = 0L
        var skipped = 0

        val tags = database.tags

        database.inTransaction {
            val parser = DanbooruTagCsv { _, _, _ -> skipped++ }

            parser.parse(reader).forEach { raw ->
                val imported = TagVocabularyImport.from(raw)
                val tag = imported.tag

                // 先尝试插入。成功 = 新 tag；失败（名字冲突）= 已存在。
                //
                // 不要「先 findByName 再决定插还是改」：那是 12.7 万次额外 SELECT。
                // 用 changes() 拿影响行数，一次语句同时完成判断与写入。
                val affected = tags.insertIfAbsent(tag)
                if (affected == 1L) {
                    inserted++
                } else {
                    // 已存在：只更新统计字段，保留原 id（及其 tagging 引用）
                    tags.updateStats(
                        name = tag.name,
                        category = tag.category.wireName,
                        postCount = tag.postCount,
                    )
                    updated++
                }

                // 别名总是在插入/更新**之后**写，此时 owner 一定存在。
                // owner id 由名字确定性生成，所以不需要回查。
                imported.aliases.forEach { alias ->
                    tags.putAlias(alias, tag.id)
                    aliases++
                }
            }

            database.db.metaQueries.upsertMeta(VERSION_KEY, version)
        }

        return Result(
            inserted = inserted,
            updated = updated,
            aliases = aliases,
            skippedRows = skipped,
            elapsedMillis = clock() - started,
            version = version,
        )
    }

    companion object {
        /** meta 表里记录词表版本的键。 */
        const val VERSION_KEY = "tag_vocabulary_version"
    }
}
