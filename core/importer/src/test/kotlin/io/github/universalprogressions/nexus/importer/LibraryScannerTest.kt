package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.sqlite.NexusDb
import io.github.universalprogressions.nexus.storage.FileStorage
import io.github.universalprogressions.nexus.storage.ScanOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class LibraryScannerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: NexusDatabase
    private lateinit var scanner: LibraryScanner

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
        scanner = LibraryScanner(
            database = db,
            storage = FileStorage(),
            hasher = Sha256Hasher(),
            deviceId = "test-device",
            rootId = "test-root",
        )
    }

    // ---------------------------------------------------------------- helpers

    private fun library(vararg files: Pair<String, String>): File {
        val root = tempFolder.newFolder("lib-${System.nanoTime()}")
        files.forEach { (name, content) ->
            File(root, name).apply {
                parentFile?.mkdirs()
                writeText(content)
            }
        }
        return root
    }

    // ---------------------------------------------------------------- 首次扫描

    @Test
    fun `first scan indexes every media file`() = runTest {
        val root = library(
            "a.png" to "aaa",
            "b.jpg" to "bbb",
            "sub/c.webp" to "ccc",
        )

        val result = scanner.scan(root, runId = 1)

        assertEquals(3, result.discovered)
        assertEquals(3, result.added)
        assertEquals(3, result.hashed)
        assertEquals(0, result.touched)
        assertEquals(3L, db.assets.count())
        assertTrue(result.isComplete)
    }

    @Test
    fun `non media files are ignored`() = runTest {
        val root = library(
            "a.png" to "aaa",
            "readme.txt" to "text",
            "notes.md" to "md",
            "data.json" to "{}",
        )

        val result = scanner.scan(root, runId = 1)

        assertEquals("only the png counts", 1, result.discovered)
        assertEquals(1L, db.assets.count())
    }

    @Test
    fun `video and audio files are indexed too`() = runTest {
        val root = library(
            "a.png" to "img",
            "b.mp4" to "vid",
            "c.mp3" to "aud",
        )

        val result = scanner.scan(root, runId = 1)

        assertEquals(3, result.discovered)
        assertEquals(3L, db.assets.count())
    }

    @Test
    fun `partial scan without sweep never marks other locations missing`() = runTest {
        val root = library(
            "work-a/1.png" to "aaa",
            "work-b/1.png" to "bbb",
        )

        // 完整扫描一次，两个位置都是 present
        scanner.scan(root, runId = 1)

        // 模拟 WorkRefresher：只扫 work-a 的目录，且不做清扫
        val result = scanner.scan(File(root, "work-a"), runId = 2, sweepMissing = false)

        assertEquals("局部扫描不该标任何 missing", 0, result.markedMissing)

        val b = db.assets.findLocation("test-device", File(root, "work-b/1.png").absolutePath)
        assertTrue(b != null)
        assertFalse("别的作品的文件不能因为没扫到就被标成丢了", b!!.isMissing)
    }
    // ---------------------------------------------------------------- 重扫

    @Test
    fun `rescanning unchanged files skips hashing`() = runTest {
        val root = library("a.png" to "aaa", "b.png" to "bbb")

        scanner.scan(root, runId = 1)
        val second = scanner.scan(root, runId = 2)

        assertEquals("files still discovered", 2, second.discovered)
        assertEquals("but none hashed", 0, second.hashed)
        assertEquals("and all touched", 2, second.touched)
        assertEquals(0, second.added)
        assertEquals(2L, db.assets.count())
    }

    @Test
    fun `changing a file's content rehashes and relinks the location`() = runTest {
        val root = library("a.png" to "original")
        scanner.scan(root, runId = 1)

        // 改内容并确保 mtime 变化
        val file = File(root, "a.png")
        file.writeText("changed")
        file.setLastModified(System.currentTimeMillis() + 5_000)

        val result = scanner.scan(root, runId = 2)

        assertEquals(1, result.hashed)
        assertEquals(1, result.updated)
        assertEquals("new content means a new asset", 2L, db.assets.count())

        // 旧 asset 的位置改指向新 asset
        val location = db.assets.findLocation("test-device", file.absolutePath)
        assertTrue(location != null)
    }

    @Test
    fun `changing only mtime rehashes but reuses the asset`() = runTest {
        val root = library("a.png" to "same")
        scanner.scan(root, runId = 1)

        val file = File(root, "a.png")
        file.setLastModified(System.currentTimeMillis() + 5_000)

        val result = scanner.scan(root, runId = 2)

        assertEquals(1, result.hashed)
        assertEquals("content identical, asset reused", 1L, db.assets.count())
    }

    // ---------------------------------------------------------------- 去重

    @Test
    fun `identical content in two paths shares one asset`() = runTest {
        val root = library(
            "a.png" to "identical",
            "b.png" to "identical",
        )

        scanner.scan(root, runId = 1)

        assertEquals("one asset for identical content", 1L, db.assets.count())

        // 两个 location 指向同一个 asset
        val assetId =
            db.assets.findLocation("test-device", File(root, "a.png").absolutePath)!!.assetId
        assertEquals(2, db.assets.locationsOf(assetId).size)
    }

    // ---------------------------------------------------------------- missing

    @Test
    fun `deleting a file marks its location missing on a complete scan`() = runTest {
        val root = library("a.png" to "aaa", "b.png" to "bbb")
        scanner.scan(root, runId = 1)

        File(root, "b.png").delete()

        val result = scanner.scan(root, runId = 2)

        assertEquals(1, result.discovered)
        assertEquals(1, result.markedMissing)
        assertEquals("asset survives, location is missing", 2L, db.assets.count())
    }

    @Test
    fun `missing root does not mark anything missing`() = runTest {
        val root = library("a.png" to "aaa")
        scanner.scan(root, runId = 1)

        // 模拟卷被拔出：根不存在
        root.deleteRecursively()

        val result = scanner.scan(root, runId = 2)

        assertTrue("must be RootUnavailable", result.outcome is ScanOutcome.RootUnavailable)
        assertEquals("nothing may be marked missing", 0, result.markedMissing)
        assertTrue("must not be complete", !result.isComplete)
    }

    @Test
    fun `restoring a deleted file clears its missing flag`() = runTest {
        val root = library("a.png" to "aaa")
        scanner.scan(root, runId = 1)

        val file = File(root, "a.png")
        val content = file.readText()
        file.delete()
        scanner.scan(root, runId = 2)

        // 复原（同内容、同路径）
        file.writeText(content)
        scanner.scan(root, runId = 3)

        val location = db.assets.findLocation("test-device", file.absolutePath)
        assertTrue("location must no longer be missing", location!!.isMissing == false)
    }

    // ---------------------------------------------------------------- 进度

    @Test
    fun `progress reports discovered counts`() = runTest {
        val root = library("a.png" to "1", "b.png" to "2", "c.png" to "3")

        val progress = mutableListOf<Long>()
        scanner.scan(root, runId = 1) { progress += it }

        assertTrue("progress must be reported", progress.isNotEmpty())
        assertEquals(3L, progress.last())
    }

    // ---------------------------------------------------------------- 边界

    @Test
    fun `empty directory completes with nothing discovered`() = runTest {
        val root = tempFolder.newFolder("empty")

        val result = scanner.scan(root, runId = 1)

        assertEquals(0, result.discovered)
        assertTrue(result.isComplete)
        assertEquals(0L, db.assets.count())
    }
}
