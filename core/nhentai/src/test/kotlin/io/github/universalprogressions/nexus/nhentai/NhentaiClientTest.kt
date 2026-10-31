package io.github.universalprogressions.nexus.nhentai

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * 只测能绕开固定域名限制的部分。
 *
 * `fetchGallery` 拼的是 `https://nhentai.net/api/...`（常量），
 * 单测打不到 MockWebServer。它的解析逻辑由 [NhentaiMappingTest] 覆盖，
 * 网络行为由这里通过 `openImage`（接受任意 URL）验证 ——
 * 两者走的是同一个 `execute()`，所以错误映射是一致的。
 */
class NhentaiClientTest {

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

    private fun client() = NhentaiClient(OkHttpClient(), minIntervalMillis = 0)

    @Test
    fun `successful request returns the body`() = runTest {
        server.enqueue(MockResponse().setBody("fake-image-bytes"))

        client().openImage(server.url("/img/1.jpg").toString()).use { response ->
            assertEquals("fake-image-bytes", response.body!!.string())
        }
    }

    @Test
    fun `requests carry user agent and referer`() = runTest {
        server.enqueue(MockResponse().setBody("x"))

        client().openImage(server.url("/img/1.jpg").toString()).use { }

        val recorded = server.takeRequest()
        assertEquals(NhentaiUrl.HOST + "/", recorded.getHeader("Referer"))
        assertEquals(NhentaiClient.USER_AGENT, recorded.getHeader("User-Agent"))
    }

    @Test
    fun `404 surfaces as GalleryNotFound and is not retried`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        val failed = runCatching {
            client().openImage(server.url("/api/gallery/999").toString())
        }.exceptionOrNull()

        assertEquals(true, failed is NhentaiException.GalleryNotFound)
        assertEquals("404 must not be retried", 1, server.requestCount)
    }

    @Test
    fun `403 surfaces as Blocked and is not retried`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))

        val failed = runCatching {
            client().openImage(server.url("/x").toString())
        }.exceptionOrNull()

        assertEquals(true, failed is NhentaiException.Blocked)
        assertEquals("403 must not be retried", 1, server.requestCount)
    }

    @Test
    fun `server errors are retried then surface as Network`() = runTest {
        // maxRetries = 3 意味着「首次尝试 + 3 次重试」= 4 次请求
        repeat(4) { server.enqueue(MockResponse().setResponseCode(500)) }

        val failed = runCatching {
            client().openImage(server.url("/x").toString())
        }.exceptionOrNull()

        assertEquals(true, failed is NhentaiException.Network)
        assertEquals("first attempt plus maxRetries", 4, server.requestCount)
    }
}
