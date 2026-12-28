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

/** 收藏同步的增量过滤必须作为真正的 `search[updated_at]` 参数发给 Danbooru。 */
class DanbooruIncrementalSearchTest {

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

    private fun onePost(updatedAt: String = "2026-12-20T01:02:03Z"): MockResponse =
        MockResponse().setBody(
            """[{"id":1,"status":"active","file_ext":"png","file_url":"https://cdn.example/1.png","updated_at":"$updatedAt"}]""",
        )

    @Test
    fun `updatedAfter is sent as inclusive updated_at filter`() = runTest {
        server.enqueue(onePost())
        val client = DanbooruClient(httpClient = OkHttpClient(), minIntervalMillis = 0)

        val posts = client.searchPosts(
            tags = "kotobuki_mayuki",
            siteRoot = siteRoot(),
            updatedAfter = "2026-12-19T00:00:00Z",
        )

        assertEquals(1, posts.size)
        assertEquals("2026-12-20T01:02:03Z", posts.single().updatedAt)
        val url = server.takeRequest().requestUrl!!
        assertEquals("kotobuki_mayuki", url.queryParameter("tags"))
        assertEquals(">=2026-12-19T00:00:00Z", url.queryParameter("search[updated_at]"))
    }

    @Test
    fun `full search has no updated_at filter`() = runTest {
        server.enqueue(onePost())
        val client = DanbooruClient(httpClient = OkHttpClient(), minIntervalMillis = 0)

        client.searchPosts(tags = "kotobuki_mayuki", siteRoot = siteRoot())

        val url = server.takeRequest().requestUrl!!
        assertNull(url.queryParameter("search[updated_at]"))
    }
}
