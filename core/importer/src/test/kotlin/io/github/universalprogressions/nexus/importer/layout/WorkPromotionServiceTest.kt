package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkPromotionServiceTest {

    @Test
    fun `promotes bare Asset with DB Work and v4 sidecar next to image`() {
        val root = Files.createTempDirectory("nexus-work-promotion-").toFile()
        try {
            val db = newDatabase()
            val assetId = insertAsset(db)
            val image = File(root, "page 01.jpg")
            image.writeBytes(byteArrayOf(1, 2, 3))
            db.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "local",
                    path = image.absolutePath,
                    rootId = "root",
                    size = 3L,
                    mtimeSeconds = 1L,
                    kind = LocationKind.Managed,
                    isPrimary = true,
                ),
            )

            val workId = WorkPromotionService(db).promote(assetId, now = 123L)

            assertNotNull(db.works.findById(workId))
            assertEquals(listOf(assetId), db.works.members(workId).map { it.assetId })
            val sidecar = File(root, "page 01.jpg.nexus-work.json")
            assertTrue(sidecar.isFile)
            val decoded = WorkSidecarV4.decodeOrNull(sidecar.readText(Charsets.UTF_8))!!
            assertEquals(workId.asUuidString(), decoded.work.id)
            assertEquals(123L, decoded.work.createdAt)
            assertEquals("page 01", decoded.work.title)
            assertEquals(assetId.toString(), assetId.asUuidString())
            assertEquals("local", decoded.asset.fileSourceSite)
            assertTrue(decoded.sources.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rejects second Work for the same Asset and Asset with no location`() {
        val root = Files.createTempDirectory("nexus-work-promotion-").toFile()
        try {
            val db = newDatabase()
            val assetId = insertAsset(db)
            val noLocation = insertAsset(db, seed = 2)
            val image = File(root, "a.png")
            image.writeBytes(byteArrayOf(1))
            db.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "local",
                    path = image.absolutePath,
                    rootId = "root",
                    size = 1L,
                    mtimeSeconds = 1L,
                    kind = LocationKind.Managed,
                    isPrimary = true,
                ),
            )

            val service = WorkPromotionService(db)
            service.promote(assetId)
            assertTrue(runCatching { service.promote(assetId) }.isFailure)
            assertTrue(runCatching { service.promote(noLocation) }.isFailure)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    private fun insertAsset(db: NexusDatabase, seed: Int = 1): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                fileSourceSite = "local",
            ),
        )
        return id
    }
}
