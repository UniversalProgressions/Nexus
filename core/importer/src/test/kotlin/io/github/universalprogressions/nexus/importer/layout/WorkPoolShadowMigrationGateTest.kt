package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.util.Properties
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkPoolShadowMigrationGateTest {

    @Test
    fun `runs once and stores marker only after successful shadow migration`() {
        val root = Files.createTempDirectory("nexus-shadow-gate-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            db.works.insert(Work(id = workId, title = "post", kind = WorkKind.Standalone, createdAt = 1L))
            val file = File(root, "danbooru/ab/cd/post.jpg")
            file.parentFile.mkdirs()
            file.writeBytes("img".toByteArray())
            val assetId = IdFactory.random()
            db.assets.insert(
                Asset(
                    id = assetId,
                    contentHash = ContentHash(ByteArray(32) { 1 }),
                    indexedAt = 1L,
                    byteSize = file.length(),
                    fileSourceSite = "danbooru",
                ),
            )
            db.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "local",
                    path = file.absolutePath,
                    rootId = "shared",
                    size = file.length(),
                    mtimeSeconds = 1L,
                    kind = LocationKind.Managed,
                    isPrimary = true,
                ),
            )
            db.works.addAsset(workId, assetId)
            db.works.addSource(workId, site = "danbooru", sourceKind = "post", sourceId = "10")

            assertFalse(WorkPoolShadowMigrationGate.isDone(db))
            val first = WorkPoolShadowMigrationGate.runIfNeeded(db, root)
            assertNotNull(first)
            assertTrue(first!!.workSidecarFiles.isNotEmpty())
            assertTrue(WorkPoolShadowMigrationGate.isDone(db))
            assertNull(WorkPoolShadowMigrationGate.runIfNeeded(db, root))
            assertNotNull(db.works.findById(workId))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `finalization runs after shadow migration and removes Pool projection Work`() {
        val root = Files.createTempDirectory("nexus-shadow-finalize-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val dir = File(root, "gallery/ab/cd/$workId")
            db.works.insert(
                Work(
                    id = workId,
                    title = "illust",
                    kind = WorkKind.Sequence,
                    createdAt = 1L,
                ),
            )
            val p0 = insertAsset(db, dir, "p0.jpg", 1)
            val p1 = insertAsset(db, dir, "p1.jpg", 2)
            db.works.addAsset(workId, p0, position = 0)
            db.works.addAsset(workId, p1, position = 1)
            db.works.addSource(
                workId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = "100",
                metadataJson = """{"page_count":2}""",
            )

            assertFalse(WorkPoolShadowMigrationGate.isFinalized(db))
            assertNull(WorkPoolShadowMigrationGate.runFinalizationIfNeeded(db))
            assertTrue(db.works.findById(workId) != null)
            val shadow = WorkPoolShadowMigrationGate.runIfNeeded(db, root)!!
            assertTrue(shadow.plan.applicable)
            assertNotNull(db.works.findById(workId))

            val report = WorkPoolShadowMigrationGate.runFinalizationIfNeeded(db)!!

            assertTrue(report.blockers.toString(), report.verified)
            assertTrue(WorkPoolShadowMigrationGate.isFinalized(db))
            assertNull(db.works.findById(workId))
            assertNotNull(db.pools.findById(workId))
            assertEquals(2, db.pools.membersOf(workId).size)
            // v12 约束已安装：一个 Asset 不能被第二个 Work 占用，一个 Work 不能有两个 Asset。
            val workA = IdFactory.random()
            db.works.insert(Work(id = workA, title = "A", kind = WorkKind.Standalone, createdAt = 2L))
            db.works.addAsset(workA, p0)
            val workB = IdFactory.random()
            db.works.insert(Work(id = workB, title = "B", kind = WorkKind.Standalone, createdAt = 2L))
            db.works.addAsset(workB, p0)
            assertTrue("一个 Asset 不能被第二个 Work 占用", db.works.members(workB).isEmpty())
            val workC = IdFactory.random()
            db.works.insert(Work(id = workC, title = "C", kind = WorkKind.Standalone, createdAt = 2L))
            db.works.addAsset(workC, p1)
            db.works.addAsset(workC, p0)
            assertEquals(
                "一个 Work 不能被加入第二个 Asset",
                listOf(p1),
                db.works.members(workC).map { it.assetId },
            )
            assertNull(WorkPoolShadowMigrationGate.runFinalizationIfNeeded(db))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun insertAsset(
        db: NexusDatabase,
        dir: File,
        name: String,
        seed: Int,
    ) = IdFactory.random().also { assetId ->
        dir.mkdirs()
        val file = File(dir, name).apply { writeBytes("img$seed".toByteArray()) }
        db.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                byteSize = file.length(),
                fileSourceSite = "pixiv",
            ),
        )
        db.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "local",
                path = file.absolutePath,
                rootId = "shared",
                size = file.length(),
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
