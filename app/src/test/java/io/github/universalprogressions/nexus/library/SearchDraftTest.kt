package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 搜索浮层的草稿状态（ADR-AND-035）。
 *
 * UI 何时调用 apply 不属于这一层的测试范围；这里固定的是“编辑草稿不会
 * 修改已应用条件/不会丢原标签”，以及 application 提交时读到的值。
 */
class SearchDraftTest {

    @Test
    fun `fromApplied keeps query and deduplicates tags without sharing the list`() {
        val source = mutableListOf("a", "a", "b")
        val draft = SearchDraft.fromApplied("  title  ", source)

        assertEquals("  title  ", draft.query)
        assertEquals(listOf("a", "b"), draft.tags)

        source += "c"
        assertEquals("draft must own its tag list", listOf("a", "b"), draft.tags)
    }

    @Test
    fun `editing query does not touch tags`() {
        val original = SearchDraft(query = "old", tags = listOf("a"))
        val edited = original.withQuery("new")

        assertEquals("new", edited.query)
        assertEquals(listOf("a"), edited.tags)
        assertEquals("immutable draft", "old", original.query)
    }

    @Test
    fun `adding tags is staged and ignores blanks and duplicates`() {
        val draft = SearchDraft()
            .addTag(" a ")
            .addTag("b")
            .addTag("b")
            .addTag("   ")

        assertEquals(listOf("a", "b"), draft.tags)
        assertEquals("", draft.query)
    }

    @Test
    fun `removing a tag leaves the others and the query intact`() {
        val draft = SearchDraft(query = "q", tags = listOf("a", "b", "c"))
            .removeTag("b")

        assertEquals("q", draft.query)
        assertEquals(listOf("a", "c"), draft.tags)
    }

    @Test
    fun `clear resets query and tags`() {
        val draft = SearchDraft(
            query = "q",
            tags = listOf("a"),
            sources = setOf("danbooru"),
        ).clear()

        assertEquals("", draft.query)
        assertEquals(emptyList<String>(), draft.tags)
        assertEquals(emptySet<String>(), draft.sources)
    }

    @Test
    fun `source selection survives applied snapshots and toggles independently`() {
        val draft = SearchDraft.fromApplied(
            "q",
            listOf("a"),
            setOf("danbooru", "nhentai"),
        )
        assertEquals(setOf("danbooru", "nhentai"), draft.sources)
        assertEquals(listOf("a"), draft.tags)

        val toggled = draft.toggleSource("nhentai").toggleSource("pixiv")

        assertEquals(setOf("danbooru", "pixiv"), toggled.sources)
        assertEquals("q", toggled.query)
        assertEquals(listOf("a"), toggled.tags)
        assertEquals("original draft is immutable", setOf("danbooru", "nhentai"), draft.sources)
    }

    @Test
    fun `apply submits a trimmed query and the staged tags`() {
        val draft = SearchDraft(query = "  1girl  ", tags = listOf("solo", "smile"))

        assertEquals("1girl", draft.submitQuery())
        assertEquals(listOf("solo", "smile"), draft.tags)
        // submitQuery 只读，不把 trim 写回草稿。
        assertEquals("  1girl  ", draft.query)
    }
}
