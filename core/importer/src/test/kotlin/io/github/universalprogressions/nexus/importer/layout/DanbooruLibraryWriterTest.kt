package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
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
 * Danbooru 的 hash 分桶落盘 —— `docs/spec/storage-layout.md` §3.2.1。
 *
 * 要钉住的：
 *
 * 1. **路径由 sha256 决定**，与 post id / artist 无关；
 * 2. **两级分桶**（`danbooru/ab/cd/`）；
 * 3. **每图一个 sidecar**，与图片同名；
 * 4. **幂等**：同内容重写不重复落盘，但 sidecar 会更新。
 */
class DanbooruLibraryWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hasher = RealHasher()
    private val writer = DanbooruLibraryWriter(hasher)

    @Test
    fun `writes image into two level hash bucket`() = runTest {
        val root = tmp.newFolder("Nexus")
        val body = "some-image-bytes".toByteArray()
        val expectedHash = RealHasher().hex(body).toHex()

        val result = writer.write(
            post = post(12201102),
            body = body,
            root = root,
            sourceUrl = "https://cdn.donmai.us/original/aa/bb/x.jpg",
        )

        assertTrue(result is DanbooruLibraryWriter.Result.Success)
        result as DanbooruLibraryWriter.Result.Success

        // 路径：danbooru/{前2}/{次2}/{sha256}.jpg
        val expected = File(
            root,
            "danbooru/${expectedHash.substring(0, 2)}/${expectedHash.substring(2, 4)}/$expectedHash.jpg",
        )
        assertEquals(expected.absolutePath, result.imageFile.absolutePath)
        assertTrue(expected.isFile)
        assertEquals(body.size.toLong(), expected.length())
    }

    @Test
    fun `writes sidecar next to image with same basename`() = runTest {
        val root = tmp.newFolder("Nexus")
        val result = writer.write(
            post = post(12201102),
            body = "abc".toByteArray(),
            root = root,
            sourceUrl = "https://cdn/x.jpg",
        ) as DanbooruLibraryWriter.Result.Success

        assertEquals(
            result.imageFile.nameWithoutExtension,
            result.sidecarFile.nameWithoutExtension,
        )
        assertTrue(result.sidecarFile.isFile)
    }

    @Test
    fun `sidecar records parent id for tree recovery`() = runTest {
        val root = tmp.newFolder("Nexus")
        val result = writer.write(
            post = post(12201102, parentId = 12175617, hasChildren = true),
            body = "abc".toByteArray(),
            root = root,
            sourceUrl = "https://cdn/x.jpg",
        ) as DanbooruLibraryWriter.Result.Success

        val sidecar = DanbooruPostSidecar.decodeOrNull(result.sidecarFile.readText())
        assertNotNull(sidecar)
        assertEquals(12201102L, sidecar!!.postId)
        // ★ 关系的唯一来源
        assertEquals(12175617L, sidecar.parentId)
        assertTrue(sidecar.hasChildren)
        assertEquals("danbooru", sidecar.site)
    }

    @Test
    fun `sidecar records tags and source url`() = runTest {
        val root = tmp.newFolder("Nexus")
        val result = writer.write(
            post = post(1, artist = "akita_hika", copyright = "blue_archive"),
            body = "abc".toByteArray(),
            root = root,
            sourceUrl = "https://cdn.donmai.us/original/x.jpg",
        ) as DanbooruLibraryWriter.Result.Success

        val sidecar = DanbooruPostSidecar.decodeOrNull(result.sidecarFile.readText())!!
        assertEquals("https://cdn.donmai.us/original/x.jpg", sidecar.sourceUrl)
        // 只校验 artist / copyright；general 标签（1girl、solo）也会有
        assertTrue(sidecar.tags.any { it.name == "akita_hika" && it.category == "artist" })
        assertTrue(sidecar.tags.any { it.name == "blue_archive" && it.category == "copyright" })
    }

    // ------------------------------------------------------------ 幂等

    @Test
    fun `same content is written once`() = runTest {
        val root = tmp.newFolder("Nexus")
        val body = "identical".toByteArray()

        val first = writer.write(post(1), body, root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success
        val second = writer.write(post(1), body, root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success

        assertFalse("首次应真写", first.skippedDownload)
        assertTrue("第二次应跳过", second.skippedDownload)
        assertEquals(first.imageFile.absolutePath, second.imageFile.absolutePath)
    }

    @Test
    fun `deduplicates across different posts with same content`() = runTest {
        val root = tmp.newFolder("Nexus")
        val body = "same-bytes-different-post".toByteArray()

        val a = writer.write(post(1), body, root, "https://cdn/a.jpg")
            as DanbooruLibraryWriter.Result.Success
        val b = writer.write(post(2), body, root, "https://cdn/b.jpg")
            as DanbooruLibraryWriter.Result.Success

        // 内容相同 → 同一个路径。这是 hash 分桶的天然去重。
        assertEquals(a.imageFile.absolutePath, b.imageFile.absolutePath)
        assertTrue(b.skippedDownload)
    }

    // ------------------------------------------------------------ 失败

    @Test
    fun `post without extension fails cleanly`() = runTest {
        val root = tmp.newFolder("Nexus")
        val result = writer.write(
            post = post(1).copy(fileExt = ""),
            body = "abc".toByteArray(),
            root = root,
            sourceUrl = "https://cdn/x",
        )

        assertEquals(
            DanbooruLibraryWriter.Result.Failed(DanbooruLibraryWriter.Reason.NoExtension),
            result,
        )
    }

    @Test
    fun `staging directory is cleaned up`() = runTest {
        val root = tmp.newFolder("Nexus")
        writer.write(post(1), "abc".toByteArray(), root, "https://cdn/x.jpg")

        val staging = File(root, ".nexus-staging")
        assertTrue(
            "临时文件应已清理，实际：${staging.listFiles()?.map { it.name }}",
            staging.listFiles().isNullOrEmpty(),
        )
    }

    // ------------------------------------------------------------ helpers

    private fun post(
        id: Long,
        parentId: Long? = null,
        hasChildren: Boolean = false,
        artist: String = "some_artist",
        copyright: String = "some_copyright",
    ) = DanbooruPostDto(
        id = id,
        parentId = parentId,
        hasChildren = hasChildren,
        fileExt = "jpg",
        rating = "s",
        tagStringArtist = artist,
        tagStringCopyright = copyright,
        tagStringGeneral = "1girl solo",
    )

    private class RealHasher : Hasher {
        fun hex(bytes: ByteArray): ContentHash =
            ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes))

        override suspend fun hash(
            file: File,
            onProgress: io.github.universalprogressions.nexus.common.Progress,
        ): ContentHash = hex(file.readBytes())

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
    }
}
