package io.github.universalprogressions.nexus.collect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采集视图的纯逻辑。
 *
 * 这里钉的是**产品语义**，不是实现细节：
 * - 认得的站点不许给假按钮（同 `LinkAnalyzerTest` 的立场）；
 * - 地址栏的截断不能把域名截掉。
 */
class CollectDecisionTest {

    // ── 页面能做什么 ─────────────────────────────────────────

    @Test
    fun `danbooru post 给出整帖导入`() {
        val offer = CollectDecision.offer("https://danbooru.donmai.us/posts/12177412")

        assertTrue("应该是 Importable，实际 $offer", offer is CollectOffer.Importable)
        offer as CollectOffer.Importable
        assertEquals("danbooru", offer.site)
        assertEquals("https://danbooru.donmai.us/posts/12177412", offer.url)
        assertTrue(offer.summary.contains("12177412"))
    }

    @Test
    fun `nhentai gallery 给出直下载入口`() {
        val offer = CollectDecision.offer("https://nhentai.net/g/123456/")

        assertTrue("应该是 DirectDownload，实际 $offer", offer is CollectOffer.DirectDownload)
        offer as CollectOffer.DirectDownload
        assertEquals("nhentai", offer.site)
        assertEquals("https://nhentai.net/g/123456/", offer.url)
        assertTrue(offer.summary.contains("123456"))
    }

    @Test
    fun `pixiv artwork 给出直下载入口`() {
        val offer = CollectDecision.offer("https://www.pixiv.net/artworks/12345678")
        assertTrue("应该是 DirectDownload，实际 $offer", offer is CollectOffer.DirectDownload)
        offer as CollectOffer.DirectDownload
        assertEquals("pixiv", offer.site)
        assertEquals("https://www.pixiv.net/artworks/12345678", offer.url)
        assertTrue(offer.summary.contains("12345678"))
    }

    @Test
    fun `pixiv 用户页只给说明`() {
        val offer = CollectDecision.offer("https://www.pixiv.net/users/5995704")
        assertTrue(offer is CollectOffer.NoticeOnly)
    }

    @Test
    fun `不认识的站点没有动作`() {
        assertEquals(CollectOffer.None, CollectDecision.offer("https://example.com/a/b"))
    }

    @Test
    fun `空白地址没有动作`() {
        assertEquals(CollectOffer.None, CollectDecision.offer(""))
        assertEquals(CollectOffer.None, CollectDecision.offer("about:blank"))
    }

    // ── 地址栏 ───────────────────────────────────────────────

    @Test
    fun `显示时去掉 scheme 和 www`() {
        assertEquals(
            "danbooru.donmai.us/posts/1",
            CollectUrl.displayable("https://www.danbooru.donmai.us/posts/1"),
        )
    }

    @Test
    fun `超长地址保留首尾`() {
        val long = "https://danbooru.donmai.us/posts/" + "9".repeat(200)
        val shown = CollectUrl.displayable(long, max = 40)

        assertTrue("必须带省略号", shown.contains("…"))
        assertTrue("域名不能被截掉", shown.startsWith("danbooru.donmai.us"))
        assertTrue("不能超过上限（含省略号）", shown.length <= 40)
    }

    // ── 输入规范化 ───────────────────────────────────────────

    @Test
    fun `没有 scheme 时补 https`() {
        assertEquals(
            "https://danbooru.donmai.us/posts/1",
            CollectUrl.normalize("  danbooru.donmai.us/posts/1  "),
        )
    }

    @Test
    fun `保留已有的 http 与 https`() {
        assertEquals("http://a.com/x", CollectUrl.normalize("http://a.com/x"))
        assertEquals("https://a.com/x", CollectUrl.normalize("https://a.com/x"))
    }

    @Test
    fun `其他 scheme 一律拒绝`() {
        assertNull(CollectUrl.normalize("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(CollectUrl.normalize("file:///sdcard/x.html"))
        assertNull(CollectUrl.normalize("javascript:alert(1)"))
        assertNull(CollectUrl.normalize("   "))
    }

    @Test
    fun `带端口的输入仍当作域名`() {
        // 没有 `//`、冒号后全是数字 → 是端口不是 scheme，要补 https 而不是拒绝。
        assertEquals("https://localhost:8080/x", CollectUrl.normalize("localhost:8080/x"))
        assertEquals("https://a.com:8080", CollectUrl.normalize("a.com:8080"))
    }

    // ── 从分享文本里挖链接 ───────────────────────────────────

    @Test
    fun `分享文本里夹着链接时能挖出来`() {
        assertEquals(
            "https://danbooru.donmai.us/posts/1",
            CollectUrl.extractUrl("看看这个 https://danbooru.donmai.us/posts/1 很不错"),
        )
    }

    @Test
    fun `标题加换行加链接`() {
        // Chrome 分享出来常见这个形状
        assertEquals(
            "https://danbooru.donmai.us/posts/2?q=1",
            CollectUrl.extractUrl("Some title | Danbooru\nhttps://danbooru.donmai.us/posts/2?q=1"),
        )
    }

    @Test
    fun `链接末尾的中文句号不算链接的一部分`() {
        assertEquals(
            "https://danbooru.donmai.us/posts/3",
            CollectUrl.extractUrl("分享给你 https://danbooru.donmai.us/posts/3。"),
        )
    }

    @Test
    fun `链接末尾的英文标点也要剥掉`() {
        assertEquals(
            "https://example.com/a",
            CollectUrl.extractUrl("(see https://example.com/a)"),
        )
    }

    @Test
    fun `只有域名没有 scheme 也能认`() {
        assertEquals(
            "https://danbooru.donmai.us/posts/4",
            CollectUrl.extractUrl("danbooru.donmai.us/posts/4"),
        )
    }

    @Test
    fun `普通文字不当作链接`() {
        assertNull(CollectUrl.extractUrl("今天天气不错"))
        assertNull(CollectUrl.extractUrl("hello world"))
        assertNull(CollectUrl.extractUrl(""))
    }
}
