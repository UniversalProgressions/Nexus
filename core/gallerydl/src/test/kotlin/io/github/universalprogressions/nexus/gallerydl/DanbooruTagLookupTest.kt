package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** 收藏分类徽标的数据源：`/tags.json?search[name]=...`。 */
class DanbooruTagLookupTest {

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
    fun `fetchTag parses the category of an exact tag match`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"name":"kotobuki_mayuki","category":4,"post_count":245}]""",
            ),
        )
        val client = DanbooruClient(httpClient = OkHttpClient(), minIntervalMillis = 0)

        val tag = client.fetchTag("kotobuki_mayuki", siteRoot())

        assertEquals("kotobuki_mayuki", tag?.name)
        assertEquals(4, tag?.category)
        val request = server.takeRequest()
        assertEquals("/tags.json", request.requestUrl?.encodedPath)
        assertEquals("kotobuki_mayuki", request.requestUrl?.queryParameter("search[name]"))
        assertEquals("5", request.requestUrl?.queryParameter("limit"))
    }

    @Test
    fun `fetchTag returns null when the exact tag is absent`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"name":"kotobuki_mayuki_alt","category":4}]""",
            ),
        )
        val client = DanbooruClient(httpClient = OkHttpClient(), minIntervalMillis = 0)

        assertNull(client.fetchTag("kotobuki_mayuki", siteRoot()))
    }
}
