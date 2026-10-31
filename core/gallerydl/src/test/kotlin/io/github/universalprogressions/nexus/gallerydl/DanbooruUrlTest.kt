package io.github.universalprogressions.nexus.gallerydl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
