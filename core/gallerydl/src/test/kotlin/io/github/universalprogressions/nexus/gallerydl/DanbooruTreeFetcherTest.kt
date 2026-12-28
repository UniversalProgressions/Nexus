package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * parent/child 树的拉取 —— `docs/spec/gallerydl.md` §13。
 *
 * 用 `MockWebServer` 模拟 Danbooru 的两类接口：
 *
 * ```
 * GET /posts/{id}.json               → 单个 post
 * GET /posts.json?tags=parent:{id}   → 它的直接子帖
 * ```
 *
 * ## 默认只拉一张
 *
 * `scope` 默认是 [TreeScope.Single]。想要整棵树必须显式传
 * [TreeScope.WholeTree] —— 所以下面测整树的用例都带这个参数。
 */
class DanbooruTreeFetcherTest {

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
                // 测试不需要限流等待
                minIntervalMillis = 0,
            ),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun siteRoot(): String = server.url("/").toString().trimEnd('/')

    // ------------------------------------------------------------ 默认：只拉一张

    @Test
    fun `default scope fetches only the given post`() = runTest {
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L)),
        )

        // 不传 scope → 默认 Single
        val tree = fetcher.fetchTree(1L, siteRoot = siteRoot())

        assertEquals("只应有这一个节点", 1, tree.nodes.size)
        assertEquals(1L, tree.rootId)
        assertEquals(0, tree.edges.size)
        assertNotNull("原始 post JSON 应被保留，写 sidecar 时要用", tree.root.raw)
        // 不该发子帖请求
        assertTrue(
            "默认不该请求子帖，实际：$requestedPaths",
            requestedPaths.none { it.contains("/posts.json") },
        )
    }

    @Test
    fun `single scope on a middle node does not walk up`() = runTest {
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L)),
        )

        val tree = fetcher.fetchTree(2L, siteRoot = siteRoot(), scope = TreeScope.Single)

        // 只有 2，没去拉它的父 1
        assertEquals(listOf(2L), tree.nodes.map { it.id })
        assertEquals("rootId 应该是它自己", 2L, tree.rootId)
        assertEquals(1, requestedPaths.size)
    }

    // ------------------------------------------------------------ 整棵树

    @Test
    fun `whole tree from middle node walks up and down`() = runTest {
        // 树形：  1
        //        └─ 2
        //           ├─ 3
        //           └─ 4
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = true),
                3L to post(3, parentId = 2, hasChildren = false),
                4L to post(4, parentId = 2, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L), 2L to listOf(3L, 4L)),
        )

        // 用户贴的是中间的 2
        val tree = fetcher.fetchTree(2L, siteRoot = siteRoot(), scope = TreeScope.WholeTree)

        assertEquals(1L, tree.rootId)
        assertEquals(setOf(1L, 2L, 3L, 4L), tree.nodes.map { it.id }.toSet())
    }

    @Test
    fun `whole tree does not request children when hasChildren is false`() = runTest {
        serveTree(
            posts = mapOf(1L to post(1, parentId = null, hasChildren = false)),
            children = emptyMap(),
        )

        fetcher.fetchTree(1L, siteRoot = siteRoot(), scope = TreeScope.WholeTree)

        assertTrue(
            "不该请求子帖列表，实际请求：$requestedPaths",
            requestedPaths.none { it.contains("/posts.json") },
        )
    }

    @Test
    fun `siblings are derived from shared parent`() = runTest {
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = false),
                3L to post(3, parentId = 1, hasChildren = false),
                4L to post(4, parentId = 1, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L, 3L, 4L)),
        )

        val tree = fetcher.fetchTree(1L, siteRoot = siteRoot(), scope = TreeScope.WholeTree)

        assertEquals(setOf(3L, 4L), tree.siblingsOf(2L).map { it.id }.toSet())
        // 根没有父，也就没有 siblings
        assertTrue(tree.siblingsOf(1L).isEmpty())
    }

    @Test
    fun `edges describe parent child relations`() = runTest {
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = true),
                3L to post(3, parentId = 2, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L), 2L to listOf(3L)),
        )

        val tree = fetcher.fetchTree(1L, siteRoot = siteRoot(), scope = TreeScope.WholeTree)

        assertEquals(listOf(1L to 2L, 2L to 3L), tree.edges)
    }

    // ------------------------------------------------------------ 过滤

    @Test
    fun `deleted posts are skipped`() = runTest {
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = false, status = "deleted"),
                3L to post(3, parentId = 1, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L, 3L)),
        )

        val tree = fetcher.fetchTree(1L, siteRoot = siteRoot(), scope = TreeScope.WholeTree)

        assertEquals(setOf(1L, 3L), tree.nodes.map { it.id }.toSet())
        assertEquals(setOf(1L, 3L), tree.downloadable.map { it.id }.toSet())
    }

    @Test
    fun `post without file is not downloadable`() = runTest {
        serveTree(
            posts = mapOf(1L to post(1, parentId = null, hasChildren = false, fileUrl = null)),
            children = emptyMap(),
        )

        val tree = fetcher.fetchTree(1L, siteRoot = siteRoot())

        assertEquals(1, tree.nodes.size)
        assertTrue("没有 file_url 的帖不该可下载", tree.downloadable.isEmpty())
    }

    @Test
    fun `self returned by children search is filtered out`() = runTest {
        // 实测过的真实行为：`?tags=parent:{id}` 会把 id 自己也带出来。
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L, 1L)),
        )

        val tree = fetcher.fetchTree(1L, siteRoot = siteRoot(), scope = TreeScope.WholeTree)

        assertEquals(setOf(1L, 2L), tree.nodes.map { it.id }.toSet())
        assertEquals(listOf(1L to 2L), tree.edges)
    }

    // ------------------------------------------------------------ 请求次数

    @Test
    fun `only non leaf nodes trigger a children request`() = runTest {
        serveTree(
            posts = mapOf(
                1L to post(1, parentId = null, hasChildren = true),
                2L to post(2, parentId = 1, hasChildren = false),
                3L to post(3, parentId = 1, hasChildren = false),
            ),
            children = mapOf(1L to listOf(2L, 3L)),
        )

        fetcher.fetchTree(1L, siteRoot = siteRoot(), scope = TreeScope.WholeTree)

        val childrenRequests = requestedPaths.count { it.contains("/posts.json") }
        assertEquals("只有 1 个非叶子节点，应只有 1 次子帖请求", 1, childrenRequests)
    }

    // ------------------------------------------------------------ helpers

    private fun post(
        id: Long,
        parentId: Long?,
        hasChildren: Boolean,
        status: String = "active",
        fileUrl: String? = "/data/original/aa/bb/abc$id.jpg",
    ): String = buildString {
        append("{")
        append("\"id\":$id,")
        append("\"parent_id\":").append(parentId?.toString() ?: "null").append(",")
        append("\"has_children\":$hasChildren,")
        append("\"status\":\"$status\",")
        append("\"file_ext\":\"jpg\",")
        append("\"file_size\":1234,")
        if (fileUrl != null) append("\"file_url\":\"$fileUrl\",") else append("\"file_url\":null,")
        append("\"tag_string_general\":\"1girl solo\",")
        append("\"tag_string_artist\":\"some_artist\"")
        append("}")
    }

    private fun serveTree(
        posts: Map<Long, String>,
        children: Map<Long, List<Long>>,
    ) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                requestedPaths += path

                val single = Regex("""/posts/(\d+)\.json$""").find(path)
                if (single != null) {
                    val id = single.groupValues[1].toLong()
                    val body = posts[id]
                    return if (body != null) {
                        MockResponse().setBody(body)
                    } else {
                        MockResponse().setResponseCode(404)
                    }
                }

                if (path.startsWith("/posts.json")) {
                    val parent = Regex("""parent:(\d+)""").find(path)?.groupValues?.get(1)?.toLong()
                        ?: return MockResponse().setBody("[]")
                    val ids = children[parent].orEmpty()
                    val arr = ids.mapNotNull { posts[it] }.joinToString(",", "[", "]")
                    return MockResponse().setBody(arr)
                }

                return MockResponse().setResponseCode(404)
            }
        }
    }
}
