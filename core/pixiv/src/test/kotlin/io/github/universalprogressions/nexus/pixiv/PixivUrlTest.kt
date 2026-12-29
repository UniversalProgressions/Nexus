package io.github.universalprogressions.nexus.pixiv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PixivUrlTest {

    @Test
    fun `artwork URLs and legacy medium URL map to one illust id`() {
        for (url in listOf(
            "https://www.pixiv.net/artworks/115093123",
            "https://www.pixiv.net/en/artworks/115093123?utm_source=x",
            "https://pixiv.net/artworks/115093123/",
            "https://www.pixiv.net/i/115093123",
            "https://www.pixiv.net/member_illust.php?mode=medium&illust_id=115093123",
        )) {
            val ref = PixivUrl.parse(url)!!
            assertEquals(url, 115093123L, ref.illustId)
            assertEquals("https://www.pixiv.net/artworks/115093123", ref.canonicalUrl)
        }
    }

    @Test
    fun `novels users other artwork pages and malformed IDs are rejected`() {
        assertNull(PixivUrl.parse("https://www.pixiv.net/novel/show.php?id=123"))
        assertNull(PixivUrl.parse("https://www.pixiv.net/novels/123"))
        assertNull(PixivUrl.parse("https://www.pixiv.net/users/123"))
        assertNull(PixivUrl.parse("https://www.pixiv.net/artworks/123/pages"))
        assertNull(PixivUrl.parse("https://www.pixiv.net/artworks/not-a-number"))
        assertNull(PixivUrl.parse("https://www.pixiv.net/member_illust.php?mode=big&illust_id=1"))
    }
}
