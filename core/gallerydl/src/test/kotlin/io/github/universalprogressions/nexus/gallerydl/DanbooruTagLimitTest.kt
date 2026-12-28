package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 超出 Danbooru 账号的标签搜索限制时，必须成为可提示用户的专门错误。 */
class DanbooruTagLimitTest {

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

    private fun siteRoot(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun `tag limit 422 reports the account limit from the server message`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(422).setBody(
                """{"success":false,"error":"PostQuery::TagLimitError","message":"You cannot search for more than 3 tags at a time."}""",
            ),
        )
        val client = DanbooruClient(httpClient = OkHttpClient(), minIntervalMillis = 0)

        val error = runCatching {
            client.searchPosts("1girl solo smile blue_sky", siteRoot())
        }.exceptionOrNull()

        assertTrue("expected TagLimit, got $error", error is GalleryDlException.TagLimit)
        assertEquals(3, (error as GalleryDlException.TagLimit).limit)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `other 422 responses remain generic bad responses`() = runTest {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"success":false,"message":"other"}"""))
        val client = DanbooruClient(httpClient = OkHttpClient(), minIntervalMillis = 0)

        val error = runCatching { client.searchPosts("1girl", siteRoot()) }.exceptionOrNull()

        assertTrue("other 422 must not become TagLimit: $error", error is GalleryDlException.BadResponse)
    }
}
