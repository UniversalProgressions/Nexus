package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class DanbooruAuditSearchTest {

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
    fun `audit listing requests only light fields and keeps downloadable posts`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[
                  {"id":1,"updated_at":"2026-12-20T01:58:15.543-05:00","file_url":"https://cdn.example/1.jpg","file_ext":"jpg"},
                  {"id":2,"updated_at":"2026-12-19T14:10:47.257-05:00","file_url":null,"file_ext":"jpg"}
                ]""",
            ),
        )
        val client = DanbooruClient(httpClient = OkHttpClient(), minIntervalMillis = 0)

        val stamps = client.searchPostStamps("kotobuki_mayuki", siteRoot())

        assertEquals(listOf(1L), stamps.map { it.id })
        assertEquals("2026-12-20T01:58:15.543-05:00", stamps.single().updatedAt)
        val request = server.takeRequest()
        assertEquals(
            "id,updated_at,file_url,file_ext",
            request.requestUrl?.queryParameter("only"),
        )
        assertEquals("kotobuki_mayuki", request.requestUrl?.queryParameter("tags"))
    }
}
