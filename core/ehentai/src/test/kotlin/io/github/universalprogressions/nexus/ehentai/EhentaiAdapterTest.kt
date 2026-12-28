package io.github.universalprogressions.nexus.ehentai

import io.github.universalprogressions.nexus.common.tag.TagCategory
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

class EhentaiAdapterTest {

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private lateinit var server: MockWebServer

    @Test
    fun `e-hentai and exhentai urls share one source identity`() {
        val e = EhentaiUrl.parse("https://e-hentai.org/g/4438041/11f3c6ce26/?foo=bar")!!
        val x = EhentaiUrl.parse("https://exhentai.org/g/4438041/11f3c6ce26/")!!

        assertEquals(4438041L, e.gid)
        assertEquals("11f3c6ce26", e.token)
        assertEquals(EhentaiHost.E_HENTAI, e.host)
        assertEquals("e-hentai", e.site)
        assertEquals("gallery", e.sourceKind)
        assertEquals("4438041", e.sourceId)
        assertEquals("https://e-hentai.org/g/4438041/11f3c6ce26/", e.canonicalUrl)
        assertEquals("https://e-hentai.org/g/4438041/11f3c6ce26/?p=2", e.pageUrl(2))
        assertEquals(EhentaiHost.EXHENTAI, x.host)
        assertEquals("e-hentai", x.site)
        assertEquals(e.gid, x.gid)

        assertNull(EhentaiUrl.parse("https://example.com/g/1/abc/"))
        assertNull(EhentaiUrl.parse("https://e-hentai.org/g/123/"))
        assertNull(EhentaiUrl.parse("https://e-hentai.org:443/g/1/abc/"))
    }

    @Test
    fun `gallery html exposes title tags and pages`() {
        val ref = EhentaiUrl.parse("https://e-hentai.org/g/4438041/11f3c6ce26/")!!
        val parsed = EhentaiHtml.parse(
            pageHtml(numbers = 1..2, total = 2, title = "Test &amp; Gallery"),
            ref,
        )

        assertEquals("Test & Gallery", parsed.title)
        assertEquals("日本語タイトル", parsed.titleJapanese)
        assertEquals(2, parsed.pageCount)
        assertEquals(listOf(1, 2), parsed.pages.map { it.index })
        assertEquals("tok1", parsed.pages[0].pageToken)
        assertEquals("https://e-hentai.org/s/tok2/4438041-2", parsed.pages[1].url)
        assertEquals(listOf("language:chinese", "artist:some_artist", "parody:some_parody", "character:some_character", "female:collar"), parsed.tags.map { it.rawTag })
        assertEquals("Doujinshi", parsed.category)
        assertEquals("uploader", parsed.uploader)
        assertEquals("7.79 MiB", parsed.fileSize)

        val tags = parsed.tags.associateBy { it.rawTag }
        assertEquals(TagCategory.Artist, tags.getValue("artist:some_artist").canonicalCategory())
        assertEquals(TagCategory.Copyright, tags.getValue("parody:some_parody").canonicalCategory())
        assertEquals(TagCategory.Character, tags.getValue("character:some_character").canonicalCategory())
        assertEquals(TagCategory.General, tags.getValue("female:collar").canonicalCategory())
        assertEquals(TagCategory.General, tags.getValue("language:chinese").canonicalCategory())
    }

