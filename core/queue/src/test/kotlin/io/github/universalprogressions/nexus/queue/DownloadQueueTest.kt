package io.github.universalprogressions.nexus.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueueTest {

    private fun task(
        dedupeKey: String = "fav:1",
        kind: TaskKind = TaskKind.FavoriteSync,
        now: Long = 1L,
    ) = DownloadTask.create(
        kind = kind,
        dedupeKey = dedupeKey,
        stagingKey = "stage-$dedupeKey",
        now = now,
    )

    @Test
    fun `only one unfinished task per dedupe key and one runnable task`() {
        val first = task()
        val duplicate = task(now = 2L)
        var queue = DownloadQueue().enqueue(first).enqueue(duplicate)
        assertEquals(listOf(first.id), queue.tasks.map { it.id })
        assertEquals(first.id, queue.nextRunnable()?.id)

        val second = task(dedupeKey = "fav:2", now = 3L)
        queue = queue.enqueue(second)
        assertEquals(first.id, queue.nextRunnable()?.id)
    }

    @Test
    fun `pause resume fail retry and cancel preserve staging`() {
        val t = task()
        var queue = DownloadQueue().enqueue(t).markRunning(t.id, 2L)
        assertEquals(1, queue.tasks.single().attempts)

        queue = queue.pause(t.id, 3L)
        assertEquals(TaskStatus.Paused, queue.tasks.single().status)
        assertNull(queue.nextRunnable())
        assertEquals(t.stagingKey, queue.tasks.single().stagingKey)

        queue = queue.resume(t.id, 4L).markRunning(t.id, 5L)
        assertEquals(2, queue.tasks.single().attempts)
        queue = queue.fail(t.id, TaskError("network"), 6L)
        assertEquals(TaskStatus.Failed, queue.tasks.single().status)
        assertEquals(t.stagingKey, queue.tasks.single().stagingKey)
        assertNull(queue.nextRunnable())

        queue = queue.retry(t.id, 7L)
        assertEquals(TaskStatus.Queued, queue.tasks.single().status)
        assertEquals(t.stagingKey, queue.tasks.single().stagingKey)
        assertEquals(TaskProgress(), queue.tasks.single().progress)

        queue = queue.cancel(t.id, 8L)
        assertEquals(TaskStatus.Cancelled, queue.tasks.single().status)
        assertNull(queue.nextRunnable())
    }

    @Test
    fun `completed and cancelled tasks can be removed while running tasks cannot`() {
        val t = task()
        val queued = DownloadQueue().enqueue(t)
        assertEquals(0, queued.remove(t.id).tasks.size)

        val againQueued = DownloadQueue().enqueue(t)
        val running = againQueued.markRunning(t.id, 2L)
        assertEquals(1, running.remove(t.id).tasks.size)
        val completed = running.complete(t.id, 3L)
        assertTrue(completed.remove(t.id).tasks.isEmpty())
        // 完成后同一来源对象可以再次入队（例如用户删除 Work 后重新下载）。
        val again = task(dedupeKey = "fav:1", now = 4L)
        val readded = completed.enqueue(again)
        assertEquals(2, readded.tasks.size)
        assertEquals(again.id, readded.nextRunnable()?.id)
    }

    @Test
    fun `queue pause blocks new work but does not cancel paused tasks`() {
        val t = task()
        var queue = DownloadQueue().enqueue(t).setPaused(true)
        assertNull(queue.nextRunnable())
        queue = queue.setPaused(false)
        assertEquals(t.id, queue.nextRunnable()?.id)
    }

    @Test
    fun `cancelled tasks can be retried`() {
        val t = task()
        var queue = DownloadQueue().enqueue(t).cancel(t.id, 2L)
        assertEquals(TaskStatus.Cancelled, queue.tasks.single().status)
        queue = queue.retry(t.id, 3L)
        assertEquals(TaskStatus.Queued, queue.tasks.single().status)
        assertEquals(t.id, queue.nextRunnable()?.id)
    }

    @Test
    fun `restart normalizes running task and keeps failures and pauses`() {
        val running = task("fav:running")
        val paused = task("fav:paused", now = 2L)
        val failed = task("fav:failed", now = 3L)
        var queue = DownloadQueue()
            .enqueue(running)
            .enqueue(paused)
            .enqueue(failed)
            .markRunning(running.id, 4L)
            .pause(paused.id, 4L)
            .markRunning(failed.id, 4L)
            .fail(failed.id, TaskError("boom"), 5L)
            .updateProgress(running.id, TaskProgress(total = 10, done = 3), 6L)

        queue = queue.normalizeAfterRestart()
        assertEquals(TaskStatus.Queued, queue.tasks.first { it.id == running.id }.status)
        assertEquals(TaskProgress(), queue.tasks.first { it.id == running.id }.progress)
        assertEquals(TaskStatus.Paused, queue.tasks.first { it.id == paused.id }.status)
        assertEquals(TaskStatus.Failed, queue.tasks.first { it.id == failed.id }.status)
        assertEquals("boom", queue.tasks.first { it.id == failed.id }.error?.message)
        assertEquals(running.stagingKey, queue.tasks.first { it.id == running.id }.stagingKey)
    }
}
