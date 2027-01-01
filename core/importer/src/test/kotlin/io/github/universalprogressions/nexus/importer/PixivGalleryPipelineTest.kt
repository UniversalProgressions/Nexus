package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3
import io.github.universalprogressions.nexus.importer.layout.GalleryWorkCommitter
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryWriter
import io.github.universalprogressions.nexus.importer.layout.PoolSidecarV4
import io.github.universalprogressions.nexus.importer.layout.isGalleryWorkComplete
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import io.github.universalprogressions.nexus.pixiv.PixivIllustPage
import io.github.universalprogressions.nexus.pixiv.PixivImageFetcher
import io.github.universalprogressions.nexus.pixiv.PixivPageDownloader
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
import java.io.IOException
import java.util.Properties

class PixivGalleryPipelineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: NexusDatabase
    private lateinit var importer: PixivGalleryImporter
    private lateinit var root: File
    private lateinit var stagingRoot: File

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
        root = tmp.newFolder("Nexus")
        stagingRoot = File(root, ".nexus-staging")
    }

    private fun illust(
        title: String = "Test Illust",
        tags: List<PixivTag> = emptyList(),
        uploadDate: String = "2024-01-11T22:12:00+00:00",
        reuploadDate: String? = null,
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
        uploadDate = uploadDate,
        reuploadDate = reuploadDate,
        width = 100,
        height = 100,
        pageCount = pageCount,
        xRestrict = 0,
        aiType = 0,
    )

    private fun pages(count: Int) = (0 until count).map { index ->
        PixivIllustPage(
            pageIndex = index,
            originalUrl = "https://i.pximg.net/img-original/a_p$index.jpg",
            width = 100,
            height = 100,
        )
    }

    private class FakeFetcher(
        private val bytesByUrl: MutableMap<String, ByteArray>,
    ) : PixivImageFetcher {
        val calls = mutableListOf<String>()
        var failOn: String? = null

        override suspend fun fetch(url: String, destination: File) {
            calls += url
            if (url == failOn) throw IOException("boom")
            val bytes = bytesByUrl[url] ?: throw IOException("no fixture for $url")
            destination.writeBytes(bytes)
        }
    }

    private fun stage(name: String = "pixiv-task"): File = File(stagingRoot, name)

    private fun galleryDir(workId: io.github.universalprogressions.nexus.model.Id): File {
        val uuid = workId.asUuidString()
        return File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
    }

    private fun downloader(fetcher: PixivImageFetcher) = PixivGalleryDownloader(
        importer = importer,
        organizer = LibraryOrganizer(db, LibraryWriter(Sha256Hasher())),
        pageDownloader = PixivPageDownloader(fetcher = fetcher, retries = 0),
        root = root,
    )

    private fun updater(fetcher: PixivImageFetcher) = PixivWorkUpdater(
        database = db,
        importer = importer,
        pageDownloader = PixivPageDownloader(fetcher = fetcher, retries = 0),
        committer = GalleryWorkCommitter(db, LibraryWriter(Sha256Hasher()), root),
        stagingRoot = stagingRoot,
    )

    @Test
    fun `successful download writes gallery and folds duplicate pages`() = runTest {
        val fetcher = FakeFetcher(
            mutableMapOf(
                pages(2)[0].originalUrl to "same".toByteArray(),
                pages(2)[1].originalUrl to "same".toByteArray(),
            ),
        )

        val result = downloader(fetcher).download(
            illust(pageCount = 2),
            pages(2),
            stagingDir = stage(),
        )

        assertTrue(result.toString(), result is PixivGalleryResult.Downloaded)
        result as PixivGalleryResult.Downloaded
        assertEquals(1, result.uniqueContentCount)
        assertEquals(1, result.duplicatePageCount)
        assertEquals(1, result.newFiles)
        assertFalse(result.metadataOnly)
        assertEquals(2, fetcher.calls.size)

        val workDir = galleryDir(result.workId)
        assertTrue(File(workDir, "115093123_p0.jpg").isFile)
        assertFalse("折叠的重复页不保留第二份文件", File(workDir, "115093123_p1.jpg").exists())
        val sidecar = GallerySidecarV3.decodeOrNull(File(workDir, ".nexus.json").readText())!!
        assertEquals(listOf("115093123_p0.jpg"), sidecar.files.map { it.name })
        assertEquals(2, sidecar.sources.single().metadata?.get("page_count")?.toString()?.toInt())
        assertEquals(1, db.works.members(result.workId).size)
        assertEquals(
            "多页 Pixiv 在新模型中应是 Pool",
            listOf("115093123_p0.jpg"),
            db.pools.membersOf(result.workId).map { member ->
                db.assets.locationsOf(member.assetId)
                    .first { it.isPrimary }
                    .path
                    .let { File(it).name }
            },
        )
        val poolSidecar = File(workDir, ".nexus-pool.json")
        assertTrue("整理后应写出来源 Pool v4 sidecar", poolSidecar.isFile)
        assertEquals(
            listOf("115093123_p0.jpg"),
            PoolSidecarV4.decodeOrNull(poolSidecar.readText())!!.members.map { it.name },
        )
        assertFalse("成功提交后清理 staging", stage().exists())
    }

    @Test
    fun `failed page creates no work and retry reuses completed staging pages`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "one".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
            ),
        )
        fetcher.failOn = two[1].originalUrl

        val first = downloader(fetcher).download(illust(), two, stagingDir = stage())

        assertTrue(first is PixivGalleryResult.Failure)
        assertNull(db.works.findSource("pixiv", "illust", "115093123"))
        assertEquals(0L, db.assets.count())
        assertTrue(File(stage(), "115093123_p0.jpg").isFile)
        assertFalse(File(stage(), "115093123_p1.jpg").exists())
        assertFalse(File(stage(), "115093123_p1.jpg.part").exists())

        val beforeRetry = fetcher.calls.size
        fetcher.failOn = null
        val second = downloader(fetcher).download(illust(), two, stagingDir = stage())

        assertTrue(second.toString(), second is PixivGalleryResult.Downloaded)
        second as PixivGalleryResult.Downloaded
        assertEquals(listOf(two[1].originalUrl), fetcher.calls.drop(beforeRetry))
        val members = db.works.members(second.workId)
        assertEquals(listOf("115093123_p0.jpg", "115093123_p1.jpg"), members.map { File(it.path!!).name })
        assertFalse(stage().exists())
    }

    @Test
    fun `unchanged anchor refreshes metadata and sidecar without downloading pages`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "same".toByteArray(),
                two[1].originalUrl to "same".toByteArray(),
            ),
        )
        val initial = downloader(fetcher).download(illust(), two, stagingDir = stage("initial"))
            as PixivGalleryResult.Downloaded
        // 初始两页内容相同 → 只保留一份，但来源 page_count 仍是 2；不能靠本地文件数判断更新。
        assertEquals(1, db.works.members(initial.workId).size)
        val callsAfterInitial = fetcher.calls.size
        val workDir = galleryDir(initial.workId)
        val before = File(workDir, "115093123_p0.jpg").readBytes()

        val updated = updater(fetcher).update(
            illust(title = "Renamed", pageCount = 2),
            pages = emptyList(),
            stagingDir = stage("update"),
        ) as PixivGalleryResult.Downloaded

        assertTrue(updated.metadataOnly)
        assertEquals(0, updated.newFiles)
        assertEquals(callsAfterInitial, fetcher.calls.size)
        val metadata = db.works.findSource("pixiv", "illust", "115093123")!!.metadataJson!!
        assertTrue(metadata.contains("\"title\":\"Renamed\""))
        val sidecar = GallerySidecarV3.decodeOrNull(File(workDir, ".nexus.json").readText())!!
        assertEquals("Renamed", sidecar.sources.single().metadata?.get("title")?.toString()?.trim('"'))
        assertEquals(listOf("115093123_p0.jpg"), sidecar.files.map { it.name })
        assertTrue(before.contentEquals(File(workDir, "115093123_p0.jpg").readBytes()))
        assertEquals(1, db.works.members(initial.workId).size)
    }

    @Test
    fun `changed anchor appends only new content and keeps old members`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "one".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
            ),
        )
        val initial = downloader(fetcher).download(
            illust(pageCount = 2),
            two,
            stagingDir = stage("initial"),
        ) as PixivGalleryResult.Downloaded
        val workDir = galleryDir(initial.workId)

        // 页数不变但第一页内容被替换：uploadDate 变化 → 全量核对，只追加新哈希。
        val threePages = pages(3)
        val newFetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "one".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
                threePages[2].originalUrl to "three".toByteArray(),
            ),
        )
        val updated = updater(newFetcher).update(
            illust(uploadDate = "2024-05-01T00:00:00+00:00", pageCount = 3),
            pages = threePages,
            stagingDir = stage("update1"),
        ) as PixivGalleryResult.Downloaded

        assertFalse(updated.metadataOnly)
        assertEquals(1, updated.newFiles)
        assertTrue(File(workDir, "115093123_p0.jpg").isFile)
        assertTrue(File(workDir, "115093123_p1.jpg").isFile)
        assertTrue(File(workDir, "115093123_p2.jpg").isFile)
        val sidecar = GallerySidecarV3.decodeOrNull(File(workDir, ".nexus.json").readText())!!
        assertEquals(
            listOf("115093123_p0.jpg", "115093123_p1.jpg", "115093123_p2.jpg"),
            sidecar.files.map { it.name },
        )
        assertEquals(listOf(0, 1, 2), db.works.members(initial.workId).map { it.position })
        assertEquals(3, sidecar.sources.single().metadata?.get("page_count")?.toString()?.toInt())
    }

    @Test
    fun `replacing a page keeps old image and appends a suffixed copy`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "one".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
            ),
        )
        val initial = downloader(fetcher).download(illust(), two, stagingDir = stage("initial"))
            as PixivGalleryResult.Downloaded
        val workDir = galleryDir(initial.workId)

        val replacement = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "NEW-ONE".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
            ),
        )
        val updated = updater(replacement).update(
            illust(uploadDate = "2024-06-01T00:00:00+00:00", pageCount = 2),
            two,
            stagingDir = stage("update"),
        ) as PixivGalleryResult.Downloaded

        assertEquals(1, updated.newFiles)
        assertEquals("one", File(workDir, "115093123_p0.jpg").readText())
        assertEquals("NEW-ONE", File(workDir, "115093123_p0_1.jpg").readText())
        assertEquals("two", File(workDir, "115093123_p1.jpg").readText())
        val sidecar = GallerySidecarV3.decodeOrNull(File(workDir, ".nexus.json").readText())!!
        assertEquals(
            listOf("115093123_p0.jpg", "115093123_p1.jpg", "115093123_p0_1.jpg"),
            sidecar.files.map { it.name },
        )
        val members = db.works.members(initial.workId)
        assertEquals(3, members.size)
        assertEquals(listOf(0, 1, 2), members.map { it.position })
        members.forEach { member ->
            assertTrue(db.assets.locationsOf(member.assetId).any { it.kind == LocationKind.Managed })
        }
    }

    @Test
    fun `force full check downloads all pages even when anchor is unchanged`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "one".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
            ),
        )
        val initial = downloader(fetcher).download(illust(), two, stagingDir = stage("initial"))
            as PixivGalleryResult.Downloaded
        val callsBefore = fetcher.calls.size

        val forced = updater(fetcher).update(
            illust(),
            two,
            forceFullCheck = true,
            stagingDir = stage("force"),
        ) as PixivGalleryResult.Downloaded

        assertFalse(forced.metadataOnly)
        assertEquals(0, forced.newFiles)
        assertEquals(initial.workId, forced.workId)
        assertEquals(two.size, fetcher.calls.size - callsBefore)
        assertEquals(2, db.works.members(initial.workId).size)
        assertFalse(stage("force").exists())
    }

    @Test
    fun `full check compares hashes rather than trusting local file count`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "same".toByteArray(),
                two[1].originalUrl to "same".toByteArray(),
            ),
        )
        val initial = downloader(fetcher).download(illust(pageCount = 2), two, stagingDir = stage("initial"))
            as PixivGalleryResult.Downloaded
        assertEquals(1, db.works.members(initial.workId).size)

        // 锚点不匹配但内容仍是同一份：本地 1 个成员、来源 2 页也不产生“更新”。
        val changedButSame = updater(fetcher).update(
            illust(uploadDate = "2024-07-01T00:00:00+00:00", pageCount = 2),
            two,
            stagingDir = stage("update"),
        ) as PixivGalleryResult.Downloaded

        assertFalse(changedButSame.metadataOnly)
        assertEquals(0, changedButSame.newFiles)
        assertEquals(1, db.works.members(initial.workId).size)
        val sidecar = GallerySidecarV3.decodeOrNull(File(galleryDir(initial.workId), ".nexus.json").readText())!!
        assertEquals(1, sidecar.files.size)
    }

    @Test
    fun `one hundred and seven page work completes in page order`() = runTest {
        val many = pages(107)
        val fetcher = FakeFetcher(
            many.associate { page -> page.originalUrl to "bytes-${page.pageIndex}".toByteArray() }
                .toMutableMap(),
        )

        val result = downloader(fetcher).download(
            illust(pageCount = 107),
            many,
            stagingDir = stage("many"),
        )

        assertTrue(result.toString(), result is PixivGalleryResult.Downloaded)
        result as PixivGalleryResult.Downloaded
        assertEquals(107, result.newFiles)
        assertEquals(107, result.uniqueContentCount)
        val members = db.works.members(result.workId)
        assertEquals(107, members.size)
        assertEquals((0 until 107).toList(), members.map { it.position })
        assertEquals(
            (0 until 107).map { "115093123_p$it.jpg" },
            members.map { File(it.path!!).name },
        )
        val sidecar = GallerySidecarV3.decodeOrNull(
            File(galleryDir(result.workId), ".nexus.json").readText(),
        )!!
        assertEquals(107, sidecar.files.size)
        assertEquals("115093123_p0.jpg", sidecar.files.first().name)
        assertEquals("115093123_p106.jpg", sidecar.files.last().name)
        assertFalse(stage("many").exists())
    }

    @Test
    fun `metadata only refresh updates source tags and canonical provenance`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "one".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
            ),
        )
        val initial = downloader(fetcher).download(illust(), two, stagingDir = stage("initial"))
            as PixivGalleryResult.Downloaded
        val fox = db.tags.resolveOrCreate("fox_ears", "general")!!

        updater(fetcher).update(
            illust(tags = listOf(PixivTag("狐耳", "fox ears")), pageCount = 2),
            pages = emptyList(),
            mappedTags = mapOf("狐耳" to fox),
        )

        val source = db.works.findSource("pixiv", "illust", "115093123")!!
        val sourceTag = db.works.sourceTags(source.id).single()
        assertEquals("狐耳", sourceTag.rawName)
        assertEquals(fox.id, sourceTag.mappedTagId)
        val origins = db.taggings.originsFor(
            io.github.universalprogressions.nexus.model.TagTargetKind.Work,
            initial.workId,
        )
        assertEquals(listOf(fox.id), origins.map { it.tagId })
        val sidecar = GallerySidecarV3.decodeOrNull(
            File(galleryDir(initial.workId), ".nexus.json").readText(),
        )!!
        assertEquals(1, sidecar.sources.single().tags.size)
        assertEquals("狐耳", sidecar.sources.single().tags.single().rawName)
        assertEquals(2, sidecar.files.size)
    }

    @Test
    fun `download path repairs a failed organizer whose staging was deleted`() = runTest {
        val many = pages(12)
        val fetcher = FakeFetcher(
            many.associate { page -> page.originalUrl to "bytes-${page.pageIndex}".toByteArray() }
                .toMutableMap(),
        )
        val initial = downloader(fetcher).download(
            illust(pageCount = 12),
            many,
            stagingDir = stage("initial"),
        ) as PixivGalleryResult.Downloaded
        val workDir = galleryDir(initial.workId)
        assertTrue(isGalleryWorkComplete(db, initial.workId, root))

        // 模拟旧版本失败后的中间状态：文件在 gallery 且 sidecar 存在，但数据库
        // location 仍指向已删除的 staging，sidecar files 也是旧的字典序。
        val brokenStage = stage("broken")
        val members = db.works.members(initial.workId)
        members.forEach { member ->
            val asset = db.assets.findById(member.assetId)!!
            db.assets.locationsOf(asset.id).forEach { db.assets.deleteLocation(it.id) }
            val locationId = IdFactory.random()
            db.assets.insertLocation(
                AssetLocation(
                    id = locationId,
                    assetId = asset.id,
                    deviceId = "test-device",
                    path = File(brokenStage, File(member.path!!).name).absolutePath,
                    rootId = "test-root",
                    size = asset.byteSize,
                    mtimeSeconds = 0L,
                    kind = LocationKind.Original,
                    isPrimary = true,
                    isMissing = false,
                ),
            )
            db.assets.promoteToPrimary(asset.id, locationId)
        }
        val work = db.works.findById(initial.workId)!!
        db.works.updatePlacement(
            id = initial.workId,
            layout = work.layout,
            folderPath = brokenStage.absolutePath,
            sidecarPath = null,
        )
        val sidecarFile = File(workDir, ".nexus.json")
        val sidecar = GallerySidecarV3.decodeOrNull(sidecarFile.readText())!!
        sidecarFile.writeText(
            GallerySidecarV3.encode(sidecar.copy(files = sidecar.files.sortedBy { it.name })),
        )
        assertFalse(isGalleryWorkComplete(db, initial.workId, root))

        val repaired = downloader(fetcher).download(
            illust(pageCount = 12),
            many,
            stagingDir = brokenStage,
        )

        assertTrue(repaired.toString(), repaired is PixivGalleryResult.Downloaded)
        repaired as PixivGalleryResult.Downloaded
        assertEquals(0, repaired.newFiles)
        assertTrue(isGalleryWorkComplete(db, initial.workId, root))
        val fixedSidecar = GallerySidecarV3.decodeOrNull(sidecarFile.readText())!!
        assertEquals(many.map { "115093123_p${it.pageIndex}.jpg" }, fixedSidecar.files.map { it.name })
        assertEquals((0 until 12).toList(), db.works.members(initial.workId).map { it.position })
        db.works.members(initial.workId).forEach { member ->
            val location = db.assets.locationsOf(member.assetId).single()
            assertEquals(LocationKind.Managed, location.kind)
            assertTrue(File(location.path).canonicalPath.startsWith(workDir.canonicalPath))
        }
        assertEquals(12, workDir.listFiles()!!.count { it.name.endsWith(".jpg") })
    }
}
