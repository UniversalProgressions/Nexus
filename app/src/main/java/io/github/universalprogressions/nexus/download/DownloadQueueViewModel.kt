package io.github.universalprogressions.nexus.download

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.pixiv.PixivUrl
import io.github.universalprogressions.nexus.queue.DownloadQueue
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskKind
import io.github.universalprogressions.nexus.queue.TaskProgress
import io.github.universalprogressions.nexus.queue.TaskStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 统一队列里一条任务的展示模型。 */
data class DownloadQueueTaskUi(
    val id: String,
    val kind: TaskKind,
    val title: String,
    val detail: String?,
    val status: TaskStatus,
    val progress: TaskProgress,
    val error: String?,
    /** 仅 Queued：在它之前还有多少个 Running/Queued 任务。 */
    val tasksAhead: Int,
)

data class DownloadQueueUiState(
    val paused: Boolean = false,
    val tasks: List<DownloadQueueTaskUi> = emptyList(),
) {
    val running: List<DownloadQueueTaskUi>
        get() = tasks.filter { it.status == TaskStatus.Running }
    val queued: List<DownloadQueueTaskUi>
        get() = tasks.filter { it.status == TaskStatus.Queued }
    val pausedTasks: List<DownloadQueueTaskUi>
        get() = tasks.filter { it.status == TaskStatus.Paused }
    val failed: List<DownloadQueueTaskUi>
        get() = tasks.filter { it.status == TaskStatus.Failed || it.status == TaskStatus.Cancelled }
    val completed: List<DownloadQueueTaskUi>
        get() = tasks.filter { it.status == TaskStatus.Completed }
    val activeCount: Int
        get() = running.size + queued.size + pausedTasks.size
    val unfinishedCount: Int
        get() = activeCount + failed.size
}

/** 把纯队列状态映射为 UI 模型；不依赖 Android / 数据库，可在 JVM 单测覆盖。 */
internal fun DownloadQueue.toUiState(): DownloadQueueUiState {
    val items = tasks.mapIndexed { index, task ->
        DownloadQueueTaskUi(
            id = task.id,
            kind = task.kind,
            title = task.uiTitle(),
            detail = task.uiDetail(),
            status = task.status,
            progress = task.progress,
            error = task.error?.message,
            tasksAhead = if (task.status == TaskStatus.Queued) {
                tasks.take(index).count {
                    it.status == TaskStatus.Running || it.status == TaskStatus.Queued
                }
            } else {
                0
            },
        )
    }
    return DownloadQueueUiState(paused = paused, tasks = items)
}

private fun DownloadTask.uiTitle(): String = when (kind) {
    TaskKind.FavoriteSync -> "收藏同步"
    TaskKind.DanbooruImport -> "Danbooru 导入"
    TaskKind.NhentaiDirect -> "nhentai 下载"
    TaskKind.EhentaiDirect -> "e-hentai 下载"
    TaskKind.PixivIllust -> TaskPayloads.url(this)?.let { url ->
        PixivUrl.parse(url)?.let { "Pixiv 作品 ${it.illustId}" }
    } ?: "Pixiv 下载"
}

private fun DownloadTask.uiDetail(): String? = when (kind) {
    TaskKind.FavoriteSync -> TaskPayloads.favoriteId(this)?.let { "收藏查询 $it" }
    TaskKind.DanbooruImport -> TaskPayloads.url(this)?.let {
        "范围 ${TaskPayloads.danbooruScope(this).name} · $it"
    }
    else -> TaskPayloads.url(this)
}

/**
 * 统一下载队列页状态：直接观察服务发布的整条队列（所有来源），不按来源过滤。
 */
class DownloadQueueViewModel(context: Context) : ViewModel() {

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(DownloadQueueBus.queue.value.toUiState())
    val state: StateFlow<DownloadQueueUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            DownloadQueueBus.queue.collect { _state.value = it.toUiState() }
        }
    }

    fun pauseTask(id: String) = DownloadQueueService.pauseTask(appContext, id)

    fun resumeTask(id: String) = DownloadQueueService.resumeTask(appContext, id)

    fun cancelTask(id: String) = DownloadQueueService.cancelTask(appContext, id)

    fun retryTask(id: String) = DownloadQueueService.retryTask(appContext, id)

    fun removeTask(id: String) = DownloadQueueService.removeTask(appContext, id)

    fun pauseAll() = DownloadQueueService.pauseAll(appContext)

    fun resumeAll() = DownloadQueueService.resumeAll(appContext)

    fun clearCompleted() {
        _state.value.completed.forEach { DownloadQueueService.removeTask(appContext, it.id) }
    }
}
