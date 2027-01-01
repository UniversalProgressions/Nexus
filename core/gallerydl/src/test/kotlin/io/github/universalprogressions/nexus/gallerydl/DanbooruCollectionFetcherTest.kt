package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * pool / 标签搜索的拉取。
 *
 * 这两类都是**扁平集合**：没有 parent/child 语义，但同样要翻页、
 * 要过滤不可用的帖。用 MockWebServer 模拟：
 *
 * ```
 * GET /pools/{id}.json                         → pool 元数据
 * GET /posts.json?tags=ordpool:{id}            → pool 内的帖子（按 pool 顺序）
 * GET /posts.json?tags={tag}&limit=…&page=…    → 标签搜索
 * ```
 */
class DanbooruCollectionFetcherTest {

    private lateinit var server: MockWebServer
    private lateinit var fetcher: DanbooruTreeFetcher
    private val requestedPaths = mutableListOf<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        requestedPaths.clear()

        fetcher = DanbooruTreeFetcher(
            DanbooruClient(
                httpClient = OkHttpClient(),
                minIntervalMillis = 0,
            ),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun siteRoot(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun `tag search paginates until short page`() = runTest {
        servePosts { page ->
            when (page) {
                1 -> listOf(3L, 2L)
                2 -> listOf(1L)
                else -> emptyList()
            }
        }

        val tree = fetcher.fetchSearch("linear_71", siteRoot(), pageSize = 2)

        assertEquals(listOf(3L, 2L, 1L), tree.nodes.map { it.id })
        assertEquals(3, tree.downloadable.size)
        assertTrue("列表路径也应保留原始 JSON", tree.nodes.all { it.raw != null })
        assertTrue(
            "第一页应该带 tags=linear_71，实际：$requestedPaths",
            requestedPaths.first().contains("tags=linear_71"),
        )
        assertTrue(
            "应该请求到第 2 页，实际：$requestedPaths",
            requestedPaths.any { it.contains("page=2") },
        )
    }

    @Test
    fun `pool keeps pool order`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                requestedPaths += path
                return when {
                    path.startsWith("/pools/32863.json") -> MockResponse().setBody(
                        """{"id":32863,"name":"Test Pool","post_count":2,"post_ids":[2,1]}""",
                    )

                    path.startsWith("/posts.json") -> MockResponse().setBody(
                        listOf(post(2), post(1)).joinToString(",", "[", "]"),
                    )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val tree = fetcher.fetchPool(32863, siteRoot())

        assertEquals(listOf(2L, 1L), tree.nodes.map { it.id })
        assertEquals(32863L, tree.pool?.id)
        assertEquals("Test Pool", tree.pool?.name)
        assertTrue(
            "pool 应该用 ordpool 搜索，实际：$requestedPaths",
            requestedPaths.any { it.contains("ordpool") },
        )
    }

    @Test
    fun `empty tag search throws EmptyResult`() = runTest {
        servePosts { emptyList() }

        val error = runCatching { fetcher.fetchSearch("no_such_tag_xyz", siteRoot()) }
            .exceptionOrNull()
        assertTrue("应抛 EmptyResult，实际：$error", error is GalleryDlException.EmptyResult)
    }

    @Test
    fun `empty pool throws EmptyResult`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                requestedPaths += path
                return when {
                    path.startsWith("/pools/5.json") -> MockResponse().setBody(
                        """{"id":5,"name":"Empty","post_count":0,"post_ids":[]}""",
                    )

                    path.startsWith("/posts.json") -> MockResponse().setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val error = runCatching { fetcher.fetchPool(5, siteRoot()) }.exceptionOrNull()
        assertTrue("应抛 EmptyResult，实际：$error", error is GalleryDlException.EmptyResult)
    }

    // ------------------------------------------------------------ helpers

    private fun servePosts(pages: (Int) -> List<Long>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                requestedPaths += path
                if (!path.startsWith("/posts.json")) {
                    return MockResponse().setResponseCode(404)
                }
                val page = Regex("""[?&]page=(\d+)""").find(path)
                    ?.groupValues?.get(1)?.toInt() ?: 1
                val body = pages(page).joinToString(",", "[", "]") { post(it) }
                return MockResponse().setBody(body)
            }
        }
    }

    private fun post(id: Long): String = buildString {
        append("{")
        append("\"id\":$id,")
        append("\"status\":\"active\",")
        append("\"file_ext\":\"jpg\",")
        append("\"file_size\":10,")
        append("\"file_url\":\"/data/original/$id.jpg\",")
        append("\"tag_string_general\":\"1girl\",")
        append("\"tag_string_artist\":\"linear_71\"")
        append("}")
    }
}
