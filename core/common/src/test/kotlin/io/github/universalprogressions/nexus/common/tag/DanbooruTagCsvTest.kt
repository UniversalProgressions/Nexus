package io.github.universalprogressions.nexus.common.tag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

/**
 * 用 `Q` 表示一个双引号，避免 Kotlin 三重引号与 CSV 自带的引号打架。
 */
private const val Q = "\""

class DanbooruTagCsvTest {

    private fun reader(text: String): BufferedReader = BufferedReader(StringReader(text))

    private fun parseAll(text: String): List<DanbooruTag> =
        DanbooruTagCsv().parse(reader(text)).toList()

    // ---------------------------------------------------------------- 基本格式

    @Test
    fun `parses row with aliases`() {
        val tag = parseAll("1girl,0,8570570,${Q}sole_female,1girls$Q").single()

        assertEquals("1girl", tag.name)
        assertEquals(TagCategory.General, tag.category)
        assertEquals(8_570_570L, tag.postCount)
        assertEquals(listOf("sole_female", "1girls"), tag.aliases)
    }

    @Test
    fun `parses row without alias`() {
        val tag = parseAll("widescreen,5,1234,").single()

        assertEquals("widescreen", tag.name)
        assertEquals(TagCategory.Meta, tag.category)
        assertEquals(1234L, tag.postCount)
        assertTrue(tag.aliases.isEmpty())
    }

    @Test
    fun `parses row with no trailing column at all`() {
        val tag = parseAll("solo,0,100").single()

        assertEquals("solo", tag.name)
        assertTrue(tag.aliases.isEmpty())
    }

    @Test
    fun `blank lines are ignored`() {
        val tags = parseAll("a,0,1,\n\n\nb,0,2,\n")

        assertEquals(listOf("a", "b"), tags.map { it.name })
    }

    // ---------------------------------------------------------------- 分类

    @Test
    fun `maps every documented category code`() {
        val text = """
            a,0,1,
            b,1,1,
            c,3,1,
            d,4,1,
            e,5,1,
        """.trimIndent()

        assertEquals(
            listOf(
                TagCategory.General,
                TagCategory.Artist,
                TagCategory.Copyright,
                TagCategory.Character,
                TagCategory.Meta,
            ),
            parseAll(text).map { it.category },
        )
    }

    @Test
    fun `unknown category code is preserved rather than dropped`() {
        // 2 是早已废弃的 style 分类；未来也可能出现新的未知码
        val tag = parseAll("weird,2,5,").single()

        assertEquals(TagCategory.Unknown, tag.category)
    }

    // ---------------------------------------------------------------- 别名清洗

    @Test
    fun `alias equal to the tag name is filtered out`() {
        val tag = parseAll("solo,0,10,${Q}solo,female_solo$Q").single()

        assertEquals(listOf("female_solo"), tag.aliases)
    }

    @Test
    fun `duplicate aliases are collapsed`() {
        val tag = parseAll("x,0,1,${Q}a,a,b$Q").single()

        assertEquals(listOf("a", "b"), tag.aliases)
    }

    @Test
    fun `aliases containing spaces are kept verbatim`() {
        val tag = parseAll("x,0,1,${Q}two words,three words$Q").single()

        assertEquals(listOf("two words", "three words"), tag.aliases)
    }

    @Test
    fun `unterminated quote does not lose the row`() {
        val tag = parseAll("x,0,1,${Q}a,b").single()

        assertEquals(listOf("a", "b"), tag.aliases)
    }

    // ---------------------------------------------------------------- 坏行

    @Test
    fun `malformed rows are skipped and reported`() {
        val skipped = mutableListOf<Int>()
        val parser = DanbooruTagCsv { line, _, _ -> skipped += line }

        val tags = parser.parse(reader("good,0,1,\nbroken\nalso_bad\nlast,1,2,\n")).toList()

        assertEquals(listOf("good", "last"), tags.map { it.name })
        assertEquals(listOf(2, 3), skipped)
    }

    @Test
    fun `non numeric category is rejected`() {
        assertNull(DanbooruTagCsv().parseLine("name,abc,1,"))
    }

    @Test
    fun `empty name is rejected`() {
        assertNull(DanbooruTagCsv().parseLine(",0,1,"))
    }

    @Test
    fun `missing post count defaults to zero`() {
        assertEquals(0L, DanbooruTagCsv().parseLine("name,0,,")?.postCount)
    }

    // ---------------------------------------------------------------- 引号转义
    //
    // 真实数据里 tag 名本身可能含双引号，整行按 RFC 4180 用 "" 转义。
    // 早期实现假设「引号只出现在第 4 列」，结果 12.7 万行里漏了 15 行。

    @Test
    fun `quoted tag name with escaped inner quotes`() {
        // "don't_say_""lazy""",3,1104,don't_say_lazy
        val line = "${Q}don't_say_${Q}${Q}lazy${Q}${Q}${Q},3,1104,don't_say_lazy"
        val tag = parseAll(line).single()

        assertEquals("don't_say_${Q}lazy$Q", tag.name)
        assertEquals(TagCategory.Copyright, tag.category)
        assertEquals(1104L, tag.postCount)
        assertEquals(listOf("don't_say_lazy"), tag.aliases)
    }

    @Test
    fun `quoted tag name with empty alias column`() {
        val line = "${Q}'tis_time_for_${Q}${Q}torture${Q}${Q}_princess$Q,3,268,"
        val tag = parseAll(line).single()

        val expected = "'tis_time_for_" + Q + "torture" + Q + "_princess"
        assertEquals(expected, tag.name)
        assertTrue(tag.aliases.isEmpty())
    }

    @Test
    fun `quoted tag name containing a comma`() {
        val tag = parseAll("${Q}a, b$Q,0,5,alias").single()

        assertEquals("a, b", tag.name)
        assertEquals(listOf("alias"), tag.aliases)
    }

    @Test
    fun `quoted numeric field is still parsed`() {
        val tag = parseAll("${Q}x$Q,0,${Q}42$Q,").single()

        assertEquals(42L, tag.postCount)
    }
}
