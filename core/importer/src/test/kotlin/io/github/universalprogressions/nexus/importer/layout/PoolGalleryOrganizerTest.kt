package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolGalleryOrganizerTest {

    @Test
    fun `Pool files are copied in member order, locations become managed and v4 sidecar is written`() {
        val root = Files.createTempDirectory("nexus-pool-organizer-").toFile()
        try {
            val db = newDatabase()
            val poolId = IdFactory.random()
            db.pools.insert(
                Pool(
                    id = poolId,
                    title = "illust",
                    kind = PoolKind.PixivIllust,
                    authority = PoolAuthority.Source,
                    createdAt = 1L,
                ),
            )
            db.pools.addSource(
                io.github.universalprogressions.nexus.model.PoolSourceRecord(
                    id = IdFactory.random(),
                    poolId = poolId,
                    site = "pixiv",
                    sourceKind = "illust",
                    sourceId = "100",
                    url = "https://www.pixiv.net/artworks/100",
                    metadataJson = """{"page_count":2}""",
                    fetchedAt = 1L,
                    createdAt = 1L,
                ),
            )
            val staging = File(root, "staging")
            val a = insertAsset(db, staging, "100_p0.jpg", "one")
            val b = insertAsset(db, staging, "100_p1.jpg", "two")
            db.pools.replaceMembers(poolId, listOf(b, a))

            val result = PoolGalleryOrganizer(db).organize(poolId, root)

            val targetDir = result.target.workDir
            assertTrue(File(targetDir, "100_p0.jpg").isFile)
            assertTrue(File(targetDir, "100_p1.jpg").isFile)
            assertEquals(2, result.copiedFiles)
            assertTrue(result.sidecarFile.isFile)
            assertEquals(".nexus-pool.json", result.sidecarFile.name)
            assertTrue("原始 staging 文件不由 organizer 擅自删除", File(staging, "100_p0.jpg").isFile)

            val decoded = PoolSidecarV4.decodeOrNull(result.sidecarFile.readText(Charsets.UTF_8))!!
            assertEquals(
                listOf("100_p1.jpg", "100_p0.jpg"),
                decoded.members.map { it.name },
            )
            assertEquals(
                listOf(b, a),
                db.pools.membersOf(poolId).map { it.assetId },
            )
            listOf(a, b).forEach { assetId ->
                val locations = db.assets.locationsOf(assetId)
                assertEquals(1, locations.size)
                assertEquals(LocationKind.Managed, locations.single().kind)
                assertTrue(locations.single().isPrimary)
                assertTrue(locations.single().path.startsWith(targetDir.absolutePath))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `deleteSource removes originals only after successful commit`() {
        val root = Files.createTempDirectory("nexus-pool-organizer-delete-").toFile()
        try {
            val db = newDatabase()
            val poolId = IdFactory.random()
            db.pools.insert(
                Pool(
                    id = poolId,
                    title = "gallery",
                    kind = PoolKind.Gallery,
                    authority = PoolAuthority.Source,
                    createdAt = 1L,
                ),
            )
            val staging = File(root, "staging")
            val a = insertAsset(db, staging, "1.jpg", "one")
            db.pools.replaceMembers(poolId, listOf(a))

            val result = PoolGalleryOrganizer(db).organize(poolId, root, deleteSource = true)

            assertTrue(result.sourceRemoved)
            assertFalse(File(staging, "1.jpg").exists())
            assertTrue(File(result.target.workDir, "1.jpg").isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun insertAsset(
        db: NexusDatabase,
        dir: File,
        name: String,
        content: String,
    ): io.github.universalprogressions.nexus.model.Id {
        dir.mkdirs()
        val file = File(dir, name).apply { writeText(content) }
        val hash = ContentHash(MessageDigest.getInstance("SHA-256").digest(content.toByteArray()))
        val id = IdFactory.random()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = hash,
                indexedAt = 1L,
                byteSize = file.length(),
                fileSourceSite = "pixiv",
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
                kind = LocationKind.Original,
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
