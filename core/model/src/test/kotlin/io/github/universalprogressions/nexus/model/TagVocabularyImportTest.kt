package io.github.universalprogressions.nexus.model

import io.github.universalprogressions.nexus.common.tag.DanbooruTag
import io.github.universalprogressions.nexus.common.tag.TagCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TagVocabularyImportTest {

    @Test
    fun `converts a csv row into a tag entity`() {
        val imported = TagVocabularyImport.from(
            DanbooruTag(
                name = "1girl",
                category = TagCategory.General,
                postCount = 8_570_570L,
                aliases = listOf("sole_female", "1girls"),
            ),
        )

        assertEquals("1girl", imported.tag.name)
        assertEquals(TagCategory.General, imported.tag.category)
        assertEquals(8_570_570L, imported.tag.postCount)
        assertEquals(listOf("sole_female", "1girls"), imported.aliases)
    }

    @Test
    fun `id is derived from the name, so reimport yields the same id`() {
        val a = TagVocabularyImport.from(DanbooruTag("1girl", TagCategory.General))
        val b = TagVocabularyImport.from(DanbooruTag("1girl", TagCategory.General))

        assertEquals(a.tag.id, b.tag.id)
        assertEquals(IdFactory.forTagName("1girl"), a.tag.id)
    }

    @Test
    fun `different tags get different ids`() {
        val a = TagVocabularyImport.from(DanbooruTag("1girl", TagCategory.General))
        val b = TagVocabularyImport.from(DanbooruTag("1boy", TagCategory.General))

        assertNotEquals(a.tag.id, b.tag.id)
    }

    @Test
    fun `name is normalized to lowercase with underscores`() {
        val imported = TagVocabularyImport.from(DanbooruTag("Blue  Eyes", TagCategory.General))

        assertEquals("blue_eyes", imported.tag.name)
    }

    @Test
    fun `alias that equals the normalized name is dropped`() {
        val imported = TagVocabularyImport.from(
            DanbooruTag("1girl", TagCategory.General, aliases = listOf("1Girl", "1girl")),
        )

        assertTrue(imported.aliases.isEmpty())
    }

    @Test
    fun `duplicate aliases are collapsed after normalization`() {
        val imported = TagVocabularyImport.from(
            DanbooruTag("x", TagCategory.General, aliases = listOf("a b", "A  B", "c")),
        )

        assertEquals(listOf("a b", "c"), imported.aliases)
    }

    @Test
    fun `punctuation-only aliases survive normalization`() {
        // 真实数据里有 ":}" 和 ":)" 这样的别名，不能被清成空串
        val imported = TagVocabularyImport.from(
            DanbooruTag("smile", TagCategory.General, aliases = listOf(":}", ":)", "smiling")),
        )

        assertTrue(":}" in imported.aliases)
        assertTrue(":)" in imported.aliases)
        assertTrue("smiling" in imported.aliases)
    }

    @Test
    fun `tag name containing quotes is preserved`() {
        val quote = "\""
        val raw = "don't_say_" + quote + "lazy" + quote

        val imported = TagVocabularyImport.from(DanbooruTag(raw, TagCategory.Copyright))

        // 引号不是分隔符，规范化只处理大小写与空白
        assertEquals(raw, imported.tag.name)
    }

    @Test
    fun `imported tags are not deprecated by default`() {
        val imported = TagVocabularyImport.from(DanbooruTag("x", TagCategory.Meta))

        assertTrue(!imported.tag.isDeprecated)
    }

    @Test
    fun `category is carried through unchanged`() {
        listOf(
            TagCategory.General,
            TagCategory.Artist,
            TagCategory.Copyright,
            TagCategory.Character,
            TagCategory.Meta,
            TagCategory.Unknown,
        ).forEach { category ->
            val imported = TagVocabularyImport.from(DanbooruTag("x", category))
            assertEquals(category, imported.tag.category)
        }
    }
}
