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
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import io.github.universalprogressions.nexus.sqlite.NexusDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class GalleryDirectoryMigrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `legacy nhentai folder moves to gallery and database paths follow`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val database = NexusDatabase(driver)
        val root = tmp.newFolder("Nexus")
        val oldDir = File(root, "nhentai/691/691431").apply { mkdirs() }
        File(oldDir, "1.jpg").writeText("aaa")
        File(oldDir, ".nexus.json").writeText("{}")

        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "legacy gallery",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                source = WorkSource("nhentai", "691431"),
                layout = WorkLayout.Folder,
                folderPath = oldDir.absolutePath,
                sidecarPath = File(oldDir, ".nexus.json").absolutePath,
            ),
        )
        val assetId = IdFactory.random()
        database.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(ByteArray(32) { 1 }),
                indexedAt = 1L,
                fileSourceSite = "nhentai",
            ),
        )
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "local",
                path = File(oldDir, "1.jpg").absolutePath,
                rootId = "shared",
                size = 3L,
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )
        database.works.addAsset(workId, assetId, position = 0)

        val result = GalleryDirectoryMigration(database).migrateLegacyNhentaiDirectories(root)

        assertEquals(1, result.migrated)
        assertTrue(result.problems.isEmpty())
        val uuid = workId.asUuidString()
        val newDir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
        assertTrue(newDir.isDirectory)
        assertEquals("aaa", File(newDir, "1.jpg").readText())
        assertFalse(oldDir.exists())
        val work = database.works.findById(workId)!!
        assertEquals(newDir.absolutePath, work.folderPath)
        assertEquals(File(newDir, ".nexus.json").absolutePath, work.sidecarPath)
        val location = database.assets.locationsOf(assetId).single()
        assertEquals(File(newDir, "1.jpg").absolutePath, location.path)

        // idempotent: old root is gone; second run touches nothing
        val second = GalleryDirectoryMigration(database).migrateLegacyNhentaiDirectories(root)
        assertEquals(0, second.migrated)
        assertTrue(second.problems.isEmpty())
    }

    @Test
    fun `existing gallery target is reported and left untouched`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        val database = NexusDatabase(driver)
        val root = tmp.newFolder("Nexus")
        val oldDir = File(root, "nhentai/691/691431").apply { mkdirs() }
        File(oldDir, "1.jpg").writeText("aaa")
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "legacy gallery",
                createdAt = 1L,
                source = WorkSource("nhentai", "691431"),
                layout = WorkLayout.Folder,
                folderPath = oldDir.absolutePath,
                sidecarPath = File(oldDir, ".nexus.json").absolutePath,
            ),
        )
        val uuid = workId.asUuidString()
        val target = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
            .apply { mkdirs() }

        val result = GalleryDirectoryMigration(database).migrateLegacyNhentaiDirectories(root)

        assertEquals(0, result.migrated)
        assertEquals(1, result.problems.size)
        assertTrue(oldDir.isDirectory)
        assertTrue(target.isDirectory)
    }

    @Test
    fun `one level gallery folders move under uuid buckets`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val database = NexusDatabase(driver)
        val root = tmp.newFolder("Nexus")
        val workId = IdFactory.random()
        val uuid = workId.asUuidString()
        val oldDir = File(root, "gallery/$uuid").apply { mkdirs() }
        File(oldDir, "1.jpg").writeText("aaa")
        File(oldDir, ".nexus.json").writeText("{}")
        database.works.insert(
            Work(
                id = workId,
                title = "one level",
                createdAt = 1L,
                source = WorkSource("nhentai", "691431"),
                layout = WorkLayout.Folder,
                folderPath = oldDir.absolutePath,
                sidecarPath = File(oldDir, ".nexus.json").absolutePath,
            ),
        )
        val assetId = IdFactory.random()
        database.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(ByteArray(32) { 2 }),
                indexedAt = 1L,
                fileSourceSite = "nhentai",
            ),
        )
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "local",
                path = File(oldDir, "1.jpg").absolutePath,
                rootId = "shared",
                size = 3L,
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )
        database.works.addAsset(workId, assetId, position = 0)

        val result = GalleryDirectoryMigration(database).migrateOneLevelGalleries(root)

        assertEquals(1, result.migrated)
        val newDir = LibraryPath.Gallery(root, uuid).workDir
        assertTrue(newDir.isDirectory)
        assertEquals("aaa", File(newDir, "1.jpg").readText())
        assertFalse(oldDir.exists())
        assertEquals(newDir.absolutePath, database.works.findById(workId)!!.folderPath)
        assertEquals(
            File(newDir, "1.jpg").absolutePath,
            database.assets.locationsOf(assetId).single().path,
        )
        assertEquals(0, GalleryDirectoryMigration(database).migrateOneLevelGalleries(root).migrated)
    }
}
