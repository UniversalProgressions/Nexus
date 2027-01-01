package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import java.io.File

/**
 * 旧库影子迁移的编排入口：规划 → 写新 Pool 表 → 写来源 Pool v4 sidecar。
 *
 * 不改旧 Work 表，不删除旧 sidecar；规划有阻塞项时完全不写。单个 Pool 的 sidecar
 * 写入失败会进入报告，不回滚已经写入的数据库行（可由重试补写）。
 */
class LegacyWorkPoolMigrationRunner(private val database: NexusDatabase) {

    data class Outcome(
        val plan: LegacyWorkMigrationPlanner.Plan,
        val applied: LegacyWorkMigrationApplier.Report?,
        val sidecarFiles: List<String> = emptyList(),
        val sidecarErrors: List<String> = emptyList(),
    )

    fun run(
        libraryRoot: File,
        now: Long = System.currentTimeMillis(),
    ): Outcome {
        val plan = LegacyWorkMigrationPlanner(database).plan(now)
        if (!plan.applicable) {
            return Outcome(plan = plan, applied = null)
        }
        val applied = LegacyWorkMigrationApplier(database).apply(plan)
        val sidecars = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val writer = PoolSidecarV4Writer(database)
        plan.pools.forEach { pool ->
            runCatching {
                writer.write(pool.id, libraryRoot)
            }.onSuccess {
                sidecars += it.absolutePath
            }.onFailure {
                errors += "${pool.id.asUuidString()}: ${it.message ?: it::class.simpleName}"
            }
        }
        return Outcome(plan, applied, sidecars, errors)
    }
}
