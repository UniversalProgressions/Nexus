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

    // ---------------------------------------------------------------- 封面 URL
    //
    // media_id 不是 gallery_id —— 用错的话封面全是 404。

    @Test
    fun `cover url uses media id not gallery id`() {
        val g = parse(FIXTURE)

        assertEquals("https://t.nhentai.net/galleries/987654/cover.jpg", g.cover.url)
        assertTrue("must not contain the gallery id", "123456" !in g.cover.url)
    }

    @Test
    fun `cover dimensions are carried through`() {
        val g = parse(FIXTURE)

        assertEquals(350, g.cover.width)
        assertEquals(500, g.cover.height)
    }

    @Test
    fun `all four known type codes map correctly`() {
        assertEquals("png", extensionFor("p"))
        assertEquals("jpg", extensionFor("j"))
        assertEquals("gif", extensionFor("g"))
        assertEquals("webp", extensionFor("w"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown image type code fails loudly`() {
        parse(FIXTURE_UNKNOWN_IMAGE_TYPE)
    }

    @Test
    fun `missing cover type yields an empty url rather than throwing`() {
        val g = parse(FIXTURE_NO_COVER)

        assertEquals("", g.cover.url)
    }

    // ---------------------------------------------------------------- 页数
    //
    // 页数刻意不建模：用户手上的文件夹常常是去广告的纯净版，数量本就对不上。
    // 这一点由类型系统保证 —— NhentaiGallery 根本没有 pages 属性，
    // 调用方想校验也做不到。没有运行时断言可写，也不需要。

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

    // ---------------------------------------------------------------- fixtures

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
          "images": {
            "pages": [
              {"t": "j", "w": 1280, "h": 1815},
              {"t": "p", "w": 800, "h": 1200}
            ],
            "cover": {"t": "j", "w": 350, "h": 500},
            "thumbnail": {"t": "j", "w": 250, "h": 350}
          },
          "scanlator": "SomeScanlator",
          "upload_date": 1700000000,
          "tags": [
            {"id": 1, "type": "tag", "name": "ahegao", "count": 5000},
            {"id": 2, "type": "artist", "name": "some_artist", "count": 100},
            {"id": 3, "type": "parody", "name": "some_parody", "count": 200},
            {"id": 4, "type": "character", "name": "some_character", "count": 300},
            {"id": 5, "type": "language", "name": "english", "count": 900000}
          ],
          "num_pages": 2,
          "num_favorites": 1234
        }
        """.trimIndent()

        val FIXTURE_NO_PRETTY = """
        {
          "id": 1, "media_id": "1",
          "title": {"english": "English Title", "japanese": "", "pretty": ""},
          "images": {"pages": [], "cover": {"t":"j"}, "thumbnail": {"t":"j"}}
        }
        """.trimIndent()

        val FIXTURE_ONLY_JAPANESE = """
        {
          "id": 1, "media_id": "1",
          "title": {"english": "", "japanese": "日本語タイトル", "pretty": ""},
          "images": {"pages": [], "cover": {"t":"j"}, "thumbnail": {"t":"j"}}
        }
        """.trimIndent()

        val FIXTURE_NO_COVER = """
        {"id": 1, "media_id": "1", "images": {"pages": [], "cover": {}, "thumbnail": {}}}
        """.trimIndent()

        val FIXTURE_UNKNOWN_IMAGE_TYPE = """
        {
          "id": 1, "media_id": "1",
          "images": {"pages": [], "cover": {"t": "z"}, "thumbnail": {"t": "j"}}
        }
        """.trimIndent()
    }
}
