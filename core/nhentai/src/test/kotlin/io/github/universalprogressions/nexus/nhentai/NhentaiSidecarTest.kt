package io.github.universalprogressions.nexus.nhentai

import io.github.universalprogressions.nexus.common.tag.TagCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NhentaiSidecarTest {

    private fun gallery() = NhentaiGallery(
        galleryId = 123456,
        mediaId = "987654",
        titles = NhentaiTitles(
            english = "English Title",
            japanese = "日本語タイトル",
            pretty = "Pretty Title",
        ),
        cover = NhentaiImage(
            url = "https://t.nhentai.net/galleries/987654/cover.webp.webp",
            width = 350,
            height = 496,
        ),
        tags = listOf(
            NhentaiTag(1, "ahegao", TagCategory.General, 5000, "tag"),
            NhentaiArtistTag(),
        ),
    )

    private fun NhentaiArtistTag() =
        NhentaiTag(2, "some_artist", TagCategory.Artist, 100, "artist")

    // ---------------------------------------------------------------- 转换

    @Test
    fun `converts a gallery into a sidecar`() {
        val sidecar = gallery().toSidecar()

        assertEquals(NhentaiSidecar.SITE, sidecar.site)
        assertEquals(123456L, sidecar.galleryId)
        assertEquals("https://nhentai.net/g/123456", sidecar.url)
        assertEquals("Pretty Title", sidecar.titles.pretty)
        assertEquals(
            "https://t.nhentai.net/galleries/987654/cover.webp.webp",
            sidecar.cover,
        )
        assertEquals(2, sidecar.tags.size)
    }

    @Test
    fun `tags carry name category and provenance`() {
        val ahegao = gallery().toSidecar().tags.single { it.name == "ahegao" }

        assertEquals("general", ahegao.category)
        assertEquals(1L, ahegao.sourceId)
        assertEquals("tag", ahegao.sourceType)
    }

    @Test
    fun `artist tags keep their category`() {
        val artist = gallery().toSidecar().tags.single { it.name == "some_artist" }

        assertEquals("artist", artist.category)
    }

    // ---------------------------------------------------------------- 序列化

    @Test
    fun `round trips through json without loss`() {
        val original = gallery().toSidecar()

        val restored = NhentaiSidecar.decode(NhentaiSidecar.encode(original))

        assertEquals(original, restored)
    }

    @Test
    fun `encoded json contains the expected keys`() {
        val text = NhentaiSidecar.encode(gallery().toSidecar())

        listOf("\"site\"", "\"id\"", "\"url\"", "\"titles\"", "\"cover\"", "\"tags\"").forEach {
            assertTrue("missing key $it", it in text)
        }
    }

    @Test
    fun `encoded json does not mention page counts`() {
        val text = NhentaiSidecar.encode(gallery().toSidecar())

        // 页数不进旁车：用户手上有可能是去广告的纯净版，数量本来就对不上
        assertTrue("must not serialise num_pages", "num_pages" !in text)
        assertTrue("must not serialise pages", "\"pages\"" !in text)
    }

    @Test
    fun `decodes a hand written file`() {
        val text = """
        {
          "site": "nhentai",
          "id": 42,
          "url": "https://nhentai.net/g/42",
          "titles": {"english": "E", "japanese": "J", "pretty": "P"},
          "cover": "https://t.nhentai.net/x/cover.jpg",
          "tags": [{"name": "solo", "category": "general"}]
        }
        """.trimIndent()

        val sidecar = NhentaiSidecar.decode(text)

        assertEquals(42L, sidecar.galleryId)
        assertEquals("P", sidecar.displayTitle)
        assertEquals(1, sidecar.tags.size)
        // 缺省的溯源字段应当有默认值，不炸
        assertEquals(0L, sidecar.tags.single().sourceId)
        assertEquals("", sidecar.tags.single().sourceType)
    }

    @Test
    fun `tolerates unknown fields from a future version`() {
        val text = """
        {
          "site": "nhentai",
          "id": 1,
          "url": "u",
          "titles": {},
          "tags": [],
          "some_future_field": {"nested": true}
        }
        """.trimIndent()

        val sidecar = NhentaiSidecar.decode(text)

        assertEquals(1L, sidecar.galleryId)
    }

    @Test
    fun `display title falls back through the title triple`() {
        fun sidecar(titles: NhentaiSidecar.Titles) =
            NhentaiSidecar(galleryId = 1L, url = "u", titles = titles)

        assertEquals("P", sidecar(NhentaiSidecar.Titles(pretty = "P")).displayTitle)
        assertEquals("E", sidecar(NhentaiSidecar.Titles(english = "E")).displayTitle)
        assertEquals("J", sidecar(NhentaiSidecar.Titles(japanese = "J")).displayTitle)
    }

    @Test
    fun `sidecar has a fixed file name`() {
        // 用文件夹划分 gallery，所以一个目录只有一份旁车，固定名就够
        assertEquals("nhentai.json", NhentaiSidecar.FILE_NAME)
    }

    @Test
    fun `fixed name does not collide with danbooru sidecars`() {
        // Danbooru 是「一个媒体文件一个同名 JSON」（abc.png → abc.json），
        // 我们是「一个目录一份 nhentai.json」。两者命名空间不重叠。
        assertTrue("nhentai.json" !in listOf("abc.json", "aabbcc.png.json"))
        assertTrue(!NhentaiSidecar.FILE_NAME.endsWith(".png.json"))
    }
}
