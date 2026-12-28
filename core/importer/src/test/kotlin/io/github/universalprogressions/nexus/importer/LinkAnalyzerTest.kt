package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.common.LinkAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「剪贴板里这个链接能不能用 Nexus 处理」—— 悬浮窗的核心判断。
 *
 * nhentai 已支持直接下载 gallery，因此现在也是 Supported；
 * 界面必须把它分派到 nhentai 直下载，而不是 Danbooru 的树导入。
 */
class LinkAnalyzerTest {

    // ------------------------------------------------------------ Danbooru

    @Test
    fun `danbooru post is supported`() {
        val result = LinkAnalyzer.analyze("https://danbooru.donmai.us/posts/12177412")

        assertTrue("应该是 Supported，实际 $result", result is LinkAnalysis.Supported)
        result as LinkAnalysis.Supported
        assertEquals("danbooru", result.site)
        assertEquals("12177412", result.targetId)
        assertTrue(result.summary.contains("12177412"))
    }

    @Test
    fun `danbooru with query string is supported`() {
        // 用户从浏览器复制时会带上 query
        val result = LinkAnalyzer.analyze(
            "https://danbooru.donmai.us/posts/12201102?q=parent%3A12175617",
        )

        assertTrue(result is LinkAnalysis.Supported)
        assertEquals("12201102", (result as LinkAnalysis.Supported).targetId)
    }

    @Test
    fun `danbooru mirror is supported`() {
        val result = LinkAnalyzer.analyze("https://safebooru.donmai.us/posts/1")

        assertTrue(result is LinkAnalysis.Supported)
        assertEquals("1", (result as LinkAnalysis.Supported).targetId)
    }

    @Test
    fun `danbooru non post path is unrecognized`() {
        // 是 danbooru 的域名，但不是帖子页
        val result = LinkAnalyzer.analyze("https://danbooru.donmai.us/wiki_pages/help%3Apools")

        assertTrue("应该是 Unrecognized，实际 $result", result is LinkAnalysis.Unrecognized)
        assertTrue((result as LinkAnalysis.Unrecognized).reason.contains("帖子"))
    }

    // ------------------------------------------------------------ nhentai

    @Test
    fun `nhentai gallery is supported and has its gallery id`() {
        val result = LinkAnalyzer.analyze("https://nhentai.net/g/691431")

        assertTrue("应该是 Supported，实际 $result", result is LinkAnalysis.Supported)
        result as LinkAnalysis.Supported
        assertEquals("nhentai", result.site)
        assertEquals("691431", result.targetId)
        assertTrue("摘要里应提到画廊 id", result.summary.contains("691431"))
    }

    @Test
    fun `nhentai with slug is recognized`() {
        val result = LinkAnalyzer.analyze("https://nhentai.net/g/123456/some-title-here/")

        assertTrue(result is LinkAnalysis.Supported)
        assertEquals("123456", (result as LinkAnalysis.Supported).targetId)
    }

    // ------------------------------------------------------------ pixiv

    @Test
    fun `pixiv is recognized but not supported`() {
        val result = LinkAnalyzer.analyze("https://www.pixiv.net/artworks/12345678")

        assertTrue(result is LinkAnalysis.RecognizedButUnavailable)
        assertEquals("pixiv", (result as LinkAnalysis.RecognizedButUnavailable).site)
        assertTrue(result.reason.contains("暂未支持"))
    }

    // ------------------------------------------------------------ 其他

    @Test
    fun `unknown site is unrecognized with host shown`() {
        val result = LinkAnalyzer.analyze("https://example.com/foo")

        assertTrue(result is LinkAnalysis.Unrecognized)
        result as LinkAnalysis.Unrecognized
        assertEquals("example.com", result.host)
        assertTrue("应告诉用户是哪个站", result.reason.contains("example.com"))
    }

    @Test
    fun `plain text is unrecognized`() {
        val result = LinkAnalyzer.analyze("just some text")

        assertTrue(result is LinkAnalysis.Unrecognized)
        assertTrue((result as LinkAnalysis.Unrecognized).reason.contains("https://"))
    }

    @Test
    fun `blank input is empty`() {
        val result = LinkAnalyzer.analyze("   \n  ")

        assertTrue(result is LinkAnalysis.Unrecognized)
        assertEquals("", result.raw)
    }

    @Test
    fun `url with port is rejected`() {
        // 带端口 = 可能是 IP 直连，绕过域名白名单
        val result = LinkAnalyzer.analyze("https://danbooru.donmai.us:8080/posts/1")

        assertTrue("带端口应拒绝，实际 $result", result is LinkAnalysis.Unrecognized)
    }

    @Test
    fun `whitespace around url is trimmed`() {
        val result = LinkAnalyzer.analyze("  https://danbooru.donmai.us/posts/42  \n")

        assertTrue(result is LinkAnalysis.Supported)
        assertEquals("42", (result as LinkAnalysis.Supported).targetId)
        assertEquals("https://danbooru.donmai.us/posts/42", result.raw)
    }

    @Test
    fun `lookalike host is not treated as danbooru`() {
        // `notdonmai.us` 不该被当成 donmai.us —— 后缀匹配必须带点
        val result = LinkAnalyzer.analyze("https://notdonmai.us/posts/1")

        assertTrue(
            "相似域名不能被当成 Danbooru，实际 $result",
            result is LinkAnalysis.Unrecognized,
        )
    }
}
