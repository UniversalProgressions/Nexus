package io.github.universalprogressions.nexus.download

import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskPayloadsTest {

    @Test
    fun `favorite task carries stable dedupe key and payload`() {
        val task = TaskPayloads.favoriteTask("abc", now = 5L)
        assertEquals(TaskKind.FavoriteSync, task.kind)
        assertEquals("favorite:abc", task.dedupeKey)
        assertEquals("abc", TaskPayloads.favoriteId(task))
        assertEquals(5L, task.createdAt)
    }

    @Test
    fun `missing favorite payload is rejected by executor`() {
        val task = DownloadTask.create(
            kind = TaskKind.FavoriteSync,
            dedupeKey = "favorite:bad",
            now = 1L,
        )
        assertNull(TaskPayloads.favoriteId(task))
    }
}