    @Test
    fun `client follows thumbnail pagination and sends cookies`() = runTest {
        server.enqueue(MockResponse().setBody(pageHtml(1..20, total = 23)))
        server.enqueue(MockResponse().setBody(pageHtml(21..23, total = 23)))
        val base = server.url("/").toString().trimEnd('/')
        val client = EhentaiClient(
            httpClient = OkHttpClient(),
            cookieProvider = { "ipb_member_id=1; igneous=abc" },
            minIntervalMillis = 0,
            clock = { 1234L },
            baseUrlForHost = { base },
        )
        val ref = EhentaiUrl.parse("https://e-hentai.org/g/4438041/11f3c6ce26/")!!

        val gallery = client.fetchGallery(ref)

        assertEquals(23, gallery.pageCount)
        assertEquals(23, gallery.pages.size)
        assertEquals(1, gallery.pages.first().index)
        assertEquals(23, gallery.pages.last().index)
        assertEquals(1234L, gallery.fetchedAt)
        assertEquals("https://e-hentai.org/g/4438041/11f3c6ce26/", gallery.url)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("/g/4438041/11f3c6ce26/", first.path)
        assertEquals("/g/4438041/11f3c6ce26/?p=1", second.path)
        assertEquals("ipb_member_id=1; igneous=abc", first.getHeader("Cookie"))
        assertEquals(EhentaiClient.USER_AGENT, first.getHeader("User-Agent"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `exhentai without a gallery page surfaces LoginRequired`() = runTest {
        server.enqueue(MockResponse().setBody("<html>Sad Panda</html>"))
        val ref = EhentaiUrl.parse("https://exhentai.org/g/4438041/11f3c6ce26/")!!
        val client = EhentaiClient(
            httpClient = OkHttpClient(),
            minIntervalMillis = 0,
            baseUrlForHost = { server.url("/").toString().trimEnd('/') },
        )

        val error = runCatching { client.fetchGallery(ref) }.exceptionOrNull()

        assertTrue(error.toString(), error is EhentaiException.LoginRequired)
    }

    @Test
    fun `page html exposes display image and original link`() {
        val page = EhentaiPage(1, "tok1", "https://e-hentai.org/s/tok1/4438041-1")
        val parsed = EhentaiHtml.parsePage(
            """
            <div id="i3"><a onclick="return load_image(2, 'tok2')">
              <img id="img" src="https://cdn.example/h/1.webp" style="height:1611px;width:800px" />
            </a></div>
            <a href="https://e-hentai.org/fullimg/4438041/1/abc/1.png">Download original 1017 x 2048 1.47 MiB</a>
            """.trimIndent(),
            page,
        )

        assertEquals(1, parsed.pageIndex)
        assertEquals("https://cdn.example/h/1.webp", parsed.url)
        assertEquals(800, parsed.width)
        assertEquals(1611, parsed.height)
        assertEquals("https://e-hentai.org/fullimg/4438041/1/abc/1.png", parsed.originalUrl)
    }

    @Test
    fun `page image fetch carries cookies but image download does not`() = runTest {
        val imageUrl = server.url("/h/1.webp").toString()
        server.enqueue(
            MockResponse().setBody(
                """<img id="img" src="$imageUrl" style="height:10px;width:20px" />""",
            ),
        )
        server.enqueue(MockResponse().setBody("image-bytes"))
        val client = EhentaiClient(
            httpClient = OkHttpClient(),
            cookieProvider = { "ipb_member_id=1; igneous=abc" },
            minIntervalMillis = 0,
        )
        val page = EhentaiPage(1, "tok1", server.url("/s/tok1/4438041-1").toString())

        val image = client.fetchPageImage(page)
        client.openImage(image.url).use { response ->
            assertEquals("image-bytes", response.body!!.string())
        }

        val pageRequest = server.takeRequest()
        val imageRequest = server.takeRequest()
        assertEquals("ipb_member_id=1; igneous=abc", pageRequest.getHeader("Cookie"))
        assertEquals("20", image.width.toString())
        assertEquals("10", image.height.toString())
        assertEquals(null, imageRequest.getHeader("Cookie"))
        assertEquals("https://e-hentai.org/", imageRequest.getHeader("Referer"))
    }

    private fun pageHtml(
        numbers: IntRange,
        total: Int,
        title: String = "Test &amp; Gallery",
    ): String = buildString {
        append("<html><body><div id=\"gd2\"><h1 id=\"gn\">$title</h1><h1 id=\"gj\">日本語タイトル</h1></div>")
        append("<div id=\"gmid\"><div id=\"gd3\"><div id=\"gdc\"><div class=\"cs ct2\">Doujinshi</div></div>")
        append("<div id=\"gdn\"><a href=\"/uploader/x\">uploader</a></div><div id=\"gdd\"><table>")
        append("<tr><td class=\"gdt1\">File Size:</td><td class=\"gdt2\">7.79 MiB</td></tr>")
        append("<tr><td class=\"gdt1\">Length:</td><td class=\"gdt2\">$total pages</td></tr></table></div></div>")
        append("<table id=\"taglist\">")
        append("<tr><td class=\"tc\">language:</td><td><div><a href=\"#\">chinese</a></div></td></tr>")
        append("<tr><td class=\"tc\">artist:</td><td><a href=\"#\">some_artist</a></td></tr>")
        append("<tr><td class=\"tc\">parody:</td><td><a href=\"#\">some_parody</a></td></tr>")
        append("<tr><td class=\"tc\">character:</td><td><a href=\"#\">some_character</a></td></tr>")
        append("<tr><td class=\"tc\">female:</td><td><a href=\"#\">collar</a></td></tr></table>")
        append("<div id=\"gdt\" class=\"gt200\">")
        numbers.reversed().forEach { n ->
            append("<a href=\"https://e-hentai.org/s/tok$n/4438041-$n\"><div title=\"Page $n\"></div></a>")
        }
        append("</div><p class=\"gpc\">Showing ${numbers.first} - ${numbers.last} of $total images</p>")
        append("</div></body></html>")
    }
}
