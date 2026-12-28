package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载目标选择：重试只挑失败项，已存在的跳过。
 */
class ImportSelectionTest {

    private fun task(
        retryOnlyFailed: Boolean = false,
        failedPostIds: List<Long> = emptyList(),
    ) = ImportTask(
        id = "task",
        url = "https://danbooru.donmai.us/pools/1",
        scope = TreeScope.Single,
        retryOnlyFailed = retryOnlyFailed,
        failedPostIds = failedPostIds,
    )

    private fun posts(vararg ids: Long): List<DanbooruPostDto> =
        ids.map { DanbooruPostDto(id = it) }

    @Test
    fun `first run skips posts already on disk`() {
        val selection = selectDownloadTargets(
            task = task(),
            all = posts(1, 2, 3),
            hasLocal = { it.id == 2L },
        )

        assertEquals(listOf(1L, 3L), selection.targets.map { it.id })
        assertEquals(1, selection.skipped)
    }

    @Test
    fun `retry only selects failed posts`() {
        val selection = selectDownloadTargets(
            task = task(retryOnlyFailed = true, failedPostIds = listOf(2L)),
            all = posts(1, 2, 3),
            hasLocal = { false },
        )

        assertEquals(listOf(2L), selection.targets.map { it.id })
        assertEquals(0, selection.skipped)
    }

    @Test
    fun `retry skips a failed post that is already complete`() {
        val selection = selectDownloadTargets(
            task = task(retryOnlyFailed = true, failedPostIds = listOf(2L)),
            all = posts(1, 2, 3),
            hasLocal = { it.id == 2L },
        )

        assertTrue("已完整的失败项不该再下载", selection.targets.isEmpty())
        assertEquals(1, selection.skipped)
    }

    @Test
    fun `retry with an id no longer in the list selects nothing`() {
        val selection = selectDownloadTargets(
            task = task(retryOnlyFailed = true, failedPostIds = listOf(99L)),
            all = posts(1, 2, 3),
            hasLocal = { false },
        )

        assertTrue(selection.targets.isEmpty())
        assertEquals(0, selection.skipped)
    }

    @Test
    fun `full failure retries everything`() {
        val selection = selectDownloadTargets(
            task = task(retryOnlyFailed = true, failedPostIds = emptyList()),
            all = posts(1, 2),
            hasLocal = { false },
        )

        assertEquals(listOf(1L, 2L), selection.targets.map { it.id })
    }
}
