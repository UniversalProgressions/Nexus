package io.github.universalprogressions.nexus.pixiv

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PixivPageDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun illust() = PixivIllust(
        id = 123L,
        illustType = 0,
        title = "title",
        descriptionHtml = "",
        descriptionText = "",
        tags = emptyList(),
        userId = "5995704",
        userName = "name",
        userAccount = "account",
        createDate = "2024-01-01T00:00:00+00:00",
        uploadDate = "2024-01-02T00:00:00+00:00",
        reuploadDate = null,
        width = 100,
        height = 100,
        pageCount = 2,
        xRestrict = 0,
        aiType = null,
    )

    private fun pages() = listOf(
        PixivIllustPage(0, "https://i.pximg.net/img-original/a_p0.jpg", 100, 100),
        PixivIllustPage(1, "https://i.pximg.net/img-original/a_p1.png", 100, 100),
    )

    @Test
    fun `failed page keeps completed page and second attempt resumes without redownloading it`() = runTest {
        val root = tmp.newFolder("Nexus")
        val stage = File(root, ".nexus-staging/task-pixiv")
        var failSecond = true
        val calls = mutableListOf<String>()
        val fetcher = PixivImageFetcher { url, destination ->
            calls += url
            if (failSecond && url.endsWith("a_p1.png")) error("network down")
            destination.writeText(if (url.endsWith("a_p0.jpg")) "page-one" else "page-two")
        }
        val downloader = PixivPageDownloader(
            fetcher = fetcher,
            retries = 0,
        )

        val first = downloader.download(illust(), pages(), stagingDir = stage, stagingRoot = File(root, ".nexus-staging"))

        assertTrue(first is PixivDownloadResult.Failure)
        first as PixivDownloadResult.Failure
        assertEquals(1, first.pageIndex)
        assertEquals(listOf(0), first.completedPages.map { it.index })
        assertEquals("page-one", File(stage, "123_p0.jpg").readText())
        assertFalse(File(stage, "123_p1.png").exists())
        assertFalse(File(stage, "123_p1.png.part").exists())

        failSecond = false
        val second = downloader.download(illust(), pages(), stagingDir = stage, stagingRoot = File(root, ".nexus-staging"))

        assertTrue(second is PixivDownloadResult.Success)
        assertEquals(3, calls.size)
        assertEquals("page-two", File(stage, "123_p1.png").readText())
    }

    @Test
    fun `page retries automatically and leaves no part file on success`() = runTest {
        val root = tmp.newFolder("Nexus")
        val stage = File(root, ".nexus-staging/task-retry")
        var failures = 2
        var calls = 0
        val downloader = PixivPageDownloader(
            fetcher = PixivImageFetcher { _, destination ->
                calls++
                if (failures > 0) {
                    failures--
                    error("temporary")
                }
                destination.writeText("ok")
            },
            retries = 3,
        )

        val result = downloader.download(
            illust(),
            pages().take(1),
            stagingDir = stage,
            stagingRoot = File(root, ".nexus-staging"),
        )

        assertTrue(result is PixivDownloadResult.Success)
        assertEquals(3, calls)
        assertEquals("ok", File(stage, "123_p0.jpg").readText())
        assertTrue(File(stage, "123_p0.jpg.part").exists().not())
    }
}
