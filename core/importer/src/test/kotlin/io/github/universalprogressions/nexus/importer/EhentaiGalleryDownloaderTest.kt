package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.ehentai.EhentaiPage
import io.github.universalprogressions.nexus.ehentai.EhentaiPageImage
import io.github.universalprogressions.nexus.ehentai.EhentaiTag
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3
import io.github.universalprogressions.nexus.importer.layout.LibraryWriter
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class EhentaiGalleryDownloaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `downloads pages into staging then commits ehentai gallery work with source metadata`() = runTest {
        val db = newDb()
        val hasher = Sha256Hasher()
        val importer = EhentaiGalleryImporter(db, hasher, "test-device", "test-root")
        val organizer = LibraryOrganizer(db, LibraryWriter(hasher))
        val root = tmp.newFolder("Nexus")
        val source = FakeSource()
        val downloader = EhentaiGalleryDownloader(importer, organizer, source, root)

        val result = downloader.download(
            gallery(
                pages = listOf(
                    EhentaiPage(2, "tok2", "https://e-hentai.org/s/tok2/4438041-2"),
                    EhentaiPage(1, "tok1", "https://e-hentai.org/s/tok1/4438041-1"),
                ),
                tags = listOf(EhentaiTag("artist", "someone"), EhentaiTag("female", "collar")),
            ),
        )

        assertTrue(result.toString(), result is EhentaiDirectResult.Success)
        result as EhentaiDirectResult.Success
        val uuid = result.workId.asUuidString()
        val workDir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
        assertEquals(workDir.absolutePath, result.target.workDir.absolutePath)
        assertEquals("page-one", File(workDir, "0001.png").readText())
        assertEquals("page-two", File(workDir, "0002.png").readText())

        val sidecar = GallerySidecarV3.decodeOrNull(File(workDir, ".nexus.json").readText())!!
        assertEquals(3, sidecar.schema)
        assertEquals("e-hentai", sidecar.fileSourceSite)
        assertEquals("e-hentai", sidecar.sources.single().site)
        assertEquals("gallery", sidecar.sources.single().sourceKind)
        val work = db.works.findById(result.workId)!!
        assertEquals("e-hentai", work.source?.site)
        assertEquals("4438041", work.source?.post)
        val workSource = db.works.sources(result.workId).single()
        assertEquals("e-hentai", workSource.site)
        assertEquals("gallery", workSource.sourceKind)
        assertEquals("4438041", workSource.sourceId)
        assertTrue(workSource.metadataJson!!.contains("\"gid\":4438041"))
        assertEquals(
            setOf("artist:someone", "female:collar"),
            db.works.sourceTags(workSource.id).map { it.rawName }.toSet(),
        )
        val members = db.works.members(result.workId)
        assertEquals(listOf("0001.png", "0002.png"), members.map { File(it.path!!).name })
        assertEquals(listOf(0, 1), members.map { it.position })
        assertTrue(members.all { db.assets.findById(it.assetId)?.fileSourceSite == "e-hentai" })
        assertTrue(File(root, ".nexus-staging").listFiles().isNullOrEmpty())
    }

    @Test
    fun `download failure leaves no work and cleans staging`() = runTest {
        val db = newDb()
        val hasher = Sha256Hasher()
        val root = tmp.newFolder("Nexus")
        val source = FakeSource(failOn = "/2.png")
        val downloader = EhentaiGalleryDownloader(
            EhentaiGalleryImporter(db, hasher, "test-device", "test-root"),
            LibraryOrganizer(db, LibraryWriter(hasher)),
            source,
            root,
        )

        val result = downloader.download(
            gallery(
                pages = listOf(
                    EhentaiPage(1, "tok1", "https://e-hentai.org/s/tok1/4438041-1"),
                    EhentaiPage(2, "tok2", "https://e-hentai.org/s/tok2/4438041-2"),
                ),
            ),
        )

        assertTrue(result is EhentaiDirectResult.Failure)
        assertEquals(EhentaiDirectFailure.Download, (result as EhentaiDirectResult.Failure).stage)
        assertEquals(0L, db.works.count())
        assertFalse(File(root, "gallery").exists())
        assertTrue(File(root, ".nexus-staging").listFiles().isNullOrEmpty())
    }

    @Test
    fun `gallery without pages fails before creating staging`() = runTest {
        val db = newDb()
        val hasher = Sha256Hasher()
        val downloader = EhentaiGalleryDownloader(
            EhentaiGalleryImporter(db, hasher, "test-device", "test-root"),
            LibraryOrganizer(db, LibraryWriter(hasher)),
            FakeSource(),
            tmp.newFolder("Nexus"),
        )

        val result = downloader.download(gallery(pages = emptyList()))

        assertTrue(result is EhentaiDirectResult.Failure)
        assertEquals(EhentaiDirectFailure.NoPages, (result as EhentaiDirectResult.Failure).stage)
        assertEquals(0L, db.works.count())
    }

    @Test
    fun `retained staging resumes from completed pages after failure`() = runTest {
        val db = newDb()
        val hasher = Sha256Hasher()
        val root = tmp.newFolder("Nexus")
        val stage = File(root, ".nexus-staging/task-1")
        val source = FakeSource(failOn = "/2.png")
        val downloader = EhentaiGalleryDownloader(
            EhentaiGalleryImporter(db, hasher, "test-device", "test-root"),
            LibraryOrganizer(db, LibraryWriter(hasher)),
            source,
            root,
        )
        val gallery = gallery(
            pages = listOf(
                EhentaiPage(1, "tok1", "https://e-hentai.org/s/tok1/4438041-1"),
                EhentaiPage(2, "tok2", "https://e-hentai.org/s/tok2/4438041-2"),
            ),
        )

        val first = downloader.download(
            gallery,
            stagingDir = stage,
            retainStagingOnFailure = true,
        )
        assertTrue(first is EhentaiDirectResult.Failure)
        assertEquals(0L, db.works.count())
        assertEquals("page-one", File(stage, "0001.png").readText())
        assertEquals(1, source.downloads.size)

        source.failOn = null
        val second = downloader.download(
            gallery,
            stagingDir = stage,
            retainStagingOnFailure = true,
        )

        assertTrue(second is EhentaiDirectResult.Success)
        assertEquals(1L, db.works.count())
        assertEquals(2, source.downloads.size)
        assertTrue(!stage.exists())
    }

    private fun newDb(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    private fun gallery(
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

    private class FakeSource(var failOn: String? = null) : EhentaiImageSource {
        val downloads = mutableListOf<String>()

        override suspend fun resolvePageImage(page: EhentaiPage): EhentaiPageImage =
            EhentaiPageImage(
                pageIndex = page.index,
                url = "https://cdn.example/${page.index}.png",
                width = 100,
                height = 100,
            )

        override suspend fun downloadImage(url: String, destination: File) {
            val failing = failOn
            if (failing != null && url.endsWith(failing)) error("network down")
            downloads += url
            destination.writeText(if (url.endsWith("/1.png")) "page-one" else "page-two")
        }
    }
}
