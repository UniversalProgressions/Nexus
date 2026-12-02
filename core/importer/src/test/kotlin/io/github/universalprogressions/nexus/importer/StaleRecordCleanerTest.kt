package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.Properties

/**
 * 盘点并清理「数据库里有、磁盘上没有」的记录。
 */
class StaleRecordCleanerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var database: NexusDatabase
    private lateinit var cleaner: StaleRecordCleaner

    private fun setUpDatabase() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = NexusDatabase(driver)
        cleaner = StaleRecordCleaner(database)
    }

    @Test
    fun `reports a location whose file is gone`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("lib")
        val present = file(dir, "there.jpg", "aaa")
        val vanished = File(dir, "gone.jpg")

        // 两页都属于同一个 work：这样它们都不是孤儿，
        // 报告里只该出现「文件不存在」那一条。
        val workId = insertWork(Ownership.Managed, listOf(present, vanished))
        val vanishedAsset = database.works.members(workId)
            .first { it.path == vanished.absolutePath }
            .assetId

        val report = cleaner.inspect()

        assertEquals(1, report.missingFiles.size)
        assertEquals(vanished.absolutePath, report.missingFiles.single().path)
        assertEquals(0, report.orphanAssets)
        assertFalse(report.isEmpty)

        // 清理只动记录
        val removed = cleaner.clean()
        assertEquals(1, removed)
        assertTrue(present.exists())
        assertNull("坏位置该被删掉", database.assets.locationsOf(vanishedAsset).firstOrNull())
    }

    @Test
    fun `reports and cleans assets that no work references`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("lib")
        val used = file(dir, "used.jpg", "aaa")
        val orphan = file(dir, "orphan.jpg", "bbb")

        val workId = insertWork(Ownership.Managed, listOf(used))
        val orphanAsset = newAsset(orphan)

        val report = cleaner.inspect()
        assertEquals(0, report.missingFiles.size)
        assertEquals(1, report.orphanAssets)
        assertEquals(1, report.orphanLocations)

        cleaner.clean()

        assertNull("孤儿 asset 该被删掉", database.assets.findById(orphanAsset))
        assertNotNull("被引用的 asset 不能动", database.assets.findById(assetIdOf(workId)))
        assertTrue("文件本身不归这里管", orphan.exists())
    }

    @Test
    fun `clean is a no-op when everything is consistent`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("lib")
        val a = file(dir, "a.jpg", "aaa")
        insertWork(Ownership.Managed, listOf(a))

        val report = cleaner.inspect()
        assertTrue("一致时应该没有可清理的", report.isEmpty)

        assertEquals(0, cleaner.clean())
    }

    // ------------------------------------------------------------ helpers

    private fun file(dir: File, name: String, content: String): File =
        File(dir, name).apply { writeText(content) }

    private fun newAsset(f: File) = IdFactory.random().also { assetId ->
        database.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(
                    MessageDigest.getInstance("SHA-256").digest(f.absolutePath.toByteArray()),
                ),
                indexedAt = 1L,
                byteSize = 3,
            ),
        )
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "test",
                path = f.absolutePath,
                rootId = "test",
                kind = LocationKind.Managed,
                isPrimary = true,
                isMissing = false,
                size = 3,
                mtimeSeconds = 1L,
            ),
        )
    }

    private fun insertWork(ownership: Ownership, files: List<File>): io.github.universalprogressions.nexus.model.Id {
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "t",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                ownership = ownership,
                layout = WorkLayout.Folder,
                folderPath = files.first().parentFile?.absolutePath,
            ),
        )
        files.forEach { f ->
            val assetId = IdFactory.random()
            database.assets.insert(
                Asset(
                    id = assetId,
                    contentHash = ContentHash(
                        MessageDigest.getInstance("SHA-256").digest(f.absolutePath.toByteArray()),
                    ),
                    indexedAt = 1L,
                    byteSize = f.length(),
                ),
            )
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "test",
                    path = f.absolutePath,
                    rootId = "test",
                    kind = LocationKind.Managed,
                    isPrimary = true,
                    isMissing = false,
                    size = f.length(),
                    mtimeSeconds = 1L,
                ),
            )
            database.works.addAsset(workId, assetId)
        }
        return workId
    }

    private fun assetIdOf(workId: io.github.universalprogressions.nexus.model.Id) =
        database.works.members(workId).single().assetId
}
