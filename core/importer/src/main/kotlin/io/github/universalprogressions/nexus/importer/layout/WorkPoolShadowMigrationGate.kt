package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import java.io.File

/**
 * 启动时运行一次的 Work/Pool 影子迁移门。
 *
 * 只有规划无阻塞、数据库应用完成、且所有 Work/Pool v4 sidecar 写入无错误时才写完成
 * 标记。失败或阻塞不会删除旧数据，也不会标记完成；下次启动可重试。
 */
object WorkPoolShadowMigrationGate {

    const val META_KEY = "work_pool_shadow_migration_v1"
    private const val DONE = "done"

    fun isDone(database: NexusDatabase): Boolean =
        database.db.metaQueries.selectMeta(META_KEY).executeAsOneOrNull() == DONE

    fun runIfNeeded(
        database: NexusDatabase,
        libraryRoot: File,
        now: Long = System.currentTimeMillis(),
    ): LegacyWorkPoolMigrationRunner.Outcome? {
        if (isDone(database)) return null
        val outcome = LegacyWorkPoolMigrationRunner(database).run(libraryRoot, now)
        if (outcome.plan.applicable &&
            outcome.applied != null &&
            outcome.applied.missingLegacyWorks.isEmpty() &&
            outcome.sidecarErrors.isEmpty() &&
            outcome.workSidecarErrors.isEmpty()
        ) {
            database.db.metaQueries.upsertMeta(META_KEY, DONE)
        }
        return outcome
    }
}
