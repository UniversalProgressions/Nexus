package io.github.universalprogressions.nexus.nhentai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NhentaiUrlTest {

    @Test
    fun `parses a plain gallery url`() {
        val ref = NhentaiUrl.parse("https://nhentai.net/g/123456")

        assertEquals(123456L, ref?.galleryId)
    }

    @Test
    fun `accepts a trailing slash`() {
        assertEquals(42L, NhentaiUrl.parse("https://nhentai.net/g/42/")?.galleryId)
    }

    @Test
    fun `accepts a title slug after the id`() {
        val url = "https://nhentai.net/g/123456/some-long-title-slug/"

        assertEquals(123456L, NhentaiUrl.parse(url)?.galleryId)
    }

    @Test
    fun `accepts a page number after the id`() {
        // 旧式链接：/g/123/5/ 指向第 5 页
        assertEquals(123L, NhentaiUrl.parse("https://nhentai.net/g/123/5/")?.galleryId)
    }

    @Test
    fun `ignores query and fragment`() {
        val url = "https://nhentai.net/g/7?ref=share#page"

        assertEquals(7L, NhentaiUrl.parse(url)?.galleryId)
    }

    @Test
    fun `accepts the www host`() {
        assertEquals(9L, NhentaiUrl.parse("https://www.nhentai.net/g/9")?.galleryId)
    }

    @Test
    fun `rejects other hosts`() {
        assertNull(NhentaiUrl.parse("https://example.com/g/1"))
        assertNull(NhentaiUrl.parse("https://nhentai.net.evil.com/g/1"))
        assertNull(NhentaiUrl.parse("https://danbooru.donmai.us/posts/1"))
    }

    @Test
    fun `rejects non gallery paths`() {
        assertNull(NhentaiUrl.parse("https://nhentai.net/"))
        assertNull(NhentaiUrl.parse("https://nhentai.net/g/"))
        assertNull(NhentaiUrl.parse("https://nhentai.net/tag/ahegao/"))
        assertNull(NhentaiUrl.parse("https://nhentai.net/g/abc"))
    }

    @Test
    fun `rejects urls without a scheme`() {
        assertNull(NhentaiUrl.parse("nhentai.net/g/1"))
        assertNull(NhentaiUrl.parse("/g/1"))
        assertNull(NhentaiUrl.parse(""))
    }

    @Test
    fun `rejects an explicit port to avoid allowlist bypass`() {
        assertNull(NhentaiUrl.parse("https://nhentai.net:8080/g/1"))
    }

    @Test
    fun `rejects zero and negative ids`() {
        assertNull(NhentaiUrl.parse("https://nhentai.net/g/0"))
    }

    @Test
    fun `canonical and api urls are derived from the id`() {
        val ref = NhentaiUrl.parse("https://www.nhentai.net/g/555/title/")!!

        assertEquals("https://nhentai.net/g/555", ref.canonicalUrl)
        // v2 且路径是复数的 /galleries/。v1 的 /api/gallery/{id} 已下线。
        assertEquals("https://nhentai.net/api/v2/galleries/555", ref.apiUrl)
    }
}
