package io.github.universalprogressions.nexus.collect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采集视图的状态机。
 *
 * 这里的用例都是从真机上踩出来的，不是设想出来的 ——
 * 尤其是「进度条卡住」那条。
 */
class CollectViewModelTest {

    private fun vm() = CollectViewModel()

    @Test
    fun `打开页面后处于加载中`() {
        val vm = vm()
        vm.onPageStarted("https://danbooru.donmai.us/posts/1")

        assertTrue(vm.state.value.session.loading)
        assertEquals(0, vm.state.value.session.progress)
    }

    @Test
    fun `onPageFinished 结束加载`() {
        val vm = vm()
        vm.onPageStarted("https://danbooru.donmai.us/posts/1")
        vm.onPageFinished("https://danbooru.donmai.us/posts/1", canGoBack = false, canGoForward = false)

        assertFalse(vm.state.value.session.loading)
        assertEquals(100, vm.state.value.session.progress)
    }

    @Test
    fun `前进态跟着历史变化`() {
        val vm = vm()

        // 刚打开：不能退也不能进
        vm.onVisited("https://a.com/1", canGoBack = false, canGoForward = false)
        assertFalse(vm.state.value.session.canGoBack)
        assertFalse(vm.state.value.session.canGoForward)

        // 前进一步：能退，但不能进
        vm.onVisited("https://a.com/2", canGoBack = true, canGoForward = false)
        assertTrue(vm.state.value.session.canGoBack)
        assertFalse(vm.state.value.session.canGoForward)

        // 后退一步：不能退，但能进 —— 这就是「前进」按钮该亮起来的时刻
        vm.onVisited("https://a.com/1", canGoBack = false, canGoForward = true)
        assertFalse(vm.state.value.session.canGoBack)
        assertTrue(vm.state.value.session.canGoForward)
    }

    /**
     * 回归：进度条必须能被 `onProgressChanged(100)` 关掉。
     *
     * 第三方页面会触发被我们拦下的导航（`intent://` 之类），那次加载
     * **不会**有 `onPageFinished`。只认 finished 的话进度条永远挂着。
     */
    @Test
    fun `进度到 100 就算加载结束，不必等 onPageFinished`() {
        val vm = vm()
        vm.onPageStarted("https://danbooru.donmai.us/posts/1")

        vm.onProgress(40)
        assertTrue("中途不该结束", vm.state.value.session.loading)

        vm.onProgress(100)
        assertFalse("到 100 必须结束，否则进度条会一直挂着", vm.state.value.session.loading)
    }

    @Test
    fun `被拦下的导航会复位加载态`() {
        val vm = vm()
        vm.onPageStarted("https://danbooru.donmai.us/posts/1")
        vm.onNavigationBlocked()

        assertFalse(vm.state.value.session.loading)
    }

    @Test
    fun `地址变化时同步更新能做什么`() {
        val vm = vm()
        vm.onVisited("https://danbooru.donmai.us/posts/12177412", canGoBack = false, canGoForward = false)

        val offer = vm.state.value.offer
        assertTrue(offer is CollectOffer.Importable)
        assertEquals("danbooru", (offer as CollectOffer.Importable).site)
    }

    @Test
    fun `搜索页提供导入整个搜索`() {
        val vm = vm()
        vm.onVisited("https://danbooru.donmai.us/posts/12177412", canGoBack = false, canGoForward = false)
        vm.onVisited(
            "https://danbooru.donmai.us/posts?tags=linear_71",
            canGoBack = true,
            canGoForward = true,
        )

        val offer = vm.state.value.offer
        assertTrue("搜索页应该给整体导入入口：$offer", offer is CollectOffer.CollectionImportable)
        val collection = offer as CollectOffer.CollectionImportable
        assertEquals(CollectOffer.CollectionImportable.Kind.Search, collection.kind)
        assertTrue("URL 应该保留 tags 查询", collection.url.contains("tags=linear_71"))
    }

    @Test
    fun `pool 页面提供导入整个画集`() {
        val offer = CollectDecision.offer("https://danbooru.donmai.us/pools/32863")

        assertTrue("pool 页应该给整体导入入口：$offer", offer is CollectOffer.CollectionImportable)
        val collection = offer as CollectOffer.CollectionImportable
        assertEquals(CollectOffer.CollectionImportable.Kind.Pool, collection.kind)
        assertEquals("danbooru", collection.site)
    }

    @Test
    fun `wiki 页面完全不可导入`() {
        val vm = vm()
        vm.onVisited("https://danbooru.donmai.us/wiki_pages/1", canGoBack = false, canGoForward = false)

        assertEquals(CollectOffer.None, vm.state.value.offer)
    }

    @Test
    fun `主框架错误只影响加载态，不清空地址`() {
        val vm = vm()
        vm.onPageStarted("https://example.com/a")
        vm.onMainFrameError("网络错误")

        assertFalse(vm.state.value.session.loading)
        assertEquals("https://example.com/a", vm.state.value.session.url)
        assertEquals("网络错误", vm.state.value.session.error)
    }
}
