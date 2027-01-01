package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyWorkPoolMigrationRunnerTest {

    @Test
    fun `writes v4 Work sidecar for a single image Danbooru post`() {
        val root = Files.createTempDirectory("nexus-legacy-work-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            db.works.insert(
                Work(id = workId, title = "post", kind = WorkKind.Standalone, createdAt = 1L),
            )
            val asset = insertAsset(db, File(root, "danbooru/ab/cd"), "post.jpg", 1, "danbooru")
            db.works.addAsset(workId, asset)
            db.works.addSource(workId, site = "danbooru", sourceKind = "post", sourceId = "10")

            val outcome = LegacyWorkPoolMigrationRunner(db).run(root, now = 100L)

            assertTrue(outcome.plan.applicable)
            assertTrue(outcome.plan.pools.isEmpty())
            assertEquals(1, outcome.plan.works.size)
            assertEquals(1, outcome.workSidecarFiles.size)
            assertTrue(outcome.workSidecarErrors.isEmpty())
            val file = File(root, "danbooru/ab/cd/post.jpg.nexus-work.json")
            assertTrue(file.isFile)
            val decoded = WorkSidecarV4.decodeOrNull(file.readText(Charsets.UTF_8))!!
            assertEquals(workId.asUuidString(), decoded.work.id)
            assertEquals("10", decoded.sources.single().sourceId)
            assertTrue(db.works.findById(workId) != null)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `local multi image Work migrates to DB-only user Pool without sidecar`() {
        val root = Files.createTempDirectory("nexus-legacy-local-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val workDir = File(root, "imports/group")
            db.works.insert(
                Work(id = workId, title = "local", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val p0 = insertAsset(db, workDir, "p0.jpg", 1, site = "local")
            val p1 = insertAsset(db, workDir, "p1.jpg", 2, site = "local")
            db.works.addAsset(workId, p0, position = 0)
            db.works.addAsset(workId, p1, position = 1)

            val outcome = LegacyWorkPoolMigrationRunner(db).run(root, now = 100L)

            assertTrue(outcome.plan.applicable)
            assertEquals(1, outcome.applied!!.appliedPools)
            assertTrue(outcome.sidecarFiles.isEmpty())
            assertTrue(outcome.sidecarErrors.isEmpty())
            val pool = db.pools.findById(workId)!!
            assertEquals(io.github.universalprogressions.nexus.model.PoolKind.LocalCollection, pool.kind)
            assertEquals(io.github.universalprogressions.nexus.model.PoolAuthority.User, pool.authority)
            assertEquals(listOf(p0, p1), db.pools.membersOf(workId).map { it.assetId })
            assertNull(pool.sidecarPath)
            assertFalse(File(workDir, ".nexus-pool.json").exists())
            assertTrue("旧 Work 在最终化前保留", db.works.findById(workId) != null)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `plans applies and writes v4 Pool sidecar without deleting old Work`() {
        val root = Files.createTempDirectory("nexus-legacy-pool-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val workDir = File(root, "gallery/a1/b2/$workId")
            workDir.mkdirs()
            db.works.insert(
                Work(id = workId, title = "old illust", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val p0 = insertAsset(db, workDir, "p0.jpg", 1)
            val p1 = insertAsset(db, workDir, "p1.jpg", 2)
            db.works.addAsset(workId, p0, position = 0)
            db.works.addAsset(workId, p1, position = 1)
            db.works.addSource(
                workId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = "123",
                metadataJson = """{"page_count":2}""",
            )
            val tag = db.tags.resolveOrCreate("待临摹", "general")!!
            db.taggings.upsert(
                Tagging(TagTargetKind.Work, workId, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
            )

            val runner = LegacyWorkPoolMigrationRunner(db)
            val first = runner.run(root, now = 100L)

            assertTrue(first.plan.applicable)
            assertEquals(1, first.applied!!.appliedPools)
            assertEquals(1, first.sidecarFiles.size)
            assertTrue(first.sidecarErrors.isEmpty())
            val sidecar = File(workDir, ".nexus-pool.json")
            assertTrue(sidecar.isFile)
            val decoded = PoolSidecarV4.decodeOrNull(sidecar.readText(Charsets.UTF_8))!!
            assertEquals(workId.asUuidString(), decoded.pool.id)
            assertEquals(listOf("p0.jpg", "p1.jpg"), decoded.members.map { it.name })
            assertFalse("user tags must stay out of Pool sidecar", "待临摹" in sidecar.readText())
            assertTrue("old Work stays for the old UI", db.works.findById(workId) != null)
            assertNull("old sidecar path is not deleted", db.works.findById(workId)!!.sidecarPath)

            val second = runner.run(root, now = 101L)
            assertEquals(0, second.applied!!.appliedPools)
            assertEquals(1, second.applied!!.skippedExistingPools)
            assertEquals(1, second.sidecarFiles.size)
            assertEquals(listOf(p0, p1), db.pools.membersOf(workId).map { it.assetId })
        } finally {
            root.deleteRecursively()
        }
    }

    private fun insertAsset(
        db: NexusDatabase,
        dir: File,
        name: String,
        seed: Int,
        site: String = "pixiv",
    ): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        dir.mkdirs()
        val file = File(dir, name)
        file.writeBytes("img$seed".toByteArray())
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                byteSize = file.length(),
                fileSourceSite = site,
            ),
        )
        db.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = id,
                deviceId = "local",
                path = file.absolutePath,
                rootId = "shared",
                size = file.length(),
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )
        return id
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
