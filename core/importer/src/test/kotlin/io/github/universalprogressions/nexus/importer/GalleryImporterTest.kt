package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class GalleryImporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: NexusDatabase
    private lateinit var importer: GalleryImporter

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
        importer = GalleryImporter(
            database = db,
            hasher = Sha256Hasher(),
            deviceId = "test-device",
            rootId = "test-root",
        )
    }

    // ---------------------------------------------------------------- helpers

    private fun gallery(vararg pages: Pair<String, String>): File {
        val dir = tempFolder.newFolder("gallery-${System.nanoTime()}")
        pages.forEach { (name, content) -> File(dir, name).writeText(content) }
        return dir
    }

    private fun sidecar(
        galleryId: Long = 691431,
        title: String = "Test Gallery",
        tags: List<NhentaiSidecar.Tag> = emptyList(),
    ) = NhentaiSidecar(
        galleryId = galleryId,
        url = "https://nhentai.net/g/$galleryId",
        titles = NhentaiSidecar.Titles(pretty = title),
        tags = tags,
    )

    private fun sidecarFile(dir: File, s: NhentaiSidecar): File =
        File(dir, NhentaiSidecar.FILE_NAME).apply { writeText(NhentaiSidecar.encode(s)) }

    /** 往词表里塞几个 tag，模拟已导入 Danbooru 词表的状态。 */
    private fun seedTags(vararg names: String) {
        names.forEach { name ->
            val normalized = io.github.universalprogressions.nexus.model.IdFactory
                .normalizeTagName(name)
            db.tags.insertIfAbsent(
                io.github.universalprogressions.nexus.model.Tag(
                    id = io.github.universalprogressions.nexus.model.IdFactory.forTagName(name),
                    name = normalized,
                ),
            )
        }
    }

    // ---------------------------------------------------------------- 基本导入

    @Test
    fun `imports every image as an asset in a sequence work`() = runTest {
        val dir = gallery(
            "1.jpg" to "page one",
            "2.jpg" to "page two",
            "3.jpg" to "page three",
        )
        val s = sidecar()

        val result = importer.import(dir, s, sidecarFile(dir, s))

        assertEquals(3, result.importedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(3L, db.assets.count())

        val work = db.works.findById(result.workId)
        assertNotNull(work)
        assertEquals("Test Gallery", work!!.title)
        assertEquals(3, db.works.membersOf(result.workId).size)
    }

    @Test
    fun `ignores non image files`() = runTest {
        val dir = gallery(
            "1.jpg" to "a",
            "2.jpg" to "b",
            "readme.txt" to "not an image",
            "cover.json" to "{}",
        )
        val s = sidecar()

        val result = importer.import(dir, s, sidecarFile(dir, s))

        assertEquals(2, result.importedCount)
    }

    @Test
    fun `fails on a directory with no images`() = runTest {
        val dir = tempFolder.newFolder("empty")
        File(dir, "notes.txt").writeText("nothing here")
        val s = sidecar()

        val result = importer.import(dir, s, sidecarFile(dir, s))

        assertEquals(0, result.importedCount)
    }

    // ---------------------------------------------------------------- 页序

    @Test
    fun `natural ordering puts 2 before 10`() {
        val files = listOf("10.jpg", "2.jpg", "1.jpg", "100.jpg")
            .map { File(tempFolder.root, it) }

        val sorted = files.sortedWith(NATURAL_ORDER).map { it.name }

        assertEquals(listOf("1.jpg", "2.jpg", "10.jpg", "100.jpg"), sorted)
    }

    @Test
    fun `files without numbers sort after numbered ones`() {
        val files = listOf("cover.jpg", "1.jpg", "2.jpg")
            .map { File(tempFolder.root, it) }

        val sorted = files.sortedWith(NATURAL_ORDER).map { it.name }

        assertEquals(listOf("1.jpg", "2.jpg", "cover.jpg"), sorted)
    }

    @Test
    fun `leading number extraction handles separators`() {
        assertEquals(12L, leadingNumber("page-12.jpg"))
        assertEquals(7L, leadingNumber("007.jpg"))
        assertEquals(null, leadingNumber("cover.jpg"))
    }

    // ---------------------------------------------------------------- 去重

    @Test
    fun `identical content across two folders reuses the asset`() = runTest {
        val a = gallery("1.jpg" to "same bytes")
        val b = gallery("1.jpg" to "same bytes")

        val s1 = sidecar(galleryId = 1)
        val r1 = importer.import(a, s1, sidecarFile(a, s1))
        val s2 = sidecar(galleryId = 2)
        val r2 = importer.import(b, s2, sidecarFile(b, s2))

        assertEquals(1L, db.assets.count())
        assertTrue("second import must reuse", r2.assets.single().reused)
        assertEquals(r1.assets.single().assetId, r2.assets.single().assetId)

        // 两个 work 都存在，各有自己的成员
        assertEquals(2L, db.works.count())
        assertEquals(2, db.assets.locationsOf(r1.assets.single().assetId).size)
    }

    @Test
    fun `distinct content creates distinct assets`() = runTest {
        val dir = gallery("1.jpg" to "aaa", "2.jpg" to "bbb")
        val s = sidecar()

        importer.import(dir, s, sidecarFile(dir, s))

        assertEquals(2L, db.assets.count())
    }

    // ---------------------------------------------------------------- 标签

    @Test
    fun `tags from the sidecar are attached to the work`() = runTest {
        seedTags("big breasts", "sole female")
        val dir = gallery("1.jpg" to "x")
        val s = sidecar(
            tags = listOf(
                NhentaiSidecar.Tag("big breasts", "general"),
                NhentaiSidecar.Tag("sole female", "general"),
            ),
        )

        val result = importer.import(dir, s, sidecarFile(dir, s))

        assertEquals(2, result.tagsApplied)

        val taggings = db.taggings.forTarget(TagTargetKind.Work, result.workId)
        assertEquals(2, taggings.size)
        assertTrue(taggings.all { it.review == TagReview.Accepted })
        assertTrue(taggings.all { it.source == TagSource.Import })

        val source = db.works.findSource("nhentai", "gallery", s.galleryId.toString())!!
        val sourceTags = db.works.sourceTags(source.id)
        assertEquals(setOf("big breasts", "sole female"), sourceTags.map { it.rawName }.toSet())
        assertTrue(sourceTags.all { it.rawCategory == "general" })
    }

    @Test
    fun `tags are not attached to individual assets`() = runTest {
        seedTags("big breasts")
        val dir = gallery("1.jpg" to "x", "2.jpg" to "y")
        val s = sidecar(tags = listOf(NhentaiSidecar.Tag("big breasts", "general")))

        val result = importer.import(dir, s, sidecarFile(dir, s))

        // 打在 work 上，不打在 asset 上 —— 一本漫画的标签描述整本
        result.assets.forEach { asset ->
            assertTrue(
                "asset ${asset.file.name} must not carry gallery tags",
                db.taggings.forTarget(TagTargetKind.Asset, asset.assetId).isEmpty(),
            )
        }
    }

    @Test
    fun `unknown tags are stored as source tags`() = runTest {
        // 词表里只有 big breasts，没有 not_in_vocabulary
        seedTags("big breasts")
        val dir = gallery("1.jpg" to "x")
        val s = sidecar(
            tags = listOf(
                NhentaiSidecar.Tag("big breasts", "general"),
                NhentaiSidecar.Tag("not_in_vocabulary", "general"),
            ),
        )

        val result = importer.import(dir, s, sidecarFile(dir, s))

        assertEquals("两个标签都应写入", 2, result.tagsApplied)
        val unknown = db.tags.findByName("not_in_vocabulary")
        assertNotNull("词表里没有的标签应被建为来源标签", unknown)
        assertEquals(0L, unknown!!.postCount)
        assertEquals(2L, db.tags.count())
    }

    // ---------------------------------------------------------------- 溯源

    @Test
    fun `writes versioned gallery source metadata`() = runTest {
        val dir = gallery("1.jpg" to "x")
        val s = sidecar(galleryId = 691431)

        importer.import(dir, s, sidecarFile(dir, s))

        val source = db.works.findSource("nhentai", "gallery", "691431")
        assertNotNull(source)
        assertEquals("https://nhentai.net/g/691431", source!!.url)
        assertNotNull(source.metadataJson)
        assertTrue(source.metadataJson!!.contains("\"payload_schema\""))
        assertFalse(source.metadataJson!!.contains("\"tags\""))
    }

    // ---------------------------------------------------------------- location

    @Test
    fun `locations record the real path and are primary`() = runTest {
        val dir = gallery("1.jpg" to "x")
        val s = sidecar()

        val result = importer.import(dir, s, sidecarFile(dir, s), runId = 42)

        val loc = db.assets.locationsOf(result.assets.single().assetId).single()
        assertEquals(File(dir, "1.jpg").absolutePath, loc.path)
        assertTrue(loc.isPrimary)
        assertEquals(42L, loc.lastSeenRun)
    }
}
