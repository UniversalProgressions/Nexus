package io.github.universalprogressions.nexus.library

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 搜索浮层的 UI 接线（ADR-AND-035）。
 *
 * 纯规则由 `SearchDraftTest` 覆盖；这里只验证用户操作确实把
 * 「草稿 → 应用 / 取消」接到回调上，且加标签不会提前提交。
 */
@RunWith(AndroidJUnit4::class)
class SearchOverlayTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `adding a tag stays a draft until cancel`() {
        var applied: Triple<String, List<String>, Set<String>>? = null
        var dismissed = 0
        compose.setContent {
            SearchOverlay(
                initialQuery = "",
                initialTagFilters = emptyList(),
                initialSourceFilters = emptySet(),
                sourceOptions = emptyList(),
                onApply = { query, tags, sources -> applied = Triple(query, tags, sources) },
                onDismiss = { dismissed++ },
                suggestTags = { prefix ->
                    listOf("1girl", "solo").filter { it.startsWith(prefix) }
                },
            )
        }

        compose.onNodeWithTag("search-tag-input").performTextInput("1")
        awaitSuggestion("1girl")
        compose.onNodeWithTag("search-suggestion-1girl").performClick()

        compose.onNodeWithTag("search-chip-1girl").assertExists()
        assertNull("adding a draft tag must not apply the filter", applied)

        compose.onNodeWithTag("search-cancel").performClick()
        assertNull(applied)
        assertEquals(1, dismissed)
    }

    @Test
    fun `apply submits the trimmed title and all staged tags`() {
        var applied: Triple<String, List<String>, Set<String>>? = null
        var dismissed = 0
        compose.setContent {
            SearchOverlay(
                initialQuery = "",
                initialTagFilters = emptyList(),
                initialSourceFilters = emptySet(),
                sourceOptions = emptyList(),
                onApply = { query, tags, sources -> applied = Triple(query, tags, sources) },
                onDismiss = { dismissed++ },
                suggestTags = { prefix ->
                    listOf("1girl", "solo").filter { it.startsWith(prefix) }
                },
            )
        }

        compose.onNodeWithTag("search-title").performTextInput("  title  ")
        compose.onNodeWithTag("search-tag-input").performTextInput("1")
        awaitSuggestion("1girl")
        compose.onNodeWithTag("search-suggestion-1girl").performClick()
        compose.onNodeWithTag("search-tag-input").performTextInput("s")
        awaitSuggestion("solo")
        compose.onNodeWithTag("search-suggestion-solo").performClick()

        compose.onNodeWithTag("search-chip-1girl").assertExists()
        compose.onNodeWithTag("search-chip-solo").assertExists()
        assertNull(applied)

        compose.onNodeWithTag("search-apply").performClick()

        assertEquals("title", applied?.first)
        assertEquals(listOf("1girl", "solo"), applied?.second)
        assertEquals(emptySet<String>(), applied?.third)
        assertEquals(1, dismissed)
    }

    @Test
    fun `source chips are staged and applied as a multi-select OR`() {
        var applied: Triple<String, List<String>, Set<String>>? = null
        compose.setContent {
            SearchOverlay(
                initialQuery = "",
                initialTagFilters = emptyList(),
                initialSourceFilters = emptySet(),
                sourceOptions = listOf(
                    LibrarySourceOption("danbooru", "Danbooru", 3),
                    LibrarySourceOption("nhentai", "nhentai", 2),
                ),
                onApply = { query, tags, sources -> applied = Triple(query, tags, sources) },
                onDismiss = {},
                suggestTags = { emptyList() },
            )
        }

        compose.onNodeWithTag("search-source-nhentai").performClick()
        assertNull("selecting a source must stay a draft", applied)
        compose.onNodeWithTag("search-source-danbooru").performClick()
        compose.onNodeWithTag("search-source-nhentai").performClick()
        compose.onNodeWithTag("search-apply").performClick()

        assertEquals("", applied?.first)
        assertEquals(emptyList<String>(), applied?.second)
        assertEquals(setOf("danbooru"), applied?.third)
    }

    private fun awaitSuggestion(name: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("search-suggestion-$name")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }
}
