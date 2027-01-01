package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 真实库副本上的迁移彩排。
 *
 * 平时自动跳过；彩排时通过环境变量运行：
 * - NEXUS_REHEARSAL_DB：已经复制到本机的 nexus.db 路径（绝不要指向设备上的文件）；
 * - NEXUS_REHEARSAL_LIBRARY：本机临时库根，DB 内的媒体路径必须先指向这个目录；
 * - NEXUS_REHEARSAL_REPORT：可选，写入一份文本报告。
 *
 * 步骤：SQLDelight 从当前旧版本升级 → 影子 Pool/Work sidecar 迁移 → 最终化清理 →
 * 校验 work_asset 唯一约束 → 在副本上试建 v12 的两个唯一索引。
 */
class MigrationRehearsalTest {

    @Test
    fun `rehearse Work Pool migration on a real database copy`() {
        val dbPath = System.getenv("NEXUS_REHEARSAL_DB")
        val libraryPath = System.getenv("NEXUS_REHEARSAL_LIBRARY")
        assumeTrue(
            "未设置 NEXUS_REHEARSAL_DB / NEXUS_REHEARSAL_LIBRARY，跳过真实库彩排",
            !dbPath.isNullOrBlank() && !libraryPath.isNullOrBlank(),
        )
        requireNotNull(dbPath)
        requireNotNull(libraryPath)
        val libraryRoot = File(libraryPath)
        if (!libraryRoot.isDirectory && !libraryRoot.mkdirs()) {
            error("无法创建彩排库根：$libraryPath")
        }

        val report = StringBuilder()
        fun line(text: String) {
            report.appendLine(text)
        }

        val driver = JdbcSqliteDriver(
            "jdbc:sqlite:${dbPath.replace('\\', '/')}",
            Properties(),
            NexusDb.Schema,
        )
        try {
            driver.execute(null, "PRAGMA foreign_keys = ON", 0)
            val db = NexusDatabase(driver)
            val now = 1_800_000_000_000L
            val worksBefore = db.works.all().size
            val assetsBefore = db.assets.count()
            line("db=$dbPath")
            line("library=$libraryPath")
            line("works_before=$worksBefore")
            line("assets_before=$assetsBefore")

            val plan = LegacyWorkMigrationPlanner(db).plan(now)
            line("plan_applicable=${plan.applicable}")
            line("plan_works=${plan.works.size}")
            line("plan_pools=${plan.pools.size}")
            line("plan_blockers=${plan.blockers.size}")
            plan.blockers.take(20).forEach {
                line("blocker=${it.workId?.asUuidString() ?: "-"}: ${it.message}")
            }
            assertTrue("规划存在阻塞：${plan.blockers}", plan.applicable)

            val outcome = LegacyWorkPoolMigrationRunner(db).run(libraryRoot, now)
            line("applied_pools=${outcome.applied?.appliedPools}")
            line("skipped_pools=${outcome.applied?.skippedExistingPools}")
            line("pool_sidecars=${outcome.sidecarFiles.size}")
            line("work_sidecars=${outcome.workSidecarFiles.size}")
            line("sidecar_errors=${outcome.sidecarErrors.size}")
            line("work_sidecar_errors=${outcome.workSidecarErrors.size}")
            outcome.sidecarErrors.take(10).forEach { line("sidecar_error=$it") }
            outcome.workSidecarErrors.take(10).forEach { line("work_sidecar_error=$it") }
            assertTrue(outcome.sidecarErrors.toString(), outcome.sidecarErrors.isEmpty())
            assertTrue(outcome.workSidecarErrors.toString(), outcome.workSidecarErrors.isEmpty())

            val analysis = WorkAssetFinalizer(db).analyze(now)
            line("finalizer_ready=${analysis.ready}")
            line("legacy_pool_works=${analysis.legacyPoolWorkIds.size}")
            line("retained_works=${analysis.retainedWorkIds.size}")
            line("finalizer_blockers=${analysis.blockers.size}")
            analysis.blockers.take(20).forEach { line("finalizer_blocker=$it") }
            assertTrue("最终化阻塞：${analysis.blockers}", analysis.ready)

            val finalized = WorkAssetFinalizer(db).finalize(now)
            line("removed_works=${finalized.removedWorks}")
            line("merged_taggings=${finalized.mergedTaggings}")
            line("merged_user_artists=${finalized.mergedUserArtists}")
            line("merged_notes=${finalized.mergedNotes}")
            line("verified=${finalized.verified}")
            assertTrue(finalized.blockers.toString(), finalized.verified)
            assertEquals(plan.pools.size, finalized.removedWorks)
            assertEquals(plan.works.size, db.works.all().size)
            assertEquals(assetsBefore, db.assets.count())
            assertEquals(plan.pools.size, db.pools.allIds().size)
            assertTrue(WorkAssetFinalizer(db).constraintViolations().isEmpty())

            val unique = runCatching {
                driver.execute(
                    null,
                    "CREATE UNIQUE INDEX IF NOT EXISTS rehearsal_work_asset_one_work " +
                        "ON work_asset(work_id)",
                    0,
                )
                driver.execute(
                    null,
                    "CREATE UNIQUE INDEX IF NOT EXISTS rehearsal_work_asset_one_asset " +
                        "ON work_asset(asset_id)",
                    0,
                )
            }
            line("v12_unique_indexes=${unique.isSuccess}")
            unique.exceptionOrNull()?.let { line("v12_unique_error=${it.message}") }
            assertTrue(unique.toString(), unique.isSuccess)
            line("works_after=${db.works.all().size}")
            line("assets_after=${db.assets.count()}")
            line("pools_after=${db.pools.allIds().size}")
        } finally {
            System.getenv("NEXUS_REHEARSAL_REPORT")
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it).writeText(report.toString(), Charsets.UTF_8) }
            println(report)
            driver.close()
        }
    }
}
