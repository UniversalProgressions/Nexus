package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.importer.layout.PoolSidecarV4
import io.github.universalprogressions.nexus.importer.layout.PoolSidecarV4Writer
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import io.github.universalprogressions.nexus.pixiv.PixivTag
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.util.Properties
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PixivPoolImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: NexusDatabase
    private lateinit var importer: PixivPoolImporter

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
        importer = PixivPoolImporter(
            database = db,
            hasher = Sha256Hasher(),
            deviceId = "test-device",
            rootId = "test-root",
            clock = { 1000L },
        )
    }

    @Test
    fun `multi page Pixiv imports as a source Pool without any Work and organizes v4 sidecar`() = runTest {
        val root = tmp.newFolder("Nexus")
        val staging = tmp.newFolder("staging")
        val p0 = File(staging, "115093123_p0.jpg").apply { writeText("one") }
        val p1 = File(staging, "115093123_p1.jpg").apply { writeText("two") }
        val p2 = File(staging, "115093123_p2.jpg").apply { writeText("one") }
        val tag = db.tags.resolveOrCreate("狐耳", "general")!!
        val illust = illust(
            tags = listOf(PixivTag("狐耳", "fox ears")),
            pageCount = 3,
        )

        val outcome = importer.import(
            illust = illust,
            files = listOf(p0, p1, p2),
            mappedTags = mapOf("狐耳" to tag),
        )!!

        assertTrue(outcome.createdPool)
        assertEquals(2, outcome.uniqueContentCount)
        assertEquals(1, outcome.duplicatePageCount)
        assertEquals(2, outcome.newFiles.size)
        assertTrue("多页 Pixiv 不再创建多成员 Work", db.works.all().isEmpty())
        val pool = db.pools.findById(outcome.poolId)!!
        assertEquals(PoolKind.PixivIllust, pool.kind)
        assertEquals(PoolAuthority.Source, pool.authority)
        assertEquals("Test Illust", pool.title)
        val members = db.pools.membersOf(outcome.poolId)
        assertEquals(outcome.newAssetIds, members.map { it.assetId })
        val source = db.pools.sourcesOf(outcome.poolId).single()
        assertEquals("illust", source.sourceKind)
        assertEquals("115093123", source.sourceId)
        assertTrue("metadata 应包含 page_count", "\"page_count\":3" in source.metadataJson.orEmpty())
        val sourceTag = db.pools.tagsOfSource(source.id).single()
        assertEquals("狐耳", sourceTag.rawName)
        assertEquals("fox ears", sourceTag.translatedName)
        assertEquals(tag.id, sourceTag.mappedTagId)
        assertTrue(
            db.taggings.forTarget(TagTargetKind.Pool, outcome.poolId)
                .any {
                    it.tagId == tag.id &&
                        it.source == TagSource.Import &&
                        it.review == TagReview.Accepted
                },
        )

        val organized = PoolGalleryOrganizer(db).organize(outcome.poolId, root)

        val targetDir = organized.target.workDir
        assertTrue(File(targetDir, "115093123_p0.jpg").isFile)
        assertTrue(File(targetDir, "115093123_p1.jpg").isFile)
        assertFalse("重复内容的页文件不进入 Pool", File(targetDir, "115093123_p2.jpg").exists())
        assertTrue(organized.sidecarFile.isFile)
        val decoded = PoolSidecarV4.decodeOrNull(organized.sidecarFile.readText(Charsets.UTF_8))!!
        assertEquals(
            listOf("115093123_p0.jpg", "115093123_p1.jpg"),
            decoded.members.map { it.name },
        )
        assertEquals("pixiv_illust", decoded.pool.kind)
        assertEquals("fox ears", decoded.sources.single().tags.single().translatedName)
        outcome.newAssetIds.forEach { assetId ->
            val location = db.assets.locationsOf(assetId).single()
            assertEquals(LocationKind.Managed, location.kind)
            assertTrue(location.isPrimary)
            assertTrue(location.path.startsWith(targetDir.absolutePath))
        }
        assertTrue("新管线不应生成 Work", db.works.all().isEmpty())

        // 更新：追加新页，保留已有成员顺序与已有目标文件。
        val p3 = File(staging, "115093123_p3.jpg").apply { writeText("three") }
        val second = importer.import(
            illust = illust(title = "Changed Title", pageCount = 4),
            files = listOf(p0, p1, p2, p3),
            mappedTags = emptyMap(),
        )!!
        assertFalse(second.createdPool)
        assertEquals(outcome.poolId, second.poolId)
        assertEquals(1, second.newFiles.size)
        assertEquals(3, second.uniqueContentCount)
        assertEquals(
            outcome.newAssetIds + second.newAssetIds.single(),
            db.pools.membersOf(outcome.poolId).map { it.assetId },
        )
        assertEquals("Changed Title", db.pools.findById(outcome.poolId)?.title)
        assertTrue(
            "\"page_count\":4" in db.pools.sourcesOf(outcome.poolId).single().metadataJson.orEmpty(),
        )

        val reorganized = PoolGalleryOrganizer(db).organize(outcome.poolId, root)
        assertEquals(1, reorganized.copiedFiles)
        assertTrue(File(targetDir, "115093123_p3.jpg").isFile)
        val decodedAgain = PoolSidecarV4.decodeOrNull(
            reorganized.sidecarFile.readText(Charsets.UTF_8),
        )!!
        assertEquals(
            listOf("115093123_p0.jpg", "115093123_p1.jpg", "115093123_p3.jpg"),
            decodedAgain.members.map { it.name },
        )
        assertTrue("重导入不应产生 Work", db.works.all().isEmpty())
    }

    @Test
    fun `metadata only update changes Pool source tags and sidecar without touching members`() = runTest {
        val root = tmp.newFolder("Nexus")
        val staging = tmp.newFolder("staging")
        val p0 = File(staging, "115093123_p0.jpg").apply { writeText("one") }
        val firstTag = db.tags.resolveOrCreate("old_tag", "general")!!
        val created = importer.import(
            illust = illust(tags = listOf(PixivTag("old_tag")), pageCount = 2),
            files = listOf(p0),
            mappedTags = mapOf("old_tag" to firstTag),
        )!!
        PoolGalleryOrganizer(db).organize(created.poolId, root)
        val membersBefore = db.pools.membersOf(created.poolId).map { it.assetId }
        val newTag = db.tags.resolveOrCreate("new_tag", "general")!!

        val updatedId = importer.updateMetadata(
            illust = illust(tags = listOf(PixivTag("new_tag")), pageCount = 2),
            mappedTags = mapOf("new_tag" to newTag),
        )
        assertNotNull(updatedId)
        PoolSidecarV4Writer(db).write(created.poolId, root)

        assertEquals(membersBefore, db.pools.membersOf(created.poolId).map { it.assetId })
        val source = db.pools.sourcesOf(created.poolId).single()
        assertEquals(listOf("new_tag"), db.pools.tagsOfSource(source.id).map { it.rawName })
        val sidecarPath = db.pools.findById(created.poolId)?.sidecarPath
        assertNotNull(sidecarPath)
        assertTrue(File(sidecarPath!!).isFile)
        assertTrue(db.works.all().isEmpty())
    }

    private fun illust(
        title: String = "Test Illust",
        tags: List<PixivTag> = emptyList(),
        pageCount: Int = 2,
    ) = PixivIllust(
        id = 115093123,
        illustType = 0,
        title = title,
        descriptionHtml = "<p>desc</p>",
        descriptionText = "desc",
        tags = tags,
        userId = "5995704",
        userName = "name",
        userAccount = "account",
        createDate = "2024-01-11T18:30:00+00:00",
        uploadDate = "2024-01-11T22:12:00+00:00",
        reuploadDate = null,
        width = 100,
        height = 100,
        pageCount = pageCount,
        xRestrict = 0,
        aiType = 0,
    )
}
