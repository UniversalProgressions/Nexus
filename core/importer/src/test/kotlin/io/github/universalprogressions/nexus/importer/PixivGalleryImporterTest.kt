package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3
import io.github.universalprogressions.nexus.importer.layout.GalleryWorkCommitter
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryWriter
import io.github.universalprogressions.nexus.importer.layout.WorkSidecarV4
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import io.github.universalprogressions.nexus.pixiv.PixivTag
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
import java.util.Properties

class PixivGalleryImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: NexusDatabase
    private lateinit var importer: PixivGalleryImporter

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
        importer = PixivGalleryImporter(
            database = db,
            hasher = Sha256Hasher(),
            deviceId = "test-device",
            rootId = "test-root",
            clock = { 1000L },
        )
    }

    private fun illust(
        id: Long = 115093123,
        title: String = "Test Illust",
        tags: List<PixivTag> = emptyList(),
        uploadDate: String = "2024-01-11T22:12:00+00:00",
        reuploadDate: String? = null,
        pageCount: Int = 2,
    ) = PixivIllust(
        id = id,
        illustType = 0,
        title = title,
        descriptionHtml = "<p>desc</p>",
        descriptionText = "desc",
        tags = tags,
        userId = "5995704",
        userName = "name",
        userAccount = "account",
        createDate = "2024-01-11T18:30:00+00:00",
        uploadDate = uploadDate,
        reuploadDate = reuploadDate,
        width = 100,
        height = 100,
        pageCount = pageCount,
        xRestrict = 1,
        aiType = 0,
    )

    private fun page(name: String, content: String): File =
        File(tmp.newFolder("stage-${System.nanoTime()}"), name).apply { writeText(content) }

    @Test
    fun `pages keep order and identical content is kept once`() = runTest {
        val p0 = page("115093123_p0.jpg", "one")
        val p1 = page("115093123_p1.jpg", "two")
        val p2 = page("115093123_p2.jpg", "one")

        val outcome = importer.import(illust(), listOf(p0, p1, p2))!!

        assertTrue(outcome.createdWork)
        assertEquals(2, outcome.uniqueContentCount)
        assertEquals(1, outcome.duplicatePageCount)
        assertEquals(listOf("115093123_p0.jpg", "115093123_p1.jpg"), outcome.newFiles.map { it.name })

        val members = db.works.members(outcome.workId)
        assertEquals(2, members.size)
        assertEquals(listOf(0, 1), members.map { it.position })
        assertEquals(
            listOf(p0.absolutePath, p1.absolutePath),
            members.map { it.path },
        )
        assertEquals(2L, db.assets.count())

        val stored = db.works.findSource("pixiv", "illust", "115093123")!!
        assertEquals(outcome.workId, stored.workId)
        val metadata = stored.metadataJson!!
        assertTrue(metadata.contains("\"payload_schema\":\"pixiv.illust.v1\""))
        assertTrue(metadata.contains("\"upload_date\":\"2024-01-11T22:12:00+00:00\""))
        assertTrue(metadata.contains("\"page_count\":2"))
        assertFalse(metadata.contains("\"tags\""))
        assertEquals("Test Illust", db.works.findById(outcome.workId)!!.title)
    }

    @Test
    fun `source tags store raw names, canonical mapping and provenance`() = runTest {
        val fox = db.tags.resolveOrCreate("fox_ears", "general")!!
        val p0 = page("p0.jpg", "one")
        val tags = listOf(
            PixivTag("狐耳", "fox ears"),
            PixivTag("野獣"),
            PixivTag("未映射"),
        )

        val outcome = importer.import(
            illust(tags = tags, pageCount = 1),
            listOf(p0),
            mappedTags = mapOf("狐耳" to fox, "野獣" to null),
        )!!

        val source = db.works.findSource("pixiv", "illust", "115093123")!!
        val sourceTags = db.works.sourceTags(source.id).associateBy { it.rawName }
        assertEquals(3, sourceTags.size)
        assertEquals(fox.id, sourceTags.getValue("狐耳").mappedTagId)
        assertEquals("fox ears", sourceTags.getValue("狐耳").translatedName)
        assertNull(sourceTags.getValue("野獣").mappedTagId)
        assertNull(sourceTags.getValue("未映射").mappedTagId)

        val taggings = db.taggings.forTarget(TagTargetKind.Work, outcome.workId)
        assertEquals(listOf(fox.id), taggings.map { it.tagId })
        assertEquals(TagSource.Import, taggings.single().source)
        assertEquals(TagReview.Accepted, taggings.single().review)

        val origins = db.taggings.originsFor(TagTargetKind.Work, outcome.workId)
        assertEquals(1, origins.size)
        assertEquals(fox.id, origins.single().tagId)
        assertEquals(source.id, origins.single().workSourceId)
        assertEquals(TagSource.Import, origins.single().source)
    }

    @Test
    fun `missing mapping key keeps previous canonical mapping, present null clears it`() = runTest {
        val fox = db.tags.resolveOrCreate("fox_ears", "general")!!
        val p0 = page("p0.jpg", "one")
        val first = importer.import(
            illust(tags = listOf(PixivTag("狐耳")), pageCount = 1),
            listOf(p0),
            mappedTags = mapOf("狐耳" to fox),
        )!!

        importer.import(
            illust(tags = listOf(PixivTag("狐耳")), pageCount = 1),
            listOf(p0),
            mappedTags = emptyMap(),
        )
        var source = db.works.findSource("pixiv", "illust", "115093123")!!
        assertEquals(fox.id, db.works.sourceTags(source.id).single().mappedTagId)

        importer.import(
            illust(tags = listOf(PixivTag("狐耳")), pageCount = 1),
            listOf(p0),
            mappedTags = mapOf("狐耳" to null),
        )
        source = db.works.findSource("pixiv", "illust", "115093123")!!
        assertNull(db.works.sourceTags(source.id).single().mappedTagId)
        assertNotNull(db.tags.findById(fox.id))
        assertEquals(first.workId, source.workId)
    }

    @Test
    fun `update appends only new content hashes and never drops existing members`() = runTest {
        val p0 = page("115093123_p0.jpg", "one")
        val p1 = page("115093123_p1.jpg", "two")
        val first = importer.import(illust(), listOf(p0, p1))!!
        assertEquals(listOf(p0, p1), first.newFiles)

        // 同一来源再次导入：内容完全相同，不新增成员。
        val same = importer.import(illust(), listOf(p0, p1))!!
        assertEquals(first.workId, same.workId)
        assertFalse(same.createdWork)
        assertTrue(same.newFiles.isEmpty())
        assertEquals(2, db.works.members(first.workId).size)

        // 页数增加并出现新哈希：只追加新内容，旧成员保持原样。
        val p2 = page("115093123_p2.jpg", "three")
        val extended = importer.import(
            illust(pageCount = 3, reuploadDate = "2024-02-01T00:00:00+00:00"),
            listOf(p0, p1, p2),
        )!!
        assertEquals(first.workId, extended.workId)
        assertEquals(listOf(p2.absolutePath), extended.newFiles.map { it.absolutePath })
        assertEquals(3, extended.uniqueContentCount)
        assertEquals(0, extended.duplicatePageCount)

        val members = db.works.members(extended.workId)
        assertEquals(listOf(p0, p1, p2).map { it.absolutePath }, members.map { it.path })
        assertEquals(listOf(0, 1, 2), members.map { it.position })
        assertEquals("115093123", db.works.sources(first.workId).single().sourceId)
    }

    @Test
    fun `organize places pixiv work in two-level gallery and writes v3 sidecar`() = runTest {
        val fox = db.tags.resolveOrCreate("fox_ears", "general")!!
        val p0 = page("115093123_p0.jpg", "one")
        val p1 = page("115093123_p1.jpg", "two")
        val outcome = importer.import(
            illust(tags = listOf(PixivTag("狐耳", "fox ears"))),
            listOf(p0, p1),
            mappedTags = mapOf("狐耳" to fox),
        )!!

        val root = tmp.newFolder("Nexus")
        val organizer = LibraryOrganizer(db, LibraryWriter(Sha256Hasher()))
        val result = organizer.organize(
            workId = outcome.workId,
            root = root,
            style = LibraryOrganizer.Style(site = "pixiv", workId = "115093123", kind = "illust"),
        )

        assertTrue(result.toString(), result is LibraryOrganizer.Result.Success)
        result as LibraryOrganizer.Result.Success

        val uuid = outcome.workId.asUuidString()
        val workDir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
        assertEquals(workDir.canonicalFile, result.target.workDir.canonicalFile)
        assertEquals("one", File(workDir, "115093123_p0.jpg").readText())
        assertEquals("two", File(workDir, "115093123_p1.jpg").readText())
        assertFalse(File(root, "pixiv").exists())

        val sidecarText = File(workDir, ".nexus.json").readText()
        val sidecar = GallerySidecarV3.decodeOrNull(sidecarText)!!
        assertEquals(3, sidecar.schema)
        assertEquals("pixiv", sidecar.fileSourceSite)
        assertEquals(uuid, sidecar.work.id)
        assertEquals("Test Illust", sidecar.work.title)
        assertEquals(
            listOf("115093123_p0.jpg", "115093123_p1.jpg"),
            sidecar.files.map { it.name },
        )
        val source = sidecar.sources.single()
        assertEquals("pixiv", source.site)
        assertEquals("illust", source.sourceKind)
        assertEquals("115093123", source.sourceId)
        assertEquals("https://www.pixiv.net/artworks/115093123", source.url)
        assertEquals("pixiv.illust.v1", source.metadata?.get("payload_schema")?.toString()?.trim('"'))
        assertEquals("狐耳", source.tags.single().rawName)
        assertEquals("fox ears", source.tags.single().translatedName)
        assertFalse("canonical mapping must not be written to sidecar", sidecarText.contains("fox_ears"))

        val members = db.works.members(outcome.workId)
        assertEquals(listOf(0, 1), members.map { it.position })
        members.forEach { member ->
            val location = db.assets.locationsOf(member.assetId).single()
            assertEquals(LocationKind.Managed, location.kind)
            assertEquals(workDir.absolutePath, File(location.path).parentFile.absolutePath)
        }
    }

    @Test
    fun `gallery commit writes confirmed work artist relations to sidecar without re-downloading`() = runTest {
        val p0 = page("115093123_p0.jpg", "one")
        val outcome = importer.import(illust(pageCount = 1), listOf(p0))!!
        val root = tmp.newFolder("Nexus")
        val organizer = LibraryOrganizer(db, LibraryWriter(Sha256Hasher()))
        organizer.organize(
            workId = outcome.workId,
            root = root,
            style = LibraryOrganizer.Style(
                site = "pixiv",
                workId = "115093123",
                kind = "illust",
                preserveMemberOrder = true,
            ),
        ) as LibraryOrganizer.Result.Success
        db.artists.bindWorkArtist(outcome.workId, 148975, origin = "pixiv_user_id", createdAt = 5L)
        db.artists.bindWorkArtist(outcome.workId, 555, origin = "manual", createdAt = 6L)

        val commit = GalleryWorkCommitter(db, LibraryWriter(Sha256Hasher()), root)
            .commit(outcome.workId)

        assertTrue(commit.toString(), commit is GalleryWorkCommitter.Result.Success)
        val workDir = galleryDir(root, outcome.workId)
        val sidecar = GallerySidecarV3.decodeOrNull(File(workDir, ".nexus.json").readText())!!
        assertEquals(
            setOf(148975L to "pixiv_user_id", 555L to "manual"),
            sidecar.artists.map { it.artistId to it.origin }.toSet(),
        )
        assertEquals(listOf("115093123_p0.jpg"), sidecar.files.map { it.name })
        assertEquals("one", File(workDir, "115093123_p0.jpg").readText())

        val v4File = File(workDir, "115093123_p0.jpg.nexus-work.json")
        assertTrue(v4File.isFile)
        val v4 = WorkSidecarV4.decodeOrNull(v4File.readText())!!
        assertEquals(
            "Work v4 只写来源 artists，manual 留在用户层",
            listOf(148975L to "pixiv_user_id"),
            v4.artists.map { it.artistId to it.origin },
        )
        assertTrue("单页 Pixiv 不应生成 Pool", db.pools.findById(outcome.workId) == null)
    }

    private fun galleryDir(root: File, workId: Id): File {
        val uuid = workId.asUuidString()
        return File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
    }
}
