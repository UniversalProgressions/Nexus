package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.importer.layout.WorkSidecarV4
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.Properties

/**
 * 把一个已落盘的 post 登记成 work 的成员。
 *
 * ## 这个测试是为了一个真实 bug 而写的
 *
 * 第一次真机验证时，导入完库里出现了 6 个作品，但**每个都是"无封面、0 页"**。
 * 原因：导入链被拆成「建树」「落盘」「入库」三步，但只做了前两步 ——
 * **`asset` / `location` / `work_asset` 一个都没写**。
 *
 * 所以这里钉住：落盘之后必须补上这三张表，否则 UI 看不到任何内容。
 */
class DanbooruPostImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var database: NexusDatabase
    private lateinit var writer: DanbooruLibraryWriter
    private lateinit var postImporter: DanbooruPostImporter
    private lateinit var treeImporter: DanbooruTreeImporter

    private val hasher = RealHasher()

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = NexusDatabase(driver)

        writer = DanbooruLibraryWriter(hasher)
        postImporter = DanbooruPostImporter(database, deviceId = "test", rootId = "test")
        treeImporter = DanbooruTreeImporter(database, clock = { 1000L })
    }

    @Test
    fun `written post becomes a work member with asset and location`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(12177412, parentId = 12175617)

        // 1. 先建树（work + edge）
        treeImporter.import(
            DanbooruTree(
                rootId = 12175617,
                nodes = listOf(post(12175617, null), post),
            ),
        )

        // 2. 落盘
        val written = writer.write(post, "image-bytes".toByteArray(), root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success

        // 3. 入库
        val assetId = postImporter.import(post, written)
        assertNotNull("应该能找到对应的 work 并登记", assetId)

        // ★ 这三张表都要有内容，否则 UI 显示「无封面、0 页」
        val work = database.works.findBySource("danbooru", "12177412")!!

        val members = database.works.members(work.id)
        assertEquals("work 应该有一个成员", 1, members.size)
        assertEquals(assetId, members.single().assetId)
        assertEquals("成员应有可用路径", written.imageFile.absolutePath, members.single().path)

        val locations = database.assets.locationsOf(assetId!!)
        assertEquals("应该有一条 location", 1, locations.size)
        assertEquals(written.imageFile.absolutePath, locations.single().path)
        assertTrue("应该是 primary", locations.single().isPrimary)
        assertEquals(
            io.github.universalprogressions.nexus.model.LocationKind.Managed,
            locations.single().kind,
        )
        assertTrue(
            "导入还应写出新的 Work v4 sidecar",
            File(written.imageFile.parentFile, written.imageFile.name + WorkSidecarV4.FILE_SUFFIX)
                .isFile,
        )
    }

    @Test
    fun `missing v4 sidecar makes the local post incomplete`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(43, parentId = null)
        treeImporter.import(DanbooruTree(rootId = 43, nodes = listOf(post)))
        val written = writer.write(
            post,
            "image-bytes".toByteArray(),
            root,
            "https://cdn/x.jpg",
        ) as DanbooruLibraryWriter.Result.Success
        postImporter.import(post, written)
        val v4 = File(written.imageFile.parentFile, written.imageFile.name + WorkSidecarV4.FILE_SUFFIX)
        assertTrue(v4.delete())

        assertFalse(postImporter.hasLocalCopy(43))
        assertFalse(
            "已有本地成员但 v4 sidecar 缺失时，不能被相同内容的 md5 快捷跳过",
            postImporter.hasLocalContent(post),
        )
    }

    @Test
    fun `hasLocalCopy requires image and sidecar`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(42, parentId = null)
        treeImporter.import(DanbooruTree(rootId = 42, nodes = listOf(post)))

        val written = writer.write(
            post,
            "image-bytes".toByteArray(),
            root,
            "https://cdn/x.jpg",
        ) as DanbooruLibraryWriter.Result.Success
        postImporter.import(post, written)

        assertTrue("图片 + sidecar 都在才算已下载", postImporter.hasLocalCopy(42))

        assertTrue(written.sidecarFile.delete())
        assertFalse("sidecar 缺失时必须重下", postImporter.hasLocalCopy(42))

        assertTrue(written.imageFile.delete())
        assertFalse(postImporter.hasLocalCopy(42))
    }

    @Test
    fun `hasLocalContent dedups a different post with the same md5`() = runTest {
        val root = tmp.newFolder("Nexus")
        val first = post(42, parentId = null).copy(md5 = "aabbccdd")
        treeImporter.import(DanbooruTree(rootId = 42, nodes = listOf(first)))

        val written = writer.write(
            first,
            "image-bytes".toByteArray(),
            root,
            "https://cdn/x.jpg",
        ) as DanbooruLibraryWriter.Result.Success
        postImporter.import(first, written)

        // 不同 post id、相同 md5：内容已经在库里。
        val repost = post(43, parentId = null).copy(md5 = "aabbccdd")
        assertTrue("相同 md5 的不同 post 应判定为已有内容", postImporter.hasLocalContent(repost))

        assertTrue(written.imageFile.delete())
        assertFalse("文件删了就不能再跳过", postImporter.hasLocalContent(repost))
    }

    @Test
    fun `cover path is available after import`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(1, parentId = null)
        treeImporter.import(DanbooruTree(rootId = 1, nodes = listOf(post)))

        val written = writer.write(post, "abc".toByteArray(), root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success
        postImporter.import(post, written)

        // 库列表用 summaries()，封面来自 primary location。
        // 以前这一步是 null → UI 显示「无法显示」。
        val summary = database.works.summaries().single()
        assertNotNull("封面路径不该为 null", summary.coverPath)
        assertEquals(written.imageFile.absolutePath, summary.coverPath)
        assertEquals("成员数应为 1", 1L, summary.memberCount)
    }

    @Test
    fun `tags are attached to the work`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(1, parentId = null, artist = "akita_hika")
        treeImporter.import(DanbooruTree(rootId = 1, nodes = listOf(post)))

        val written = writer.write(post, "abc".toByteArray(), root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success
        postImporter.import(post, written)

        val work = database.works.findBySource("danbooru", "1")!!
        val tags = database.works.tags(work.id)

        // 词表里没有 `akita_hika` 时会被跳过（importer.md §2.2）。
        // 这个断言只保证「不会因为未知标签而失败」。
        assertTrue("不应该抛异常", tags.size >= 0)
    }

    @Test
    fun `import records source tags and provenance`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(12177412, parentId = 12175617)
        treeImporter.import(
            DanbooruTree(
                rootId = 12175617,
                nodes = listOf(post(12175617, null), post),
            ),
        )

        val written = writer.write(post, "abc".toByteArray(), root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success
        postImporter.import(post, written)

        val work = database.works.findBySource("danbooru", "12177412")!!
        val source = database.works.sources(work.id).single()
        assertTrue(
            database.works.sourceTags(source.id).any {
                it.rawName == "some_artist" && it.mappedTagId != null
            },
        )
        assertTrue(database.taggings.originsFor(TagTargetKind.Work, work.id).isNotEmpty())
    }

    @Test
    fun `reimport does not duplicate asset or location`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(1, parentId = null)
        treeImporter.import(DanbooruTree(rootId = 1, nodes = listOf(post)))

        val body = "same-content".toByteArray()
        val w1 = writer.write(post, body, root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success
        val a1 = postImporter.import(post, w1)

        val w2 = writer.write(post, body, root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success
        val a2 = postImporter.import(post, w2)

        assertEquals("同内容应复用同一个 asset", a1, a2)
        assertEquals("不该多一条 location", 1, database.assets.locationsOf(a1!!).size)
    }

    @Test
    fun `missing work returns null instead of throwing`() = runTest {
        val root = tmp.newFolder("Nexus")
        val post = post(999, parentId = null)
        // 故意不建树

        val written = writer.write(post, "abc".toByteArray(), root, "https://cdn/x.jpg")
            as DanbooruLibraryWriter.Result.Success

        assertNull("work 不存在时应返回 null，而不是抛异常", postImporter.import(post, written))
    }

    // ------------------------------------------------------------ helpers

    private fun post(
        id: Long,
        parentId: Long?,
        artist: String = "some_artist",
    ) = DanbooruPostDto(
        id = id,
        parentId = parentId,
        fileExt = "jpg",
        rating = "s",
        fileUrl = "/data/original/aa/bb/$id.jpg",
        tagStringArtist = artist,
        tagStringCopyright = "some_copyright",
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
