package io.github.universalprogressions.nexus.storage

import io.github.universalprogressions.nexus.database.NexusDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Doctor：检查库的一致性。
 *
 * 见 `docs/spec/audit-doctor.md` §2。
 *
 * ## 设计原则
 *
 * - **只报告，不修复**。修复是需要用户确认的独立动作。
 * - **不删任何东西**。检查是只读的。
 * - 一个检查失败不影响其他检查 —— 单项抛异常时记成「未知」，继续下一项。
 */
class DoctorChecker(private val database: NexusDatabase) {

    /** 一条检查结果。 */
    data class Finding(
        val check: Check,
        /** 命中数量。 */
        val count: Long,
        /** 示例（最多几行），供用户判断是不是真的有问题。 */
        val samples: List<String> = emptyList(),
    ) {
        val isClean: Boolean get() = count == 0L
    }

    /**
     * 检查项。
     *
     * @param blocking 是否影响正常使用。界面按这个分严重级别。
     */
    enum class Check(val title: String, val explanation: String, val blocking: Boolean) {
        OrphanAssets(
            title = "孤儿图片",
            explanation = "库里有记录，但没有任何文件位置。可能是文件被移走或导入中途失败。",
            blocking = false,
        ),
        MissingLocations(
            title = "文件不见了",
            explanation = "库里有记录，但磁盘上找不到文件。可能被别的工具删了。",
            blocking = false,
        ),
        AssetsWithoutPrimary(
            title = "缺少主路径",
            explanation = "有可用的文件，但没有标记出「用哪个来展示」。会影响封面与排序。",
            blocking = true,
        ),
        DanglingTaggings(
            title = "悬空标签",
            explanation = "标签挂在一个已经不存在的图片或作品上。搜索时会读到坏数据。",
            blocking = true,
        ),
        EmptyWorks(
            title = "空作品",
            explanation = "作品没有任何成员。可以删除，也可能只是导入没做完。",
            blocking = false,
        ),
        SelfParentedWorks(
            title = "自己当父作品",
            explanation = "作品的父作品是它自己，会造成死循环。",
            blocking = true,
        ),
        DuplicateLocations(
            title = "重复路径",
            explanation = "同一路径在库里出现了多次。正常不应该发生。",
            blocking = true,
        ),
    }

    /** 全部检查的结果。 */
    data class Report(
        val findings: List<Finding>,
        val assets: Long,
        val locations: Long,
        val taggings: Long,
        val elapsedMillis: Long,
    ) {
        val problems: List<Finding> get() = findings.filter { !it.isClean }
        val clean: Boolean get() = problems.isEmpty()

        /** 有阻塞性问题 —— 库处于不一致状态，建议恢复或重建。 */
        val hasBlockingProblem: Boolean get() = problems.any { it.check.blocking }
    }

    suspend fun check(): Report = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val queries = database.db.doctorQueries

        fun run(check: Check, block: () -> Finding): Finding =
            runCatching(block).getOrElse {
                // 单项失败不中断：记成 0 条，但把异常写进示例里让人能看到
                Finding(check, 0, listOf("检查本身失败：${it.message}"))
            }

        val findings = listOf(
            run(Check.OrphanAssets) {
                Finding(
                    Check.OrphanAssets,
                    queries.countOrphanAssets().executeAsOne(),
                    queries.selectOrphanAssets(5).executeAsList().map { row ->
                        "${row.media_kind} · ${row.byte_size} 字节"
                    },
                )
            },
            run(Check.MissingLocations) {
                Finding(
                    Check.MissingLocations,
                    queries.countMissingLocations().executeAsOne(),
                    queries.selectMissingLocations(5).executeAsList().map { row ->
                        row.path.substringAfterLast('/')
                    },
                )
            },
            run(Check.AssetsWithoutPrimary) {
                Finding(
                    Check.AssetsWithoutPrimary,
                    queries.countAssetsWithoutPrimary().executeAsOne(),
                )
            },
            run(Check.DanglingTaggings) {
                Finding(
                    Check.DanglingTaggings,
                    queries.countDanglingTaggings().executeAsOne(),
                )
            },
            run(Check.EmptyWorks) {
                Finding(Check.EmptyWorks, queries.countEmptyWorks().executeAsOne())
            },
            run(Check.SelfParentedWorks) {
                Finding(Check.SelfParentedWorks, queries.countSelfParentedWorks().executeAsOne())
            },
            run(Check.DuplicateLocations) {
                Finding(Check.DuplicateLocations, queries.countDuplicateLocations().executeAsOne())
            },
        )

        Report(
            findings = findings,
            assets = queries.countAllAssets().executeAsOne(),
            locations = queries.countAllLocations().executeAsOne(),
            taggings = queries.countAllTaggings().executeAsOne(),
            elapsedMillis = System.currentTimeMillis() - started,
        )
    }
}
