package io.github.universalprogressions.nexus.download

import io.github.universalprogressions.nexus.gallerydl.TreeScope
import io.github.universalprogressions.nexus.queue.DownloadQueue
import io.github.universalprogressions.nexus.queue.TaskError
import io.github.universalprogressions.nexus.queue.TaskKind
import io.github.universalprogressions.nexus.queue.TaskProgress
import io.github.universalprogressions.nexus.queue.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueueUiTest {

    @Test
    fun `unified queue maps every source and computes waiting position`() {
        val running = TaskPayloads.pixivTask(
            "https://www.pixiv.net/artworks/115093123",
            now = 1L,
        ).copy(
            status = TaskStatus.Running,
            progress = TaskProgress(total = 107, done = 5, message = "正在下载 5/107 页"),
        )
        val queuedFirst = TaskPayloads.pixivTask(
            "https://www.pixiv.net/artworks/222",
            now = 2L,
        ).copy(status = TaskStatus.Queued)
        val queuedSecond = TaskPayloads.pixivTask(
            "https://www.pixiv.net/artworks/333",
            now = 3L,
        ).copy(status = TaskStatus.Queued)
        val failed = TaskPayloads.nhentaiDirectTask("https://nhentai.net/g/1", now = 4L).copy(
            status = TaskStatus.Failed,
            error = TaskError("boom"),
        )
        val completed = TaskPayloads.danbooruImportTask(
            "https://danbooru.donmai.us/posts/1",
            TreeScope.Single,
            now = 5L,
        ).copy(status = TaskStatus.Completed, progress = TaskProgress(total = 10, done = 10))
        val favorite = TaskPayloads.favoriteTask("fav-1", now = 6L).copy(status = TaskStatus.Paused)

        val ui = DownloadQueue(
            tasks = listOf(running, queuedFirst, queuedSecond, failed, completed, favorite),
        ).toUiState()

        assertEquals(1, ui.running.size)
        assertEquals(2, ui.queued.size)
        assertEquals(1, ui.pausedTasks.size)
        assertEquals(1, ui.failed.size)
        assertEquals(1, ui.completed.size)
        assertEquals(6, ui.tasks.size)
        assertEquals("Pixiv 作品 115093123", ui.running.single().title)
        assertEquals(
            listOf(1, 2),
            ui.queued.map { it.tasksAhead },
        )
        assertEquals("nhentai 下载", ui.failed.single().title)
        assertEquals("boom", ui.failed.single().error)
        assertEquals("Danbooru 导入", ui.completed.single().title)
        assertTrue(ui.completed.single().detail!!.contains("范围 Single"))
        assertEquals("收藏同步", ui.pausedTasks.single().title)
        assertTrue(ui.pausedTasks.single().detail!!.contains("fav-1"))
        assertEquals(5, ui.unfinishedCount)
    }

    @Test
    fun `queue paused flag is preserved in ui state`() {
        val ui = DownloadQueue(paused = true).toUiState()
        assertTrue(ui.paused)
        assertTrue(ui.tasks.isEmpty())
    }
}
