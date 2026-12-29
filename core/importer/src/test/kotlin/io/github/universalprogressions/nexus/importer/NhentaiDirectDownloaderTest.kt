package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3
import io.github.universalprogressions.nexus.importer.layout.LibraryWriter
import io.github.universalprogressions.nexus.nhentai.NhentaiGallery
import io.github.universalprogressions.nexus.nhentai.NhentaiImage
import io.github.universalprogressions.nexus.nhentai.NhentaiPage
import io.github.universalprogressions.nexus.nhentai.NhentaiTitles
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

class NhentaiDirectDownloaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `downloads pages in order into staging then commits a gallery work`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val hasher = Sha256Hasher()
        val importer = GalleryImporter(db, hasher, "test-device", "test-root")
        val organizer = LibraryOrganizer(db, LibraryWriter(hasher))
        val root = tmp.newFolder("Nexus")
        val fetcher = NhentaiPageFetcher { url, destination ->
            val body = if (url.endsWith("/1.jpg")) "page-one" else "page-two"
            destination.writeText(body)
        }
        val downloader = NhentaiDirectDownloader(importer, organizer, fetcher, root)
        val gallery = gallery(
            pages = listOf(
                page(number = 2, path = "2.jpg"),
                page(number = 1, path = "1.jpg"),
            ),
        )

        val result = downloader.download(gallery)

        assertTrue(result.toString(), result is NhentaiDirectResult.Success)
        result as NhentaiDirectResult.Success
        val uuid = result.workId.asUuidString()
        val workDir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
        assertEquals(workDir.absolutePath, result.target.workDir.absolutePath)
        assertEquals("page-one", File(workDir, "0001.jpg").readText())
        assertEquals("page-two", File(workDir, "0002.jpg").readText())
        assertTrue(File(workDir, ".nexus.json").isFile)

        val sidecar = GallerySidecarV3.decodeOrNull(File(workDir, ".nexus.json").readText())!!
        assertEquals(3, sidecar.schema)
        assertEquals("nhentai", sidecar.fileSourceSite)
        assertEquals("nhentai", sidecar.sources.single().site)
        assertEquals(workDir.absolutePath, db.works.findById(result.workId)!!.folderPath)
        val members = db.works.members(result.workId)
        assertEquals(listOf("0001.jpg", "0002.jpg"), members.map { File(it.path!!).name })
        assertEquals(listOf(0, 1), members.map { it.position })
        assertTrue(File(root, ".nexus-staging").listFiles().isNullOrEmpty())
    }

    @Test
    fun `download failure leaves no work and cleans staging`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val hasher = Sha256Hasher()
        val importer = GalleryImporter(db, hasher, "test-device", "test-root")
        val organizer = LibraryOrganizer(db, LibraryWriter(hasher))
        val root = tmp.newFolder("Nexus")
        val fetcher = NhentaiPageFetcher { url, destination ->
            if (url.endsWith("/2.jpg")) error("network down")
            destination.writeText("page-one")
        }
        val downloader = NhentaiDirectDownloader(importer, organizer, fetcher, root)

        val result = downloader.download(
            gallery(
                pages = listOf(
                    page(number = 1, path = "1.jpg"),
                    page(number = 2, path = "2.jpg"),
                ),
            ),
        )

        assertTrue(result is NhentaiDirectResult.Failure)
        assertEquals(NhentaiDirectFailure.Download, (result as NhentaiDirectResult.Failure).stage)
        assertEquals(0L, db.works.count())
        assertFalse(File(root, "gallery").exists())
        assertTrue(File(root, ".nexus-staging").listFiles().isNullOrEmpty())
    }

    @Test
    fun `gallery without pages fails before creating staging`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        val db = NexusDatabase(driver)
        val hasher = Sha256Hasher()
        val downloader = NhentaiDirectDownloader(
            GalleryImporter(db, hasher, "test-device", "test-root"),
            LibraryOrganizer(db, LibraryWriter(hasher)),
            { _, _ -> error("must not download") },
            tmp.newFolder("Nexus"),
        )

        val result = downloader.download(gallery(pages = emptyList()))

        assertTrue(result is NhentaiDirectResult.Failure)
        assertEquals(NhentaiDirectFailure.NoPages, (result as NhentaiDirectResult.Failure).stage)
        assertEquals(0L, db.works.count())
    }

    @Test
    fun `retained staging resumes from completed pages after failure`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val hasher = Sha256Hasher()
        val root = tmp.newFolder("Nexus")
        val stage = File(root, ".nexus-staging/task-1")
        var failPage2 = true
        val fetched = mutableListOf<String>()
        val fetcher = NhentaiPageFetcher { url, destination ->
            fetched += url
            if (failPage2 && url.endsWith("/2.jpg")) error("network down")
            destination.writeText(if (url.endsWith("/1.jpg")) "page-one" else "page-two")
        }
        val downloader = NhentaiDirectDownloader(
            GalleryImporter(db, hasher, "test-device", "test-root"),
            LibraryOrganizer(db, LibraryWriter(hasher)),
            fetcher,
            root,
        )
        val gallery = gallery(
            pages = listOf(
                page(number = 1, path = "1.jpg"),
                page(number = 2, path = "2.jpg"),
            ),
        )

        val first = downloader.download(
            gallery,
            stagingDir = stage,
            retainStagingOnFailure = true,
        )
        assertTrue(first is NhentaiDirectResult.Failure)
        assertEquals(0L, db.works.count())
        assertEquals("page-one", File(stage, "0001.jpg").readText())
        assertEquals(2, fetched.size)

        failPage2 = false
        val second = downloader.download(
            gallery,
            stagingDir = stage,
            retainStagingOnFailure = true,
        )

        assertTrue(second is NhentaiDirectResult.Success)
        assertEquals(1L, db.works.count())
        assertEquals(3, fetched.size)
        assertTrue(!stage.exists())
    }

    private fun gallery(pages: List<NhentaiPage>) = NhentaiGallery(
        galleryId = 691431,
        mediaId = "987654",
        titles = NhentaiTitles(pretty = "Test Gallery"),
        cover = NhentaiImage(url = "", width = 0, height = 0),
        tags = emptyList(),
        pages = pages,
    )

    private fun page(number: Int, path: String) = NhentaiPage(
        number = number,
        url = "https://i.nhentai.net/galleries/987654/$path",
        width = 100,
        height = 100,
    )
}
