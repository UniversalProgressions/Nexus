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
    const val FINALIZED_KEY = "work_pool_finalization_v1"
    private const val DONE = "done"

    fun isDone(database: NexusDatabase): Boolean =
        database.db.metaQueries.selectMeta(META_KEY).executeAsOneOrNull() == DONE

    fun isFinalized(database: NexusDatabase): Boolean =
        database.db.metaQueries.selectMeta(FINALIZED_KEY).executeAsOneOrNull() == DONE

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

    /**
     * 影子迁移完成后的第二阶段：删除已迁成 Pool 的旧 Work 投影，并校验 work_asset
     * 约束。只有在影子迁移完成且最终化验证通过时才能标记完成；不修改磁盘文件。
     */
    fun runFinalizationIfNeeded(
        database: NexusDatabase,
        now: Long = System.currentTimeMillis(),
    ): WorkAssetFinalizer.Report? {
        if (isFinalized(database)) {
            WorkAssetConstraintBackfill.ensureIndexes(database)
            return null
        }
        if (!isDone(database)) return null
        val report = WorkAssetFinalizer(database).finalize(now)
        if (report.verified) {
            WorkAssetConstraintBackfill.ensureIndexes(database)
            database.db.metaQueries.upsertMeta(FINALIZED_KEY, DONE)
        }
        return report
    }
}

/**
 * 在最终化之后安装 Work↔Asset 的数据库唯一约束。
 *
 * 使用唯一索引而不是重建表，避免 SQLDelight 迁移在旧多成员 Work 清理前执行失败；
 * 调用方必须先确认最终化/约束检查通过。
 */
object WorkAssetConstraintBackfill {

    fun ensureIndexes(database: NexusDatabase) {
        database.driver.execute(
            null,
            "CREATE UNIQUE INDEX IF NOT EXISTS work_asset_one_work ON work_asset(work_id)",
            0,
        )
        database.driver.execute(
            null,
            "CREATE UNIQUE INDEX IF NOT EXISTS work_asset_one_asset ON work_asset(asset_id)",
            0,
        )
    }
}
