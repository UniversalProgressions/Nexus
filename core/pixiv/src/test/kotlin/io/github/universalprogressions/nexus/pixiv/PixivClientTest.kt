package io.github.universalprogressions.nexus.pixiv

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PixivClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun root(): String = server.url("/").toString().trimEnd('/')

    private fun detail(
        illustType: Int = 0,
        pageCount: Int = 2,
        xRestrict: Int = 1,
    ): String = """{
      "error":false,"message":"","body":{
        "illustId":"123","illustTitle":"Title","description":"Line1<br/>Line2 &amp; more",
        "illustType":$illustType,"createDate":"2024-01-01T00:00:00+00:00",
        "uploadDate":"2024-01-02T00:00:00+00:00","reuploadDate":"2024-01-03T00:00:00+00:00",
        "xRestrict":$xRestrict,"aiType":2,"userId":"5995704","userName":"name",
        "userAccount":"account","width":1000,"height":2000,"pageCount":$pageCount,
        "bookmarkCount":12,"viewCount":34,"likeCount":56,
        "tags":{"tags":[{"tag":"狐耳","translation":"fox ears"},{"tag":"original"}]}
      }}"""

    private fun pages(originalMissing: Boolean = false): String = """{
      "error":false,"message":"","body":[
        {"urls":{"original":"https://i.pximg.net/img-original/img/a_p0.jpg"},"width":1000,"height":2000},
        {"urls":${if (originalMissing) "{}" else """{"original":"https://i.pximg.net/img-original/img/a_p1.png"}"""}, "width":1000,"height":2000}
      ]}"""

    @Test
    fun `ajax metadata and pages normalize fields and keep page order`() = runTest {
        server.enqueue(MockResponse().setBody(detail()))
        server.enqueue(MockResponse().setBody(pages()))
        val client = PixivClient(
            OkHttpClient(),
            cookieProvider = { "PHPSESSID=session; other=1" },
            baseUrl = root(),
        )

        val result = client.fetchIllustWithPages(PixivIllustRef(123))

        val illust = result.illust
        assertEquals(123L, illust.id)
        assertEquals("Title", illust.title)
        assertEquals("Line1<br/>Line2 &amp; more", illust.descriptionHtml)
        assertEquals("Line1\nLine2 & more", illust.descriptionText)
        assertEquals(listOf("狐耳", "original"), illust.tags.map { it.name })
        assertEquals("fox ears", illust.tags.first().translatedName)
        assertEquals("5995704", illust.userId)
        assertEquals("2024-01-02T00:00:00+00:00", illust.uploadDate)
        assertEquals("2024-01-03T00:00:00+00:00", illust.reuploadDate)
        assertEquals(2, illust.pageCount)
        assertEquals(2, illust.aiType)
        assertEquals(12, illust.bookmarkCount)
        assertEquals(
            listOf("https://i.pximg.net/img-original/img/a_p0.jpg", "https://i.pximg.net/img-original/img/a_p1.png"),
            result.pages.map { it.originalUrl },
        )
        assertEquals(listOf(0, 1), result.pages.map { it.pageIndex })

        val metadata = illust.toMetadataJson()
        assertEquals("pixiv.illust.v1", metadata["payload_schema"]!!.toString().trim('"'))
        assertNull(metadata["tags"])
        val detailRequest = server.takeRequest()
        assertEquals("/ajax/illust/123", detailRequest.requestUrl?.encodedPath)
        assertEquals("https://www.pixiv.net/", detailRequest.getHeader("Referer"))
        assertEquals("PHPSESSID=session; other=1", detailRequest.getHeader("Cookie"))
        assertTrue(detailRequest.getHeader("User-Agent")!!.isNotBlank())
        val pageRequest = server.takeRequest()
        assertEquals("/ajax/illust/123/pages", pageRequest.requestUrl?.encodedPath)
    }

    @Test
    fun `ugoira and missing original are rejected`() = runTest {
        server.enqueue(MockResponse().setBody(detail(illustType = 2)))
        val client = PixivClient(OkHttpClient(), baseUrl = root())
        var ugoira = false
        try {
            client.fetchIllustWithPages(PixivIllustRef(123))
        } catch (e: PixivException.UnsupportedKind) {
            ugoira = e.kind == "ugoira"
        }
        assertTrue(ugoira)

        server.enqueue(MockResponse().setBody(detail(illustType = 0, pageCount = 2, xRestrict = 0)))
        server.enqueue(MockResponse().setBody(pages(originalMissing = true)))
        var missing = false
        try {
            client.fetchIllustWithPages(PixivIllustRef(123))
        } catch (e: PixivException.MissingOriginal) {
            missing = e.pageIndex == 1
        }
        assertTrue(missing)
    }

    @Test
    fun `ajax error and R18 pages 404 map to explicit failures`() = runTest {
        server.enqueue(MockResponse().setBody("""{"error":true,"message":"作品不可见"}"""))
        val client = PixivClient(OkHttpClient(), baseUrl = root())
        var error = ""
        try {
            client.fetchIllust(123)
        } catch (e: PixivException.Unavailable) {
            error = e.message.orEmpty()
        }
        assertEquals("作品不可见", error)

        server.enqueue(MockResponse().setBody(detail(xRestrict = 1)))
        server.enqueue(MockResponse().setResponseCode(404))
        var login = false
        try {
            client.fetchIllustWithPages(PixivIllustRef(123))
        } catch (e: PixivException.LoginRequired) {
            login = true
        }
        assertTrue(login)
    }

    @Test
    fun `html derivation strips tags and decodes entities`() {
        assertEquals(
            "hello & world\nnext",
            PixivHtml.toPlainText("<p>hello &amp; <b>world</b></p>next"),
        )
        assertEquals("A B", PixivHtml.toPlainText("A&nbsp;B"))
    }

}
