package io.github.universalprogressions.nexus.nhentai

import io.github.universalprogressions.nexus.common.tag.TagCategory
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NhentaiMappingTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parse(fixture: String): NhentaiGallery =
        json.decodeFromString<NhentaiGalleryDto>(fixture).toDomain()

    // ---------------------------------------------------------------- 基本字段

    @Test
    fun `maps ids and titles`() {
        val g = parse(FIXTURE)

        assertEquals(123456L, g.galleryId)
        assertEquals("987654", g.mediaId)
        assertEquals("Pretty Title", g.titles.pretty)
        assertEquals("English Title", g.titles.english)
        assertEquals("日本語タイトル", g.titles.japanese)
    }

    @Test
    fun `display title prefers pretty then english then japanese`() {
        assertEquals("Pretty Title", parse(FIXTURE).displayTitle)
        assertEquals("English Title", parse(FIXTURE_NO_PRETTY).displayTitle)
        assertEquals("日本語タイトル", parse(FIXTURE_ONLY_JAPANESE).displayTitle)
    }

    // ---------------------------------------------------------------- 封面
    //
    // v2 直接给相对路径，拼上 t.nhentai.net 即可。

    @Test
    fun `cover url is host plus the path from the api`() {
        val g = parse(FIXTURE)

        assertEquals(
            "https://t.nhentai.net/galleries/987654/cover.webp.webp",
            g.cover.url,
        )
    }

    @Test
    fun `doubled extension in the path is preserved verbatim`() {
        // nhentai 自己返回过 `cover.webp.webp`，原样使用，不要“修正”
        val g = parse(FIXTURE)

        assertTrue("path must not be rewritten", g.cover.url.endsWith("cover.webp.webp"))
    }

    @Test
    fun `cover dimensions are carried through`() {
        val g = parse(FIXTURE)

        assertEquals(350, g.cover.width)
        assertEquals(496, g.cover.height)
    }

    @Test
    fun `missing cover yields an empty url`() {
        val g = parse(FIXTURE_NO_COVER)

        assertEquals("", g.cover.url)
        assertTrue(g.cover.isEmpty)
    }

    // ---------------------------------------------------------------- pages
    //
    // pages 只用于直接下载；手动导入仍然不能用它校验本地文件夹数量。

    @Test
    fun `pages are exposed in order with full image urls and dimensions`() {
        val pages = parse(FIXTURE).pages

        assertEquals(2, pages.size)
        assertEquals(1, pages[0].number)
        assertEquals("https://i.nhentai.net/galleries/987654/1.webp", pages[0].url)
        assertEquals(1280, pages[0].width)
        assertEquals(1813, pages[0].height)
        assertEquals(2, pages[1].number)
        assertEquals("https://i.nhentai.net/galleries/987654/2.webp", pages[1].url)
    }

    @Test
    fun `gallery without pages still works for metadata-only flows`() {
        assertTrue(parse(FIXTURE_NO_COVER).pages.isEmpty())
    }

    // ---------------------------------------------------------------- 标签

    @Test
    fun `tags are mapped to our categories`() {
        val byName = parse(FIXTURE).tags.associateBy { it.name }

        assertEquals(TagCategory.General, byName["ahegao"]?.category)
        assertEquals(TagCategory.Artist, byName["some_artist"]?.category)
        assertEquals(TagCategory.Copyright, byName["some_parody"]?.category)
        assertEquals(TagCategory.Character, byName["some_character"]?.category)
    }

    @Test
    fun `unknown tag types fall back to general but keep the raw type`() {
        val language = parse(FIXTURE).tags.single { it.name == "english" }

        assertEquals(TagCategory.General, language.category)
        assertEquals("language", language.rawType)
    }

    @Test
    fun `tag ids and counts are preserved for provenance`() {
        val ahegao = parse(FIXTURE).tags.single { it.name == "ahegao" }

        assertEquals(1L, ahegao.id)
        assertEquals(5000L, ahegao.count)
    }

    @Test
    fun `canonical url is built from the gallery id`() {
        assertEquals("https://nhentai.net/g/123456", parse(FIXTURE).canonicalUrl)
    }

    @Test
    fun `v2 extra fields are ignored`() {
        // v2 的 tag 带 slug / description，页面带 thumbnail，都不影响解析
        assertEquals(123456L, parse(FIXTURE).galleryId)
    }

    // ---------------------------------------------------------------- fixtures
    //
    // 结构照抄 v2 真实响应（2026-10 抓取 691431 的字段名与层次）。

    private companion object {
        val FIXTURE = """
        {
          "id": 123456,
          "media_id": "987654",
          "title": {
            "english": "English Title",
            "japanese": "日本語タイトル",
            "pretty": "Pretty Title"
          },
          "cover": {"path": "galleries/987654/cover.webp.webp", "width": 350, "height": 496},
          "thumbnail": {"path": "galleries/987654/thumb.webp", "width": 250, "height": 354},
          "scanlator": "SomeScanlator",
          "upload_date": 1700000000,
          "tags": [
            {"id": 1, "type": "tag", "name": "ahegao", "slug": "ahegao", "url": "/tag/ahegao/", "count": 5000},
            {"id": 2, "type": "artist", "name": "some_artist", "slug": "some-artist", "url": "/artist/some-artist/", "count": 100},
            {"id": 3, "type": "parody", "name": "some_parody", "slug": "some-parody", "url": "/parody/some-parody/", "count": 200},
            {"id": 4, "type": "character", "name": "some_character", "slug": "some-character", "url": "/character/some-character/", "count": 300},
            {"id": 5, "type": "language", "name": "english", "slug": "english", "url": "/language/english/", "count": 900000}
          ],
          "num_pages": 2,
          "num_favorites": 1234,
          "pages": [
            {"number": 1, "path": "galleries/987654/1.webp", "width": 1280, "height": 1813,
             "thumbnail": "galleries/987654/1t.webp", "thumbnail_width": 200, "thumbnail_height": 284},
            {"number": 2, "path": "galleries/987654/2.webp", "width": 1280, "height": 1812,
             "thumbnail": "galleries/987654/2t.webp.webp", "thumbnail_width": 200, "thumbnail_height": 283}
          ]
        }
        """.trimIndent()

        val FIXTURE_NO_PRETTY = """
        {
          "id": 1, "media_id": "1",
          "title": {"english": "English Title", "japanese": "", "pretty": ""},
          "cover": {"path": "galleries/1/cover.jpg", "width": 350, "height": 500}
        }
        """.trimIndent()

        val FIXTURE_ONLY_JAPANESE = """
        {
          "id": 1, "media_id": "1",
          "title": {"english": "", "japanese": "日本語タイトル", "pretty": ""},
          "cover": {"path": "galleries/1/cover.jpg", "width": 350, "height": 500}
        }
        """.trimIndent()

        val FIXTURE_NO_COVER = """
        {"id": 1, "media_id": "1"}
        """.trimIndent()
    }
}
