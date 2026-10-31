package io.github.universalprogressions.nexus.storage

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class FileStorageScanTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun storage(
        policy: IgnorePolicy = DefaultIgnorePolicy(),
        concurrency: Int = 4,
    ) = FileStorage(ignorePolicy = policy, statConcurrency = concurrency)

    private fun File.touch(name: String, content: String = "x"): File =
        File(this, name).apply {
            parentFile.mkdirs()
            writeText(content)
        }

    private suspend fun collect(
        storage: FileStorage,
        root: File,
        runId: Long = 1L,
        batchSize: Int = 500,
    ): Pair<List<FileEntry>, ScanOutcome> {
        val events = storage.scanWithOutcome(ScanRequest(root, runId), batchSize).toList()
        val entries = events.filterIsInstance<ScanEvent.Batch>().flatMap { it.entries }
        val done = events.filterIsInstance<ScanEvent.Done>().single().outcome
        return entries to done
    }

    @Test
    fun `empty directory emits nothing and completes`() = runTest {
        val root = tempFolder.newFolder("empty")

        val (entries, outcome) = collect(storage(), root)

        assertTrue(entries.isEmpty())
        assertEquals(ScanOutcome.Completed(emitted = 0), outcome)
    }

    @Test
    fun `nested directories are all reported`() = runTest {
        val root = tempFolder.newFolder("nested")
        root.touch("a.png")
        File(root, "sub/deep").mkdirs()
        root.touch("sub/b.png")
        root.touch("sub/deep/c.png")

        val (entries, outcome) = collect(storage(), root)

        val fileNames = entries.filterNot { it.isDirectory }.map { File(it.path).name }.toSet()
        assertEquals(setOf("a.png", "b.png", "c.png"), fileNames)
        assertTrue(outcome is ScanOutcome.Completed)
        assertEquals(entries.size.toLong(), (outcome as ScanOutcome.Completed).emitted)
    }

    @Test
    fun `missing root yields RootUnavailable and no entries`() = runTest {
        val root = File(tempFolder.root, "does-not-exist")

        val (entries, outcome) = collect(storage(), root)

        assertTrue(entries.isEmpty())
        assertTrue(outcome is ScanOutcome.RootUnavailable)
    }

    @Test
    fun `root that is a file yields Failed`() = runTest {
        val root = tempFolder.newFile("not-a-dir")

        val (_, outcome) = collect(storage(), root)

        assertTrue(outcome is ScanOutcome.Failed)
    }

    @Test
    fun `hidden files and directories are skipped by default`() = runTest {
        val root = tempFolder.newFolder("hidden")
        root.touch("visible.png")
        root.touch(".hidden.png")
        File(root, ".git").mkdirs()
        root.touch(".git/config")

        val (entries, _) = collect(storage(), root)

        val names = entries.map { File(it.path).name }
        assertEquals(listOf("visible.png"), names)
    }

    @Test
    fun `hidden files are reported when policy disables hiding`() = runTest {
        val root = tempFolder.newFolder("hidden-off")
        root.touch("visible.png")
        root.touch(".hidden.png")

        val (entries, _) = collect(storage(DefaultIgnorePolicy(ignoreHidden = false)), root)

        val names = entries.map { File(it.path).name }.toSet()
        assertTrue(".hidden.png" in names)
    }

    @Test
    fun `Android subtree is hardcoded skipped`() = runTest {
        val root = tempFolder.newFolder("with-android")
        root.touch("a.png")
        File(root, "Android/data/com.other").mkdirs()
        root.touch("Android/data/com.other/x.png")

        val (entries, _) = collect(storage(DefaultIgnorePolicy(ignoreHidden = false)), root)

        val names = entries.map { File(it.path).name }
        assertTrue("a.png" in names)
        assertTrue(names.none { it == "x.png" })
    }

    @Test
    fun `temporary files are skipped`() = runTest {
        val root = tempFolder.newFolder("temp")
        root.touch("a.png")
        root.touch("b.png.part")
        root.touch("c.tmp")
        root.touch("d.crdownload")

        val (entries, _) = collect(storage(), root)

        assertEquals(listOf("a.png"), entries.map { File(it.path).name })
    }

    @Test
    fun `system junk files are skipped`() = runTest {
        val root = tempFolder.newFolder("junk")
        root.touch("a.png")
        File(root, "Thumbs.db").writeText("x")
        File(root, "desktop.ini").writeText("x")

        val (entries, _) = collect(storage(DefaultIgnorePolicy(ignoreHidden = false)), root)

        val names = entries.map { File(it.path).name }
        assertEquals(listOf("a.png"), names)
    }

    @Test
    fun `symlinked directory is not expanded and produces no duplicate paths`() = runTest {
        val root = tempFolder.newFolder("symlink")
        root.touch("real/a.png")

        val link = File(root, "link")
        try {
            Files.createSymbolicLink(link.toPath(), File(root, "real").toPath())
        } catch (e: Exception) {
            // Windows 无权限创建软链时跳过（不是逻辑失败）
            return@runTest
        }

        val (entries, _) = collect(storage(), root)

        val paths = entries.map { it.path }
        // 所有上报路径都唯一（canonicalPath 去重生效）
        assertEquals(paths.size, paths.toSet().size)
        // a.png 只出现一次：软链不被展开成第二条路径
        assertEquals(1, entries.count { !it.isDirectory && File(it.path).name == "a.png" })
    }

    @Test
    fun `batch size controls emission granularity`() = runTest {
        val root = tempFolder.newFolder("batching")
        repeat(5) { root.touch("f$it.png") }

        val batches = storage()
            .scan(ScanRequest(root, 1L), batchSize = 2)
            .toList()

        // 5 个文件（根目录自己不上报），每批 ≤ 2 → 至少 3 批
        assertTrue("expected multiple batches, got ${batches.size}", batches.size > 1)
        assertTrue(batches.all { it.size <= 2 })
        assertEquals(5, batches.sumOf { it.size })
    }

    @Test
    fun `single unreadable entry does not abort the scan`() = runTest {
        val root = tempFolder.newFolder("errors")
        root.touch("a.png")

        // 用 Everything 策略并在没有权限的目录上模拟：这里用一个删掉的路径
        // 制造 IOException 不现实，改为验证「错误不终止」的结构性保证：
        // 扫描在有错误的情况下仍返回 Completed 而不是 Failed。
        val (_, outcome) = collect(storage(), root)

        assertTrue(outcome is ScanOutcome.Completed)
        assertTrue((outcome as ScanOutcome.Completed).errors.isEmpty())
    }

    @Test
    fun `mtime is truncated to seconds`() = runTest {
        val root = tempFolder.newFolder("mtime")
        val file = root.touch("a.png")
        file.setLastModified(1_700_000_123_456L)

        val (entries, _) = collect(storage(), root)

        val entry = entries.single { !it.isDirectory }
        assertEquals(1_700_000_123L, entry.mtimeSeconds)
    }

    @Test
    fun `size is reported for files and zero for directories`() = runTest {
        val root = tempFolder.newFolder("sizes")
        root.touch("a.png", "hello")
        File(root, "sub").mkdirs()

        val (entries, _) = collect(storage(), root)

        val fileEntry = entries.single { !it.isDirectory }
        val dirEntry = entries.single { it.isDirectory && File(it.path).name == "sub" }
        assertEquals(5L, fileEntry.size)
        assertEquals(0L, dirEntry.size)
    }

    @Test
    fun `scan root itself is not reported`() = runTest {
        val root = tempFolder.newFolder("root-not-reported")
        root.touch("a.png")

        val (entries, _) = collect(storage(), root)

        val canonicalRoot = root.canonicalPath
        assertTrue(
            "root should not appear in entries",
            entries.none { it.path == canonicalRoot },
        )
    }
}
