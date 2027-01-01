package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.download.TaskPayloads
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskKind
import io.github.universalprogressions.nexus.queue.TaskStatus

/**
 * 从统一队列里识别某个 Danbooru pool 的同步任务。
 *
 * 同步复用现有的 `DanbooruImport` 任务（URL 指向 pool），因此队列标题仍显示为
 * “Danbooru 导入”；这里按 pool id 匹配，不管用户从哪个入口/镜像入队。
 */
internal fun danbooruPoolIdOfSyncTask(task: DownloadTask): Long? {
    if (task.kind != TaskKind.DanbooruImport) return null
    val url = TaskPayloads.url(task) ?: return null
    return (DanbooruUrl.parseAny(url) as? DanbooruPoolRef)?.poolId
}

internal fun findLatestDanbooruPoolSyncTask(
    tasks: List<DownloadTask>,
    remotePoolId: Long,
): DownloadTask? = tasks
    .filter { danbooruPoolIdOfSyncTask(it) == remotePoolId }
    .maxByOrNull { it.updatedAt }

internal fun isActivePoolSyncTask(task: DownloadTask?): Boolean =
    task?.status == TaskStatus.Queued ||
        task?.status == TaskStatus.Running ||
        task?.status == TaskStatus.Paused

internal fun isTerminalPoolSyncTask(task: DownloadTask?): Boolean =
    task?.status == TaskStatus.Completed ||
        task?.status == TaskStatus.Failed ||
        task?.status == TaskStatus.Cancelled

/** Pool 详情页显示的一行同步状态。 */
internal fun describeDanbooruPoolSyncTask(task: DownloadTask): String = when (task.status) {
    TaskStatus.Queued -> "已加入下载队列，等待同步…"
    TaskStatus.Running -> when {
        task.progress.total <= 0 -> "正在核对远端画集…"
        else -> buildString {
            append("正在同步 ${task.progress.done}/${task.progress.total}")
            if (task.progress.succeeded > 0) append("，已下载 ${task.progress.succeeded} 张")
        }
    }
    TaskStatus.Paused -> "同步已暂停（可在下载队列继续）"
    TaskStatus.Completed -> when {
        task.progress.total <= 0 && task.progress.skipped > 0 ->
            "上次同步完成：${task.progress.skipped} 张已存在，无需下载"
        else -> buildString {
            append("上次同步完成：下载 ${task.progress.succeeded} 张")
            if (task.progress.skipped > 0) {
                append("，跳过 ${task.progress.skipped} 张（已存在）")
            }
        }
    }
    TaskStatus.Failed -> "上次同步失败：${task.error?.message ?: "未知错误"}"
    TaskStatus.Cancelled -> "上次同步已取消"
}
