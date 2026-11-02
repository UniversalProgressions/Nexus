package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * **联网冒烟测试** —— 用真实的 Danbooru 数据验证树遍历。
 *
 * 默认跳过（没有网络的环境会失败）。手动跑：
 *
 * ```
 * ./gradlew :core:gallerydl:test --tests "*LiveTreeSmokeTest*"
 * ```
 *
 * 用的例子是用户提供的那条链：
 * ```
 * 12175617 → 12201102 → 12132894
 * ```
 */
class LiveTreeSmokeTest {

    private val fetcher = DanbooruTreeFetcher(
        DanbooruClient(
            httpClient = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build(),
            minIntervalMillis = 1_000,
        ),
    )

    @Test
    fun `fetches real tree from middle node`() = runTest {
        val tree = fetcher.fetchTree(12201102L, scope = TreeScope.WholeTree)

        println("root=${tree.rootId} nodes=${tree.nodes.size}")
        tree.nodes.forEach { n ->
            println("  post ${n.id} parent=${n.parentId} children=${n.hasChildren} status=${n.status}")
        }

        // 用户给的这条链至少有 3 个节点
        assertTrue("应当至少有 3 个节点，实际 ${tree.nodes.size}", tree.nodes.size >= 3)
        // 从中间节点出发，根应当是 12175617
        assertEquals(12175617L, tree.rootId)
        assertTrue(tree.byId.containsKey(12201102L))
        assertTrue(tree.byId.containsKey(12132894L))
    }
}
