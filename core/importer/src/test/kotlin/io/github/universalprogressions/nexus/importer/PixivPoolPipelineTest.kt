package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.importer.layout.PoolSidecarV4
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import io.github.universalprogressions.nexus.pixiv.PixivIllustPage
import io.github.universalprogressions.nexus.pixiv.PixivImageFetcher
import io.github.universalprogressions.nexus.pixiv.PixivPageDownloader
import io.github.universalprogressions.nexus.pixiv.PixivTag
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.io.IOException
import java.util.Properties
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PixivPoolPipelineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: NexusDatabase
    private lateinit var importer: PixivPoolImporter
    private lateinit var root: File
    private lateinit var stagingRoot: File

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
        root = tmp.newFolder("Nexus")
        stagingRoot = File(root, ".nexus-staging")
    }

    @Test
    fun `multi page download creates Pool without Work and updater appends new page only`() = runTest {
        val two = pages(2)
        val fetcher = FakeFetcher(
            mutableMapOf(
                two[0].originalUrl to "one".toByteArray(),
                two[1].originalUrl to "two".toByteArray(),
            ),
        )
        val first = PixivPoolGalleryDownloader(
            importer = importer,
            organizer = PoolGalleryOrganizer(db),
            pageDownloader = PixivPageDownloader(fetcher, retries = 0),
            root = root,
        ).download(
            illust = illust(pageCount = 2),
            pages = two,
            stagingDir = File(stagingRoot, "pixiv-task"),
        )

        assertTrue(first.toString(), first is PixivGalleryResult.Downloaded)
        first as PixivGalleryResult.Downloaded
        assertTrue("多页 Pixiv 不应产生 Work", db.works.all().isEmpty())
        val pool = db.pools.findById(first.workId)!!
        assertEquals(2, db.pools.membersOf(pool.id).size)
        val targetDir = PoolGalleryOrganizer(db).organize(pool.id, root).let { r ->
            // 再次调用应幂等；上面已经写过一次 sidecar，这里只取目录。
            r.target.workDir
        }
        assertTrue(File(targetDir, "115093123_p0.jpg").isFile)
        assertTrue(File(targetDir, "115093123_p1.jpg").isFile)
        assertTrue(File(targetDir, ".nexus-pool.json").isFile)
        val sidecar = PoolSidecarV4.decodeOrNull(File(targetDir, ".nexus-pool.json").readText())!!
        assertEquals(2, sidecar.members.size)

        // 锚点未变化：不下载、不改成员，只刷新 metadata 与 sidecar。
        val metadataOnly = PixivPoolWorkUpdater(
            database = db,
            importer = importer,
            pageDownloader = PixivPageDownloader(fetcher, retries = 0),
            organizer = PoolGalleryOrganizer(db),
            root = root,
        ).update(
            illust = illust(title = "Title Changed", pageCount = 2),
            pages = two,
            stagingDir = File(stagingRoot, "pixiv-task"),
        )
        assertTrue(metadataOnly is PixivGalleryResult.Downloaded)
        assertTrue((metadataOnly as PixivGalleryResult.Downloaded).metadataOnly)
        assertEquals(2, db.pools.membersOf(pool.id).size)
        assertEquals(2, fetcher.calls.size)
        assertEquals("Title Changed", db.pools.findById(pool.id)?.title)

        // 页面增加：下载当前全部页，只追加新内容。
        val three = pages(3)
        fetcher.bytesByUrl[three[2].originalUrl] = "three".toByteArray()
        val updated = PixivPoolWorkUpdater(
            database = db,
            importer = importer,
            pageDownloader = PixivPageDownloader(fetcher, retries = 0),
            organizer = PoolGalleryOrganizer(db),
            root = root,
        ).update(
            illust = illust(title = "Title Changed", pageCount = 3),
            pages = three,
            stagingDir = File(stagingRoot, "pixiv-task"),
        )
        assertTrue(updated.toString(), updated is PixivGalleryResult.Downloaded)
        updated as PixivGalleryResult.Downloaded
        assertEquals(1, updated.newFiles)
        assertFalse(updated.metadataOnly)
        assertEquals(3, db.pools.membersOf(pool.id).size)
        assertTrue(File(targetDir, "115093123_p2.jpg").isFile)
        val sidecarText = File(targetDir, ".nexus-pool.json").readText()
        assertEquals(
            listOf("115093123_p0.jpg", "115093123_p1.jpg", "115093123_p2.jpg"),
            PoolSidecarV4.decodeOrNull(sidecarText)!!.members.map { it.name },
        )
        assertTrue(db.works.all().isEmpty())
    }

    private fun illust(
        title: String = "Test Illust",
        pageCount: Int,
    ) = PixivIllust(
        id = 115093123,
        illustType = 0,
        title = title,
        descriptionHtml = "<p>desc</p>",
        descriptionText = "desc",
        tags = listOf(PixivTag("tag")),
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

    private fun pages(count: Int) = (0 until count).map { index ->
        PixivIllustPage(
            pageIndex = index,
            originalUrl = "https://i.pximg.net/img-original/a_p$index.jpg",
            width = 100,
            height = 100,
        )
    }

    private class FakeFetcher(
        val bytesByUrl: MutableMap<String, ByteArray>,
    ) : PixivImageFetcher {
        val calls = mutableListOf<String>()

        override suspend fun fetch(url: String, destination: File) {
            calls += url
            val bytes = bytesByUrl[url] ?: throw IOException("no fixture for $url")
            destination.writeBytes(bytes)
        }
    }
}
