package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pool 搜索的标签输入与筛选摘要共用的纯字符串规则。 */
class PoolLibraryFilterTest {

    @Test
    fun `tag query splits on commas trims and drops blanks`() {
        assertEquals(
            listOf("tag_a", "tag_b", "tag_c"),
            poolTagFilters(" tag_a , tag_b,, tag_c , "),
        )
        assertEquals(emptyList<String>(), poolTagFilters(""))
        assertEquals(emptyList<String>(), poolTagFilters(" , , "))
    }

    @Test
    fun `removing a tag keeps the remaining order and drops the match`() {
        assertEquals("tag_a, tag_c", poolTagQueryAfterRemoving("tag_a, tag_b, tag_c", "tag_b"))
        assertEquals("", poolTagQueryAfterRemoving("tag_a, tag_a", "tag_a"))
        assertEquals("", poolTagQueryAfterRemoving("tag_a", "tag_a"))
        assertEquals("tag_a, tag_b", poolTagQueryAfterRemoving("tag_a, tag_b", "missing"))
    }
}
