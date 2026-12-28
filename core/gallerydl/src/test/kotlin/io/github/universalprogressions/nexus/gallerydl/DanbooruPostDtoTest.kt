package io.github.universalprogressions.nexus.gallerydl

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DanbooruPostDtoTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `parses fixture and splits tags by category`() {
        val dto = json.decodeFromString<DanbooruPostDto>(FIXTURE)

        assertEquals(1234567L, dto.id)
        assertEquals("s", dto.rating)
        assertEquals("png", dto.fileExt)
        assertEquals("aabbcc", dto.md5)

        val tags = dto.tags()
        assertEquals(6, tags.size)
        assertEquals(SourceTag("1girl", "general"), tags[0])
        assertEquals(SourceTag("solo", "general"), tags[1])
        assertEquals(SourceTag("some_artist", "artist"), tags[2])
        assertEquals(SourceTag("original", "copyright"), tags[3])
        assertEquals(SourceTag("hatsune_miku", "character"), tags[4])
        assertEquals(SourceTag("highres", "meta"), tags[5])
    }

    @Test
    fun `ignores unknown fields`() {
        val dto = json.decodeFromString<DanbooruPostDto>(FIXTURE)
        assertEquals(1234567L, dto.id) // 不会因为额外字段炸掉
    }

    @Test
    fun `downloads file_url and keeps cdn basename`() {
        val dto = json.decodeFromString<DanbooruPostDto>(FIXTURE)
        assertEquals("https://cdn.donmai.us/original/aa/bb/aabbcc.png", dto.downloadUrl())
        assertEquals("aabbcc.png", dto.fileName())
    }

    @Test
    fun `resolves relative file_url`() {
        val dto = json.decodeFromString<DanbooruPostDto>(
            """
            {"id": 1, "file_url": "/data/original/dd.png", "file_ext": "png"}
            """.trimIndent(),
        )
        // 相对路径原样返回；解析成绝对地址是下载层的责任（见 DanbooruDownloads TODO）
        assertEquals("/data/original/dd.png", dto.downloadUrl())
        assertEquals("dd.png", dto.fileName())
    }

    @Test
    fun `ugoira downloads the original zip`() {
        val dto = json.decodeFromString<DanbooruPostDto>(FIXTURE_UGOIRA)
        // 原 zip 里有逐帧图片 + animation.json；sample webm 只有 850px 且丢了帧延时。
        assertEquals("https://cdn.donmai.us/original/11/22/1122.zip", dto.downloadUrl())
        assertEquals("1122.zip", dto.fileName())
    }

    @Test
    fun `restricted post has no downloadable file`() {
        val dto = json.decodeFromString<DanbooruPostDto>(
            """{"id": 3, "rating": "e", "file_ext": ""}""",
        )
        assertNull(dto.downloadUrl())
        assertNull(dto.fileName())
    }

    private companion object {
        val FIXTURE = """
        {
          "id": 1234567,
          "rating": "s",
          "source": "https://example.com/art",
          "created_at": "2026-01-02T03:04:05.123-05:00",
          "md5": "aabbcc",
          "file_url": "https://cdn.donmai.us/original/aa/bb/aabbcc.png",
          "large_file_url": "https://cdn.donmai.us/large/aa/bb/aabbcc.png",
          "file_ext": "png",
          "file_size": 12345,
          "tag_string": "1girl solo some_artist original hatsune_miku highres",
          "tag_string_general": "1girl solo",
          "tag_string_artist": "some_artist",
          "tag_string_copyright": "original",
          "tag_string_character": "hatsune_miku",
          "tag_string_meta": "highres",
          "unrelated_field_we_do_not_care_about": {"nested": [1, 2, 3]}
        }
        """.trimIndent()

        val FIXTURE_UGOIRA = """
        {
          "id": 7654321,
          "file_url": "https://cdn.donmai.us/original/11/22/1122.zip",
          "large_file_url": "https://cdn.donmai.us/large/11/22/1122.webm",
          "file_ext": "zip"
        }
        """.trimIndent()
    }
}
