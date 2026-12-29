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
            DownloadQueueBus.queue.collect { queue ->
                val canonical = pixivRef(_state.value.urlInput)?.canonicalUrl
                val matching = queue.tasks
                    .filter { it.kind == TaskKind.PixivIllust && TaskPayloads.url(it) == canonical }
                    .maxByOrNull { it.updatedAt }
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
                    )
                }
            }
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
        DownloadQueueService.enqueuePixiv(
            context.applicationContext,
            ref.canonicalUrl,
            forceFullCheck = forceFullCheck,
        )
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
                    "已加入下载队列：将强制核对全部页面。"
                } else if (it.existing) {
                    "已加入下载队列：将按锚点检查更新，只追加新图片。"
                } else {
                    "已加入下载队列，可在通知栏查看进度。"
                },
            )
        }
    }

    fun pause() { _state.value.task?.id?.let { DownloadQueueService.pauseTask(context, it) } }

    fun resume() { _state.value.task?.id?.let { DownloadQueueService.resumeTask(context, it) } }

    fun cancel() { _state.value.task?.id?.let { DownloadQueueService.cancelTask(context, it) } }

    fun retry() { _state.value.task?.id?.let { DownloadQueueService.retryTask(context, it) } }

    fun remove() { _state.value.task?.id?.let { DownloadQueueService.removeTask(context, it) } }

    private fun pixivRef(input: String) = PixivUrl.parse(input.trim().takeIf { it.isNotEmpty() } ?: "")
}
