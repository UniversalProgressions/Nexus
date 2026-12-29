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

    @Test
    fun `direct download tasks carry url and their own staging key`() {
        val nhentai = TaskPayloads.nhentaiDirectTask(" https://nhentai.net/g/1 ", now = 2L)
        assertEquals(TaskKind.NhentaiDirect, nhentai.kind)
        assertEquals("nhentai:https://nhentai.net/g/1", nhentai.dedupeKey)
        assertEquals("https://nhentai.net/g/1", TaskPayloads.url(nhentai))
        assertEquals(nhentai.id, nhentai.stagingKey)

        val ehentai = TaskPayloads.ehentaiDirectTask("https://e-hentai.org/g/2/token/", now = 3L)
        assertEquals(TaskKind.EhentaiDirect, ehentai.kind)
        assertEquals("e-hentai:https://e-hentai.org/g/2/token/", ehentai.dedupeKey)
        assertEquals(ehentai.id, ehentai.stagingKey)
    }
}
