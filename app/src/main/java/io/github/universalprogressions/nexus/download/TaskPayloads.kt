package io.github.universalprogressions.nexus.download

import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskKind
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/** 统一队列 payload 的稳定键；来源执行器只读自己负责的字段。 */
object TaskPayloads {

    private const val FAVORITE_ID = "favorite_id"
    private const val URL = "url"

    fun favoriteTask(
        favoriteId: String,
        now: Long = System.currentTimeMillis(),
    ): DownloadTask = DownloadTask.create(
        kind = TaskKind.FavoriteSync,
        dedupeKey = "favorite:$favoriteId",
        payload = buildJsonObject { put(FAVORITE_ID, favoriteId) },
        now = now,
    )

    fun favoriteId(task: DownloadTask): String? =
        task.payload[FAVORITE_ID]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }

    fun nhentaiDirectTask(
        url: String,
        now: Long = System.currentTimeMillis(),
    ): DownloadTask = directTask(TaskKind.NhentaiDirect, "nhentai", url, now)

    fun ehentaiDirectTask(
        url: String,
        now: Long = System.currentTimeMillis(),
    ): DownloadTask = directTask(TaskKind.EhentaiDirect, "e-hentai", url, now)

    fun url(task: DownloadTask): String? =
        task.payload[URL]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }

    fun stagingKeyFor(task: DownloadTask): String = task.stagingKey ?: task.id

    private fun directTask(
        kind: TaskKind,
        prefix: String,
        rawUrl: String,
        now: Long,
    ): DownloadTask {
        val url = rawUrl.trim()
        val id = UUID.randomUUID().toString()
        return DownloadTask.create(
            kind = kind,
            dedupeKey = "$prefix:$url",
            payload = buildJsonObject { put(URL, url) },
            stagingKey = id,
            now = now,
            id = id,
        )
    }
}
