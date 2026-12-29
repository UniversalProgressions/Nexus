package io.github.universalprogressions.nexus.download

import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskKind
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** 统一队列 payload 的稳定键；来源执行器只读自己负责的字段。 */
object TaskPayloads {

    private const val FAVORITE_ID = "favorite_id"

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
}
