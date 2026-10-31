package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 用 MockWebServer 驱动。
 *
 * 关键点：DanbooruPostRef 的 siteRoot 是 `https://{host}`，所以这里把 host 设成
 * MockWebServer 的 host:port —— 这样相对 `file_url` 会被解析回同一个 mock server。
 */
class DanbooruDownloadsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    private fun client() = DanbooruClient(
        httpClient = OkHttpClient(),
        minIntervalMillis = 0L,
    )

    /** host 形如 `localhost:PORT`，scheme 用 http —— 这样 siteRoot 正好指向 MockWebServer。
     *  注意生产路径始终是 https；这里带端口 + http 只是为了让测试连上明文 mock。 */
    private fun ref(postId: Long = 1L): DanbooruPostRef {
        val hostPort = server.url("/").toString()
            .removeSuffix("/")
            .removePrefix("http://")
        return DanbooruPostRef(
            host = hostPort,
            postId = postId,
            originalUrl = "http://$hostPort/posts/$postId",
            scheme = "http",
        )
    }

    private suspend fun download(
        dir: File,
        onProgress: DownloadProgress = DownloadProgress.None,
    ): DownloadResult = DanbooruDownloads(client()).downloadPost(
        ref = ref(),
        targetDir = dir,
        onProgress = onProgress,
    )

    @Test
    fun `writes media file and sidecar`() = runTest {
        server.enqueue(jsonResponse(POST_JSON))
        server.enqueue(MockResponse().setBody(MEDIA_PAYLOAD))

        val result = download(tempFolder.newFolder("happy"))

        assertEquals(MEDIA_PAYLOAD, result.mediaFile!!.readText())
        assertTrue(result.sidecarFile.exists())
        assertEquals("abc", result.mediaFile.nameWithoutExtension)
        assertEquals("1girl", result.tags.first().name)

        val sidecar = Json.decodeFromString<SidecarJson>(result.sidecarFile.readText())
        assertEquals("danbooru", sidecar.site)
        assertEquals("1", sidecar.id)
        assertEquals(1, sidecar.files.size)
        // 相对 file_url 已被解析成绝对地址
        assertTrue(sidecar.files[0].url.startsWith("http://"))
    }

    @Test
    fun `reports progress with a known total`() = runTest {
        server.enqueue(jsonResponse(POST_JSON))
        server.enqueue(MockResponse().setBody(MEDIA_PAYLOAD))

        val events = mutableListOf<Pair<Long, Long>>()
        download(tempFolder.newFolder("progress")) { read, total ->
            events += read to total
        }

        assertTrue("expected progress events", events.isNotEmpty())
        assertEquals(0L, events.first().first)
        assertEquals(MEDIA_PAYLOAD.length.toLong(), events.last().first)
        assertEquals(MEDIA_PAYLOAD.length.toLong(), events.last().second)
    }

    @Test
    fun `skips download when file already has expected size`() = runTest {
        server.enqueue(jsonResponse(POST_JSON))
        val dir = tempFolder.newFolder("idempotent")
        File(dir, "abc.png").writeText(MEDIA_PAYLOAD)

        val result = download(dir)

        assertEquals(1, server.requestCount) // 只发生了元数据请求
        assertNotNull(result.mediaFile)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `restricted post writes sidecar without media`() = runTest {
        server.enqueue(jsonResponse(RESTRICTED_JSON))

        val result = download(tempFolder.newFolder("restricted"))

        assertNull(result.mediaFile)
        assertTrue(result.sidecarFile.exists())
        val sidecar = Json.decodeFromString<SidecarJson>(result.sidecarFile.readText())
        assertTrue(sidecar.files.isEmpty())
        assertEquals("e", sidecar.rating)
    }

    @Test(expected = GalleryDlException.PostNotFound::class)
    fun `404 surfaces as PostNotFound`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        download(tempFolder.newFolder("e404"))
    }

    @Test(expected = GalleryDlException.Restricted::class)
    fun `403 surfaces as Restricted`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        download(tempFolder.newFolder("e403"))
    }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody(body)

    private companion object {
        /** 必须与 POST_JSON 里的 file_size 一致，否则会被大小校验拦下。 */
        const val MEDIA_PAYLOAD = "fake-png-bytes" // 14 字节

        val POST_JSON = """
        {
          "id": 1,
          "rating": "s",
          "file_url": "/data/abc.png",
          "file_ext": "png",
          "file_size": 14,
          "tag_string_general": "1girl",
          "tag_string_artist": "",
          "tag_string_copyright": "",
          "tag_string_character": "",
          "tag_string_meta": ""
        }
        """.trimIndent()

        val RESTRICTED_JSON = """
        {
          "id": 2,
          "rating": "e",
          "file_ext": ""
        }
        """.trimIndent()
    }
}
