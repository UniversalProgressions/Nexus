package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.ehentai.EhentaiPage
import io.github.universalprogressions.nexus.ehentai.EhentaiPageImage
import io.github.universalprogressions.nexus.ehentai.EhentaiTag
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.importer.layout.PoolSidecarV4
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.nhentai.NhentaiGallery
import io.github.universalprogressions.nexus.nhentai.NhentaiImage
import io.github.universalprogressions.nexus.nhentai.NhentaiPage
import io.github.universalprogressions.nexus.nhentai.NhentaiTitles
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.util.Properties
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GalleryPoolPipelineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: NexusDatabase

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
    }

    @Test
    fun `nhentai direct download creates Gallery Pool with v4 sidecar and no Work`() = runTest {
        val hasher = Sha256Hasher()
        val root = tmp.newFolder("Nexus")
        val downloader = NhentaiPoolDirectDownloader(
            importer = NhentaiPoolImporter(db, hasher, "test-device", "test-root"),
            organizer = PoolGalleryOrganizer(db),
            fetcher = NhentaiPageFetcher { url, destination ->
                destination.writeText(if (url.endsWith("/1.jpg")) "page-one" else "page-two")
            },
            root = root,
        )
        val gallery = nhentaiGallery(
            pages = listOf(
                nhentaiPage(number = 2, path = "2.jpg"),
                nhentaiPage(number = 1, path = "1.jpg"),
            ),
        )

        val result = downloader.download(gallery)

        assertTrue(result.toString(), result is NhentaiPoolDirectResult.Success)
        result as NhentaiPoolDirectResult.Success
        val uuid = result.poolId.asUuidString()
        val workDir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
        assertEquals(workDir.absolutePath, result.target.workDir.absolutePath)
        assertEquals("page-one", File(workDir, "0001.jpg").readText())
        assertEquals("page-two", File(workDir, "0002.jpg").readText())
        assertTrue(File(workDir, ".nexus-pool.json").isFile)
        assertFalse("新 Pool 管线不写旧 v3 sidecar", File(workDir, ".nexus.json").exists())

        val pool = db.pools.findById(result.poolId)!!
        assertEquals(PoolKind.Gallery, pool.kind)
        assertEquals(PoolAuthority.Source, pool.authority)
        assertEquals("Test Gallery", pool.title)
        assertTrue("nhentai 不应创建多成员 Work", db.works.all().isEmpty())
        val members = db.pools.membersOf(result.poolId)
        assertEquals(2, members.size)
        assertTrue(
            members.all { db.assets.findById(it.assetId)?.fileSourceSite == "nhentai" },
        )
        val sidecar = PoolSidecarV4.decodeOrNull(File(workDir, ".nexus-pool.json").readText())!!
        assertEquals("gallery", sidecar.pool.kind)
        assertEquals(listOf("0001.jpg", "0002.jpg"), sidecar.members.map { it.name })
        val source = db.pools.sourcesOf(result.poolId).single()
        assertEquals("nhentai", source.site)
        assertEquals("gallery", source.sourceKind)
        assertEquals("691431", source.sourceId)
        assertTrue(File(root, ".nexus-staging").listFiles().isNullOrEmpty())
    }

    @Test
    fun `ehentai direct download creates Gallery Pool with source tags and no Work`() = runTest {
        val hasher = Sha256Hasher()
        val root = tmp.newFolder("Nexus")
        val source = FakeEhentaiSource()
        val downloader = EhentaiPoolGalleryDownloader(
            importer = EhentaiPoolImporter(db, hasher, "test-device", "test-root"),
            organizer = PoolGalleryOrganizer(db),
            source = source,
            root = root,
        )
        val gallery = ehentaiGallery(
            pages = listOf(
                EhentaiPage(2, "tok2", "https://e-hentai.org/s/tok2/4438041-2"),
                EhentaiPage(1, "tok1", "https://e-hentai.org/s/tok1/4438041-1"),
            ),
            tags = listOf(EhentaiTag("artist", "someone"), EhentaiTag("female", "collar")),
        )

        val result = downloader.download(gallery)

        assertTrue(result.toString(), result is EhentaiPoolDirectResult.Success)
        result as EhentaiPoolDirectResult.Success
        val uuid = result.poolId.asUuidString()
        val workDir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
        assertEquals(workDir.absolutePath, result.target.workDir.absolutePath)
        assertEquals("page-one", File(workDir, "0001.png").readText())
        assertEquals("page-two", File(workDir, "0002.png").readText())
        assertTrue(File(workDir, ".nexus-pool.json").isFile)
        assertFalse(File(workDir, ".nexus.json").exists())
        assertTrue("e-hentai 不应创建多成员 Work", db.works.all().isEmpty())

        val pool = db.pools.findById(result.poolId)!!
        assertEquals(PoolKind.Gallery, pool.kind)
        val members = db.pools.membersOf(result.poolId)
        assertEquals(2, members.size)
        assertTrue(members.all { db.assets.findById(it.assetId)?.fileSourceSite == "e-hentai" })
        val poolSource = db.pools.sourcesOf(result.poolId).single()
        assertEquals("e-hentai", poolSource.site)
        assertEquals("gallery", poolSource.sourceKind)
        assertEquals("4438041", poolSource.sourceId)
        assertTrue(poolSource.metadataJson.orEmpty().contains("\"gid\":4438041"))
        assertEquals(
            setOf("artist:someone", "female:collar"),
            db.pools.tagsOfSource(poolSource.id).map { it.rawName }.toSet(),
        )
        val sidecar = PoolSidecarV4.decodeOrNull(File(workDir, ".nexus-pool.json").readText())!!
        assertEquals(listOf("0001.png", "0002.png"), sidecar.members.map { it.name })
        assertEquals("e-hentai", sidecar.sources.single().site)
        assertTrue(File(root, ".nexus-staging").listFiles().isNullOrEmpty())
    }

    @Test
    fun `direct download failure leaves no Pool and cleans staging`() = runTest {
        val hasher = Sha256Hasher()
        val root = tmp.newFolder("Nexus")
        val downloader = NhentaiPoolDirectDownloader(
            importer = NhentaiPoolImporter(db, hasher, "test-device", "test-root"),
            organizer = PoolGalleryOrganizer(db),
            fetcher = NhentaiPageFetcher { url, destination ->
                if (url.endsWith("/2.jpg")) error("network down")
                destination.writeText("page-one")
            },
            root = root,
        )

        val result = downloader.download(
            nhentaiGallery(
                pages = listOf(
                    nhentaiPage(number = 1, path = "1.jpg"),
                    nhentaiPage(number = 2, path = "2.jpg"),
                ),
            ),
        )

        assertTrue(result is NhentaiPoolDirectResult.Failure)
        assertEquals(NhentaiDirectFailure.Download, (result as NhentaiPoolDirectResult.Failure).stage)
        assertTrue(db.pools.allIds().isEmpty())
        assertFalse(File(root, "gallery").exists())
        assertTrue(File(root, ".nexus-staging").listFiles().isNullOrEmpty())
    }

    private fun nhentaiGallery(pages: List<NhentaiPage>) = NhentaiGallery(
        galleryId = 691431,
        mediaId = "987654",
        titles = NhentaiTitles(pretty = "Test Gallery"),
        cover = NhentaiImage(url = "", width = 0, height = 0),
        tags = emptyList(),
        pages = pages,
    )

    private fun nhentaiPage(number: Int, path: String) = NhentaiPage(
        number = number,
        url = "https://i.nhentai.net/galleries/987654/$path",
        width = 100,
        height = 100,
    )

    private fun ehentaiGallery(
        pages: List<EhentaiPage>,
        tags: List<EhentaiTag> = emptyList(),
    ) = EhentaiGallery(
        gid = 4438041,
        token = "11f3c6ce26",
        url = "https://e-hentai.org/g/4438041/11f3c6ce26/",
        title = "Test Gallery",
        pageCount = pages.size,
        pages = pages,
        tags = tags,
        fetchedAt = 1234L,
    )

    private class FakeEhentaiSource : EhentaiImageSource {
        override suspend fun resolvePageImage(page: EhentaiPage): EhentaiPageImage =
            EhentaiPageImage(
                pageIndex = page.index,
                url = "https://cdn.example/${page.index}.png",
                width = 100,
                height = 100,
            )

        override suspend fun downloadImage(url: String, destination: File) {
            destination.writeText(if (url.endsWith("/1.png")) "page-one" else "page-two")
        }
    }
}
