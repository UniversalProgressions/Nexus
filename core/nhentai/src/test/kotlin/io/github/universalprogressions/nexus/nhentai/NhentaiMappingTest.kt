package io.github.universalprogressions.nexus.nhentai

import io.github.universalprogressions.nexus.common.tag.TagCategory
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NhentaiMappingTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parse(fixture: String): NhentaiGallery =
        json.decodeFromString<NhentaiGalleryDto>(fixture).toDomain()

    // ---------------------------------------------------------------- 基本字段

    @Test
    fun `maps ids, titles and counters`() {
        val g = parse(FIXTURE)

        assertEquals(123456L, g.galleryId)
        assertEquals("987654", g.mediaId)
        assertEquals("Pretty Title", g.titles.pretty)
        assertEquals("English Title", g.titles.english)
        assertEquals(3, g.numPages)
        assertEquals(1234L, g.numFavorites)
        assertEquals("SomeScanlator", g.scanlator)
    }

    @Test
    fun `blank scanlator becomes null`() {
        assertNull(parse(FIXTURE_NO_SCANLATOR).scanlator)
    }

    @Test
    fun `display title prefers pretty then english then japanese`() {
        assertEquals("Pretty Title", parse(FIXTURE).displayTitle)
        assertEquals("English Title", parse(FIXTURE_NO_PRETTY).displayTitle)
        assertEquals("日本語タイトル", parse(FIXTURE_ONLY_JAPANESE).displayTitle)
    }

    // ---------------------------------------------------------------- 图片 URL
    //
    // 最容易错的地方：图片 URL 用的是 media_id，不是 gallery id。
    // 规则来自 repos/nhentai/src/image.ts。

    @Test
    fun `page urls use media id not gallery id`() {
        val g = parse(FIXTURE)

        assertEquals("https://i.nhentai.net/galleries/987654/1.jpg", g.pages[0].image.url)
        assertTrue("must not contain the gallery id", g.pages.none { "123456" in it.image.url })
    }

    @Test
    fun `pages are numbered from one`() {
        assertEquals(listOf(1, 2, 3), parse(FIXTURE).pages.map { it.pageNumber })
    }

    @Test
    fun `page extensions come from the type code`() {
        val g = parse(FIXTURE)

        assertEquals("jpg", g.pages[0].image.extension)
        assertEquals("png", g.pages[1].image.extension)
        assertEquals("webp", g.pages[2].image.extension)
    }

    @Test
    fun `cover and thumbnail live on the thumbs host`() {
        val g = parse(FIXTURE)

        assertEquals("https://t.nhentai.net/galleries/987654/cover.jpg", g.cover.url)
        assertEquals("https://t.nhentai.net/galleries/987654/thumb.jpg", g.thumbnail.url)
    }

    @Test
    fun `image dimensions are carried through`() {
        val g = parse(FIXTURE)

        assertEquals(1280, g.pages[0].image.width)
        assertEquals(1815, g.pages[0].image.height)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown image type code fails loudly`() {
        parse(FIXTURE_UNKNOWN_IMAGE_TYPE)
    }

    @Test
    fun `all four known type codes map correctly`() {
        assertEquals("png", extensionFor("p"))
        assertEquals("jpg", extensionFor("j"))
        assertEquals("gif", extensionFor("g"))
        assertEquals("webp", extensionFor("w"))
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
    fun `tag counts are preserved`() {
        assertEquals(5000L, parse(FIXTURE).tags.single { it.name == "ahegao" }.count)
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
              {"t": "p", "w": 800, "h": 1200},
              {"t": "w", "w": 1920, "h": 1080}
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
          "num_pages": 3,
          "num_favorites": 1234
        }
        """.trimIndent()

        val FIXTURE_NO_SCANLATOR = """
        {
          "id": 1, "media_id": "1",
          "images": {"pages": [], "cover": {"t":"j"}, "thumbnail": {"t":"j"}},
          "scanlator": "", "num_pages": 0, "num_favorites": 0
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

        val FIXTURE_UNKNOWN_IMAGE_TYPE = """
        {
          "id": 1, "media_id": "1",
          "images": {
            "pages": [{"t": "z", "w": 1, "h": 1}],
            "cover": {"t":"j"}, "thumbnail": {"t":"j"}
          }
        }
        """.trimIndent()
    }
}
