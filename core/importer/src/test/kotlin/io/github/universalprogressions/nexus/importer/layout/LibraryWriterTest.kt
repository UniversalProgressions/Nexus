package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.ContentHash
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * 托管写入 —— 见 `docs/spec/storage-layout.md` §5。
 *
 * 要钉住的不变量：
 *
 * 1. **sidecar 最后写**：失败时不能留下「有 sidecar 但文件不全」的状态；
 * 2. **copy-first**：写成功之前源不能删；
 * 3. **撞名比 sha256**：同内容幂等，不同内容回退；
 * 4. **文件名原样保留**（除调用方显式给的前缀）。
 */
class LibraryWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hasher = TestHasher()
    private val writer = LibraryWriter(hasher)

    // ------------------------------------------------------------ 正常写入

    @Test
    fun `writes files and sidecar, keeps original names`() = runTest {
        val src = tmp.newFolder("src")
        val a = file(src, "1.jpg", "aaa")
        val b = file(src, "2.jpg", "bbb")

        val root = tmp.newFolder("Nexus")
        val result = writer.write(
            LibraryWriter.Request(
                target = LibraryPath.Nhentai(root, "691431"),
                files = listOf(
                    LibraryWriter.SourceFile(a, page = 1),
                    LibraryWriter.SourceFile(b, page = 2),
                ),
                sidecar = LibrarySidecar(
                    site = "nhentai",
                    workId = "691431",
                    kind = "gallery",
                    title = "Some Title",
                ),
            ),
        )

        assertTrue(result.failures.toString(), result.ok)
        assertEquals(2, result.written.size)

        // 文件名原样保留
        assertEquals("1.jpg", result.written[0].name)
        assertEquals("2.jpg", result.written[1].name)

        // 文件真的在
        assertEquals("aaa", File(root, "nhentai/691/691431/1.jpg").readText())
        assertEquals("bbb", File(root, "nhentai/691/691431/2.jpg").readText())

        // sidecar 在，且记录了成员
        val sidecarFile = File(root, "nhentai/691/691431/.nexus.json")
        assertTrue(sidecarFile.isFile)
        val sidecar = LibrarySidecar.decodeOrNull(sidecarFile.readText())
        assertNotNull(sidecar)
        assertEquals(setOf("1.jpg", "2.jpg"), sidecar!!.files.map { it.name }.toSet())

        // 源已删（copy-first 完成后）
        assertFalse(a.exists())
        assertFalse(b.exists())
        assertTrue(result.sourceRemoved)
    }

    @Test
    fun `sidecar records page numbers and sha256`() = runTest {
        val src = tmp.newFolder("src")
        val a = file(src, "1.jpg", "aaa")
        val root = tmp.newFolder("Nexus")

        writer.write(
            LibraryWriter.Request(
                target = LibraryPath.Nhentai(root, "1"),
                files = listOf(LibraryWriter.SourceFile(a, page = 7)),
                sidecar = LibrarySidecar(site = "nhentai", workId = "1", kind = "gallery"),
            ),
        )

        val sidecar = LibrarySidecar.decodeOrNull(
            File(root, "nhentai/000/1/.nexus.json").readText(),
        )!!
        val ref = sidecar.files.single()
        assertEquals("1.jpg", ref.name)
        assertEquals(7, ref.page)
        assertEquals(3L, ref.size)
        // sha256 存的是十六进制，可以直接与 sidecar 的字段对比
        assertEquals(hasher.hash(File(root, "nhentai/000/1/1.jpg")).toHex(), ref.sha256)
    }

    // ------------------------------------------------------------ 删源时机

    @Test
    fun `source is kept when deleteSource is false`() = runTest {
        val src = tmp.newFolder("src")
        val a = file(src, "1.jpg", "aaa")
        val root = tmp.newFolder("Nexus")

        val result = writer.write(
            LibraryWriter.Request(
                target = LibraryPath.Nhentai(root, "1"),
                files = listOf(LibraryWriter.SourceFile(a)),
                sidecar = LibrarySidecar(site = "nhentai", workId = "1", kind = "gallery"),
                deleteSource = false,
            ),
        )

        assertTrue(result.ok)
        assertTrue("源不应被删除", a.exists())
        assertFalse(result.sourceRemoved)
    }

    @Test
    fun `source is kept when a file fails`() = runTest {
        val src = tmp.newFolder("src")
        val a = file(src, "1.jpg", "aaa")
        // 这个文件根本不存在 → Unreadable
        val missing = File(src, "2.jpg")

        val root = tmp.newFolder("Nexus")
        val result = writer.write(
            LibraryWriter.Request(
                target = LibraryPath.Nhentai(root, "1"),
                files = listOf(
                    LibraryWriter.SourceFile(a),
                    LibraryWriter.SourceFile(missing),
                ),
                sidecar = LibrarySidecar(site = "nhentai", workId = "1", kind = "gallery"),
            ),
        )

        assertFalse(result.ok)
        assertEquals(1, result.failures.size)
        assertEquals(LibraryWriter.Failure.Reason.Unreadable, result.failures[0].reason)

        // 有失败 → 一个源都不删，保证用户数据不丢
        assertFalse(result.sourceRemoved)
        assertTrue(a.exists())
    }

    // ------------------------------------------------------------ 撞名

    @Test
    fun `same name same content is idempotent`() = runTest {
        val root = tmp.newFolder("Nexus")
        val target = LibraryPath.Nhentai(root, "1")

        // 第一次
        val src1 = tmp.newFolder("src1")
        val a1 = file(src1, "1.jpg", "aaa")
        writer.write(
            LibraryWriter.Request(
                target = target,
                files = listOf(LibraryWriter.SourceFile(a1)),
                sidecar = LibrarySidecar(site = "nhentai", workId = "1", kind = "gallery"),
            ),
        )

        // 第二次：同名同内容
        val src2 = tmp.newFolder("src2")
        val a2 = file(src2, "1.jpg", "aaa")
        val result = writer.write(
            LibraryWriter.Request(
                target = target,
                files = listOf(LibraryWriter.SourceFile(a2)),
                sidecar = LibrarySidecar(site = "nhentai", workId = "1", kind = "gallery"),
            ),
        )

        assertEquals(1, result.reused.size)
        assertEquals(0, result.written.size)
        // 目录里只有一个 1.jpg（没有 _1 副本）
        assertEquals(
            listOf(".nexus.json", "1.jpg"),
            File(root, "nhentai/000/1").listFiles()!!.map { it.name }.sorted(),
        )
    }

    @Test
    fun `same name different content falls back to a numbered name`() = runTest {
        val root = tmp.newFolder("Nexus")
        val target = LibraryPath.Nhentai(root, "1")

        val src1 = tmp.newFolder("src1")
        writer.write(
            LibraryWriter.Request(
                target = target,
                files = listOf(LibraryWriter.SourceFile(file(src1, "1.jpg", "aaa"))),
                sidecar = LibrarySidecar(site = "nhentai", workId = "1", kind = "gallery"),
            ),
        )

        val src2 = tmp.newFolder("src2")
        val result = writer.write(
            LibraryWriter.Request(
                target = target,
                files = listOf(LibraryWriter.SourceFile(file(src2, "1.jpg", "zzz"))),
                sidecar = LibrarySidecar(site = "nhentai", workId = "1", kind = "gallery"),
            ),
        )

        assertTrue(result.failures.toString(), result.ok)
        assertEquals("1_1.jpg", result.written.single().name)
        assertEquals("zzz", File(root, "nhentai/000/1/1_1.jpg").readText())
        // 原来的没被动
        assertEquals("aaa", File(root, "nhentai/000/1/1.jpg").readText())
    }

    // ------------------------------------------------------------ danbooru pool

    @Test
    fun `danbooru pool uses the prefix it is given`() = runTest {
        val src = tmp.newFolder("src")
        val a = file(src, "__artist_danbooru_123.jpg", "aaa")
        val b = file(src, "__artist_danbooru_456.jpg", "bbb")
        val root = tmp.newFolder("Nexus")

        val result = writer.write(
            LibraryWriter.Request(
                target = LibraryPath.DanbooruPool(root, "12345"),
                files = listOf(
                    LibraryWriter.SourceFile(a, name = "0001_123_${a.name}", page = 1),
                    LibraryWriter.SourceFile(b, name = "0002_456_${b.name}", page = 2),
                ),
                sidecar = LibrarySidecar(
                    site = "danbooru",
                    workId = "12345",
                    kind = "pool",
                ),
            ),
        )

        assertTrue(result.failures.toString(), result.ok)

        val names = File(root, "danbooru/pools/12345").listFiles()!!
            .map { it.name }
            .filter { it != ".nexus.json" }
            .sorted()
        assertEquals(
            listOf("0001_123___artist_danbooru_123.jpg", "0002_456___artist_danbooru_456.jpg"),
            names,
        )

        // 顺序可以从文件名恢复（§4.4.1）
        assertTrue(names[0].startsWith("0001_"))
        assertTrue(names[1].startsWith("0002_"))
    }

    // ------------------------------------------------------------ sidecar

    @Test
    fun `sidecar carries site work id and files`() = runTest {
        val src = tmp.newFolder("src")
        val a = file(src, "1.jpg", "aaa")
        val root = tmp.newFolder("Nexus")

        writer.write(
            LibraryWriter.Request(
                target = LibraryPath.Pixiv(root, "111", "222", multiFile = false),
                files = listOf(LibraryWriter.SourceFile(a)),
                sidecar = LibrarySidecar(
                    site = "pixiv",
                    workId = "222",
                    kind = "illust",
                    title = "Title",
                    artist = LibrarySidecar.Artist(id = "111", name = "someone"),
                ),
            ),
        )

        val sidecar = LibrarySidecar.decodeOrNull(
            File(root, "pixiv/111/222.json").readText(),
        )!!
        assertEquals("pixiv", sidecar.site)
        assertEquals("222", sidecar.workId)
        assertEquals("111", sidecar.artist!!.id)
        assertEquals("1.jpg", sidecar.files.single().name)
    }

    @Test
    fun `sidecar survives unknown fields`() {
        // 手改过的 sidecar 可能带我们不认识的字段，不能因此整个解析失败
        val json = """
            {"schema":1,"site":"pixiv","work_id":"1","kind":"illust","future_field":42}
        """.trimIndent()

        val sidecar = LibrarySidecar.decodeOrNull(json)
        assertNotNull(sidecar)
        assertEquals("1", sidecar!!.workId)
    }

    @Test
    fun `future schema version is rejected`() {
        val json = """{"schema":999,"site":"pixiv","work_id":"1","kind":"illust"}"""
        assertEquals(null, LibrarySidecar.decodeOrNull(json))
    }

    // ------------------------------------------------------------ helpers

    private fun file(dir: File, name: String, content: String): File =
        File(dir, name).apply { writeText(content) }

    /** 内容就是字符串本身，够测试用，且确定性强。 */
    private class TestHasher : Hasher {
        override suspend fun hash(
            file: File,
            onProgress: io.github.universalprogressions.nexus.common.Progress,
        ): ContentHash = sha256(file.readBytes())

        override suspend fun hashAll(
            files: List<File>,
            concurrency: Int,
        ): io.github.universalprogressions.nexus.hashing.BatchResult {
            val ok = mutableMapOf<File, ContentHash>()
            val errs = mutableListOf<io.github.universalprogressions.nexus.hashing.HashError>()
            files.forEach { f ->
                runCatching { ok[f] = hash(f) }.onFailure {
                    errs += io.github.universalprogressions.nexus.hashing.HashError(
                        f,
                        io.github.universalprogressions.nexus.hashing.HashError.Reason.Io,
                        it.message ?: "",
                    )
                }
            }
            return io.github.universalprogressions.nexus.hashing.BatchResult(ok, errs)
        }

        private fun sha256(bytes: ByteArray): ContentHash =
            ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
