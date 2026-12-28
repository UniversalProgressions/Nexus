package io.github.universalprogressions.nexus.gallerydl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanbooruUrlTest {

    @Test
    fun `parses canonical post url`() {
        val ref = DanbooruUrl.parse("https://danbooru.donmai.us/posts/1234567")
        assertEquals(1234567L, ref?.postId)
        assertEquals("danbooru.donmai.us", ref?.host)
    }

    @Test
    fun `parses post show url`() {
        val ref = DanbooruUrl.parse("https://danbooru.donmai.us/post/show/42")
        assertEquals(42L, ref?.postId)
    }

    @Test
    fun `ignores query and fragment`() {
        val ref = DanbooruUrl.parse("https://danbooru.donmai.us/posts/7?ref=share#top")
        assertEquals(7L, ref?.postId)
    }

    @Test
    fun `accepts mirror hosts`() {
        assertEquals(1L, DanbooruUrl.parse("https://safebooru.donmai.us/posts/1")?.postId)
    }

    @Test
    fun `accepts trailing slash`() {
        assertEquals(9L, DanbooruUrl.parse("https://danbooru.donmai.us/posts/9/")?.postId)
    }

    @Test
    fun `rejects non allowlisted hosts`() {
        assertNull(DanbooruUrl.parse("https://example.com/posts/1"))
        assertNull(DanbooruUrl.parse("https://evil-donmai.us.attacker.com/posts/1"))
        assertNull(DanbooruUrl.parse("https://pixiv.net/artworks/1"))
    }

    @Test
    fun `rejects non post paths`() {
        assertNull(DanbooruUrl.parse("https://danbooru.donmai.us/posts"))
        assertNull(DanbooruUrl.parse("https://danbooru.donmai.us/wiki_pages/1"))
        assertNull(DanbooruUrl.parse("https://danbooru.donmai.us/posts/abc"))
        assertNull(DanbooruUrl.parse("https://danbooru.donmai.us/explore/posts/popular"))
    }

    @Test
    fun `rejects url without scheme`() {
        assertNull(DanbooruUrl.parse("danbooru.donmai.us/posts/1"))
        assertNull(DanbooruUrl.parse("/posts/1"))
        assertNull(DanbooruUrl.parse(""))
    }

    @Test
    fun `rejects explicit port to avoid allowlist bypass`() {
        assertNull(DanbooruUrl.parse("https://danbooru.donmai.us:8080/posts/1"))
    }

    @Test
    fun `canonical url and api url are derived from host`() {
        val ref = DanbooruUrl.parse("https://danbooru.donmai.us/post/show/5")!!
        assertEquals("https://danbooru.donmai.us/posts/5", ref.canonicalUrl)
        assertEquals("https://danbooru.donmai.us/posts/5.json", ref.apiUrl)
    }

    // ------------------------------------------------------------ pool

    @Test
    fun `parses pool url`() {
        val ref = DanbooruUrl.parseAny("https://danbooru.donmai.us/pools/32863")
        assertTrue("应是 pool 引用，实际：$ref", ref is DanbooruPoolRef)
        assertEquals(32863L, (ref as DanbooruPoolRef).poolId)
        assertEquals("https://danbooru.donmai.us/pools/32863.json", ref.apiUrl)
    }

    @Test
    fun `parses pool show url and mirror`() {
        val ref = DanbooruUrl.parseAny("https://safebooru.donmai.us/pool/show/42")
        assertEquals(42L, (ref as DanbooruPoolRef).poolId)
    }

    @Test
    fun `rejects pool without id`() {
        assertNull(DanbooruUrl.parseAny("https://danbooru.donmai.us/pools"))
        assertNull(DanbooruUrl.parseAny("https://danbooru.donmai.us/pools/abc"))
    }

    // ------------------------------------------------------------ 标签搜索

    @Test
    fun `parses tag search url`() {
        val ref = DanbooruUrl.parseAny("https://danbooru.donmai.us/posts?tags=linear_71")
        assertTrue("应是搜索引用，实际：$ref", ref is DanbooruSearchRef)
        assertEquals("linear_71", (ref as DanbooruSearchRef).tags)
    }

    @Test
    fun `decodes plus space and percent encoding`() {
        assertEquals(
            "linear_71 solo",
            (DanbooruUrl.parseAny("https://danbooru.donmai.us/posts?tags=linear_71+solo")
                as DanbooruSearchRef).tags,
        )
        assertEquals(
            "linear_71 solo -comic",
            (DanbooruUrl.parseAny("https://danbooru.donmai.us/posts?tags=linear_71%20solo%20-comic")
                as DanbooruSearchRef).tags,
        )
    }

    @Test
    fun `ignores other query params on search`() {
        val ref = DanbooruUrl.parseAny(
            "https://danbooru.donmai.us/posts?page=2&tags=linear_71&z=1",
        )
        assertEquals("linear_71", (ref as DanbooruSearchRef).tags)
    }

    @Test
    fun `rejects search without tags`() {
        assertNull(DanbooruUrl.parseAny("https://danbooru.donmai.us/posts"))
        assertNull(DanbooruUrl.parseAny("https://danbooru.donmai.us/posts?page=2"))
        assertNull(DanbooruUrl.parseAny("https://danbooru.donmai.us/posts?tags="))
        assertNull(DanbooruUrl.parseAny("https://danbooru.donmai.us/posts?tags=%20"))
    }

    @Test
    fun `legacy parse still only accepts posts`() {
        assertNull(DanbooruUrl.parse("https://danbooru.donmai.us/pools/1"))
        assertNull(DanbooruUrl.parse("https://danbooru.donmai.us/posts?tags=linear_71"))
    }
}
