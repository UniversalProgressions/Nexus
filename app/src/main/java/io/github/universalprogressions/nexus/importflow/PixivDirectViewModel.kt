package io.github.universalprogressions.nexus.importflow

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.download.DownloadQueueBus
import io.github.universalprogressions.nexus.download.DownloadQueueService
import io.github.universalprogressions.nexus.download.TaskPayloads
import io.github.universalprogressions.nexus.permission.StoragePermission
import io.github.universalprogressions.nexus.pixiv.PixivUrl
import io.github.universalprogressions.nexus.queue.TaskKind
import io.github.universalprogressions.nexus.queue.TaskProgress
import io.github.universalprogressions.nexus.queue.TaskStatus
import io.github.universalprogressions.nexus.queue.DownloadQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PixivTaskSummary(
    val id: String,
    val status: TaskStatus,
    val progress: TaskProgress,
    val error: String?,
)

data class PixivDirectUiState(
    val urlInput: String = "",
    val existing: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val task: PixivTaskSummary? = null,
    /** 全局正在运行的任务（可能不是当前作品）；用来解释通知栏看到的进度。 */
    val running: PixivRunningSummary? = null,
    /** 当前作品任务排队时，前面还有多少个正在运行/排队的任务。 */
    val tasksAhead: Int = 0,
)

data class PixivRunningSummary(
    val id: String,
    val kind: TaskKind,
    val progress: TaskProgress,
)

/**
 * Pixiv 单作品入队入口。
 *
 * 真正的 metadata、original 下载、入库和更新都在统一队列执行器里；这里只负责
 * 规范化输入、判断本地是否已有此作品，以及提交“下载/检查更新”任务。
 */
class PixivDirectViewModel(private val context: Context) : ViewModel() {

    private val _state = MutableStateFlow(PixivDirectUiState())
    val state: StateFlow<PixivDirectUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            DownloadQueueBus.queue.collect(::syncQueue)
        }
    }

    /** 队列或当前 URL 变化时同步；任务状态不依赖下一次进度广播才更新。 */
    private fun syncQueue(queue: DownloadQueue) {
        val canonical = pixivRef(_state.value.urlInput)?.canonicalUrl
        val matching = queue.tasks
            .filter { it.kind == TaskKind.PixivIllust && TaskPayloads.url(it) == canonical }
            .maxByOrNull { it.updatedAt }
        val running = queue.tasks.firstOrNull { it.status == TaskStatus.Running }
        val ahead = if (matching?.status == TaskStatus.Queued) {
            val index = queue.tasks.indexOfFirst { it.id == matching.id }
            queue.tasks.take(index.coerceAtLeast(0))
                .count { it.status == TaskStatus.Running || it.status == TaskStatus.Queued }
        } else {
            0
        }
        _state.update {
            it.copy(
                task = matching?.let { task ->
                    PixivTaskSummary(
                        id = task.id,
                        status = task.status,
                        progress = task.progress,
                        error = task.error?.message,
                    )
                },
                running = running?.let { task ->
                    PixivRunningSummary(
                        id = task.id,
                        kind = task.kind,
                        progress = task.progress,
                    )
                },
                tasksAhead = ahead,
            )
        }
    }

    fun presetUrl(url: String) {
        if (url.isNotBlank()) onUrlChanged(url)
    }

    fun onUrlChanged(text: String) {
        val ref = pixivRef(text)
        val existing = ref != null && runCatching {
            AppGraph.database(context).works.findSource(
                "pixiv",
                "illust",
                ref.illustId.toString(),
            )
        }.getOrNull() != null
        _state.update {
            it.copy(
                urlInput = text,
                existing = existing,
                error = null,
                message = null,
            )
        }
        syncQueue(DownloadQueueBus.queue.value)
    }

    /** forceFullCheck=true 时跳过锚点，重新下载当前全部页并按 SHA-256 核对。 */
    fun enqueue(forceFullCheck: Boolean = false) {
        val ref = pixivRef(_state.value.urlInput)
        if (ref == null) {
            _state.update { it.copy(error = "这不是受支持的 Pixiv 作品链接，需要形如 /artworks/{id}。") }
            return
        }
        if (!StoragePermission.isGranted()) {
            _state.update { it.copy(error = "需要「所有文件访问」权限才能把下载写入 Nexus 库。") }
            return
        }
        val currentQueue = DownloadQueueBus.queue.value
        val duplicate = currentQueue.tasks.firstOrNull {
            it.kind == TaskKind.PixivIllust &&
                TaskPayloads.url(it) == ref.canonicalUrl &&
                it.status.isUnfinished
        }
        if (duplicate != null) {
            syncQueue(currentQueue)
            _state.update {
                it.copy(
                    error = if (duplicate.status == TaskStatus.Failed) {
                        "这个作品已有失败任务，请点下面的“重试”，不要重复加入队列。"
                    } else {
                        "这个作品已经在队列中，不会重复添加。"
                    },
                )
            }
            return
        }
        DownloadQueueService.enqueuePixiv(
            context.applicationContext,
            ref.canonicalUrl,
            forceFullCheck = forceFullCheck,
        )
        val activeBefore = DownloadQueueBus.queue.value.tasks.count {
            it.status == TaskStatus.Running ||
                it.status == TaskStatus.Queued ||
                it.status == TaskStatus.Paused
        }
        _state.update {
            it.copy(
                urlInput = ref.canonicalUrl,
                existing = runCatching {
                    AppGraph.database(context).works.findSource(
                        "pixiv",
                        "illust",
                        ref.illustId.toString(),
                    )
                }.getOrNull() != null,
                error = null,
                message = if (forceFullCheck) {
                    if (activeBefore > 0) {
                        "已加入下载队列：将强制核对全部页面；前面还有 $activeBefore 个任务，完成后开始。"
                    } else {
                        "已加入下载队列：将强制核对全部页面。"
                    }
                } else if (it.existing) {
                    if (activeBefore > 0) {
                        "已加入下载队列：将按锚点检查更新，只追加新图片；前面还有 $activeBefore 个任务。"
                    } else {
                        "已加入下载队列：将按锚点检查更新，只追加新图片。"
                    }
                } else if (activeBefore > 0) {
                    "已加入下载队列，前面还有 $activeBefore 个任务，完成后会自动开始。"
                } else {
                    "已加入下载队列，可在通知栏查看进度。"
                },
            )
        }
        syncQueue(DownloadQueueBus.queue.value)
    }

    fun pause() { _state.value.task?.id?.let { DownloadQueueService.pauseTask(context, it) } }

    fun resume() { _state.value.task?.id?.let { DownloadQueueService.resumeTask(context, it) } }

    fun cancel() { _state.value.task?.id?.let { DownloadQueueService.cancelTask(context, it) } }

    fun retry() { _state.value.task?.id?.let { DownloadQueueService.retryTask(context, it) } }

    fun remove() { _state.value.task?.id?.let { DownloadQueueService.removeTask(context, it) } }

    private fun pixivRef(input: String) = PixivUrl.parse(input.trim().takeIf { it.isNotEmpty() } ?: "")
}
