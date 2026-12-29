package io.github.universalprogressions.nexus.queue

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadQueueStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newStore() = DownloadQueueStore(File(tmp.root, "download-queue.json"))

    @Test
    fun `queue round trips payload staging and restart normalization`() {
        val store = newStore()
        val task = DownloadTask.create(
            kind = TaskKind.DanbooruImport,
            dedupeKey = "danbooru:pool:123",
            payload = buildJsonObject { put("url", "https://danbooru.donmai.us/pools/123") },
            stagingKey = "stage-1",
            now = 10L,
            id = "task-1",
        )
        val queue = DownloadQueue()
            .enqueue(task)
            .markRunning(task.id, 11L)
            .updateProgress(task.id, TaskProgress(total = 5, done = 2), 12L)

        store.save(queue)
        val loaded = store.load()

        assertEquals(1, loaded.tasks.size)
        val loadedTask = loaded.tasks.single()
        assertEquals(TaskStatus.Queued, loadedTask.status)
        assertEquals(TaskProgress(), loadedTask.progress)
        assertEquals("stage-1", loadedTask.stagingKey)
        assertEquals("123", loadedTask.payload["url"]?.jsonPrimitive?.content?.substringAfterLast('/'))
        assertFalse(File(tmp.root, "download-queue.json.tmp").exists())
    }

    @Test
    fun `paused task and queue pause survive load`() {
        val store = newStore()
        val task = DownloadTask.create(
            kind = TaskKind.NhentaiDirect,
            dedupeKey = "nhentai:1",
            now = 1L,
            id = "task-1",
        )
        store.save(DownloadQueue().enqueue(task).pause(task.id, 2L).setPaused(true))
        val loaded = store.load()
        assertTrue(loaded.paused)
        assertEquals(TaskStatus.Paused, loaded.tasks.single().status)
    }

    @Test
    fun `missing file is empty and corrupt file is not replaced`() {
        val store = newStore()
        assertEquals(0, store.load().tasks.size)

        val file = File(tmp.root, "download-queue.json")
        file.writeText("{not json")
        var failed = false
        try {
            store.load()
        } catch (_: QueueStoreException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals("{not json", file.readText())
    }

    @Test
    fun `unknown queue schema is rejected`() {
        val file = File(tmp.root, "download-queue.json")
        file.writeText("""{"schema":99,"paused":false,"tasks":[]}""")
        var failed = false
        try {
            DownloadQueueStore(file).load()
        } catch (_: QueueStoreException) {
            failed = true
        }
        assertTrue(failed)
    }
}
