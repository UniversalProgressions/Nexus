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

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
