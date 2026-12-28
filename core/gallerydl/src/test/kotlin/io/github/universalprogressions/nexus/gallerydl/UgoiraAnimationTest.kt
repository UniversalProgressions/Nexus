package io.github.universalprogressions.nexus.gallerydl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `animation.json` 的解析。
 *
 * 样例取自真实的 Danbooru ugoira zip（8 帧、1772×1772）：
 * 每帧延时不同，从 110ms 到 400ms 不等。
 */
class UgoiraAnimationTest {

    @Test
    fun `parses per-frame delays in milliseconds`() {
        val frames = UgoiraAnimation.parse(MANIFEST)!!

        assertEquals(3, frames.size)
        assertEquals(UgoiraFrame("000000.jpg", 400), frames[0])
        assertEquals(UgoiraFrame("000001.jpg", 250), frames[1])
        assertEquals(UgoiraFrame("000002.jpg", 110), frames[2])
    }

    @Test
    fun `ignores extra fields like md5`() {
        val frames = UgoiraAnimation.parse(MANIFEST)!!
        // md5 不参与播放，解析时直接忽略；有它也不能让整份 manifest 解析失败。
        assertEquals("000000.jpg", frames[0].file)
    }

    @Test
    fun `skips entries without a file name`() {
        val frames = UgoiraAnimation.parse(
            """
            {"frames": [
              {"file": "", "delay": 100},
              {"file": "000001.png", "delay": 50}
            ]}
            """.trimIndent(),
        )!!

        assertEquals(1, frames.size)
        assertEquals(UgoiraFrame("000001.png", 50), frames[0])
    }

    @Test
    fun `negative delay is clamped to zero`() {
        val frames = UgoiraAnimation.parse(
            """{"frames": [{"file": "000000.jpg", "delay": -5}]}""",
        )!!

        // 负延时没有意义；0 会被播放器换成默认值。
        assertEquals(0, frames[0].delayMillis)
    }

    @Test
    fun `missing frame list is null`() {
        assertNull(UgoiraAnimation.parse("""{"frames": []}"""))
        assertNull(UgoiraAnimation.parse("{}"))
    }

    @Test
    fun `malformed json is null`() {
        assertNull(UgoiraAnimation.parse(""))
        assertNull(UgoiraAnimation.parse("not json at all"))
        assertNull(UgoiraAnimation.parse("""{"frames": {"file": "x"}}"""))
    }

    private companion object {
        val MANIFEST = """
        {
          "frames": [
            { "file": "000000.jpg", "delay": 400, "md5": "2f4a1f0c9c1b8e5d3a7f6b2c1d0e9f8a" },
            { "file": "000001.jpg", "delay": 250, "md5": "9a8b7c6d5e4f3a2b1c0d9e8f7a6b5c4d" },
            { "file": "000002.jpg", "delay": 110, "md5": "0f1e2d3c4b5a69788796a5b4c3d2e1f0" }
          ]
        }
        """.trimIndent()
    }
}
