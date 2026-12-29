package io.github.universalprogressions.nexus.importflow

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.download.DownloadQueueBus
import io.github.universalprogressions.nexus.download.DownloadQueueService
import io.github.universalprogressions.nexus.download.TaskPayloads
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.gallerydl.DanbooruTreeFetcher
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskKind
import io.github.universalprogressions.nexus.queue.TaskStatus as QueueTaskStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 队列里的一条 Danbooru 导入任务（UI 适配模型）。 */
data class ImportTask(
    val id: String,
    val url: String,
    val scope: TreeScope,
    val status: TaskStatus = TaskStatus.Queued,
    val total: Int = 0,
    val done: Int = 0,
    val succeeded: Int = 0,
    val skipped: Int = 0,
    val failed: List<String> = emptyList(),
    val failedPostIds: List<Long> = emptyList(),
    val retryOnlyFailed: Boolean = false,
    val error: String? = null,
) {
    val isActive: Boolean
        get() = status == TaskStatus.Queued ||
            status == TaskStatus.Fetching ||
            status == TaskStatus.Downloading
}

enum class TaskStatus { Queued, Fetching, Downloading, Done, Failed }

/** 「加入队列」前的预览：只拉元数据，不下载、不写库。 */
data class ImportPreview(
    val url: String,
    val scope: TreeScope,
    val label: String,
    val loading: Boolean = false,
    val count: Int = 0,
    val error: String? = null,
)

/**
 * Danbooru 导入的 UI 适配器。
 *
 * 实际执行和持久化都在统一 `DownloadQueueService`；这里只负责预览、提交任务，
 * 把统一队列中的 Danbooru 任务映射成既有界面使用的 [ImportTask]。
 * 预览缓存不再传给执行器：服务会重新拉取一次元数据，换取进程被杀后的可恢复性。
 */
class DanbooruImportViewModel(
    private val context: Context,
    private val fetcher: DanbooruTreeFetcher,
) : ViewModel() {

    private val _queue = MutableStateFlow<List<ImportTask>>(emptyList())
    val queue: StateFlow<List<ImportTask>> = _queue.asStateFlow()

    private val _finished = MutableStateFlow(0)
    val finishedCount: StateFlow<Int> = _finished.asStateFlow()

    private val _preview = MutableStateFlow<ImportPreview?>(null)
    val preview: StateFlow<ImportPreview?> = _preview.asStateFlow()

    private var previewJob: kotlinx.coroutines.Job? = null
    private val previousStatuses = mutableMapOf<String, TaskStatus>()

    init {
        viewModelScope.launch {
            DownloadQueueBus.queue.collect { unified ->
                val mapped = unified.tasks
                    .filter { it.kind == TaskKind.DanbooruImport }
                    .map { it.toImportTask() }
                _queue.value = mapped

                val terminal = mapped.filter {
                    it.status == TaskStatus.Failed || it.status == TaskStatus.Done
                }
                val newlyFinished = terminal.count { previousStatuses[it.id] != it.status }
                previousStatuses.clear()
                mapped.forEach { previousStatuses[it.id] = it.status }
                if (newlyFinished > 0) _finished.update { it + newlyFinished }
            }
        }
    }

    val activeCount: Int get() = _queue.value.count { it.isActive }

    fun enqueue(url: String, scope: TreeScope) {
        DownloadQueueService.enqueue(
            context.applicationContext,
            TaskPayloads.danbooruImportTask(url, scope),
        )
    }

    fun preview(url: String, scope: TreeScope) {
        val ref = DanbooruUrl.parseAny(url)
        if (ref == null) {
            _preview.value = ImportPreview(
                url = url,
                scope = scope,
                label = url,
                error = "这不是一个受支持的 Danbooru 链接（帖子 / 画集 / 搜索）",
            )
            return
        }

        previewJob?.cancel()
        _preview.value = ImportPreview(
            url = url,
            scope = scope,
            label = previewLabel(ref),
            loading = true,
        )
        previewJob = viewModelScope.launch {
            val result = runCatching { fetchFor(ref, scope) }
            val tree = result.getOrNull()
            val count = tree?.downloadable?.size ?: 0
            val error = result.exceptionOrNull()?.let(::describeError)
                ?: if (count == 0) "没有找到可下载的图片" else null
            val current = _preview.value
            if (current == null || current.url != url || current.scope != scope) return@launch
            _preview.value = current.copy(loading = false, count = count, error = error)
        }
    }

    fun dismissPreview() {
        previewJob?.cancel()
        _preview.value = null
    }

    fun remove(ids: Set<String>) {
        ids.forEach { DownloadQueueService.removeTask(context.applicationContext, it) }
    }

    fun remove(taskId: String) = remove(setOf(taskId))

    fun clearFinished() {
        _queue.value.filterNot { it.isActive }.forEach {
            DownloadQueueService.removeTask(context.applicationContext, it.id)
        }
    }

    fun retry(taskId: String) {
        DownloadQueueService.retryTask(context.applicationContext, taskId)
    }

    private fun DownloadTask.toImportTask(): ImportTask {
        val mappedStatus = when (status) {
            QueueTaskStatus.Queued -> TaskStatus.Queued
            QueueTaskStatus.Running ->
                if (progress.total == 0) TaskStatus.Fetching else TaskStatus.Downloading
            QueueTaskStatus.Paused -> TaskStatus.Queued
            QueueTaskStatus.Completed -> TaskStatus.Done
            QueueTaskStatus.Failed -> TaskStatus.Failed
            QueueTaskStatus.Cancelled -> TaskStatus.Failed
        }
        return ImportTask(
            id = id,
            url = TaskPayloads.url(this).orEmpty(),
            scope = TaskPayloads.danbooruScope(this),
            status = mappedStatus,
            total = progress.total,
            done = progress.done,
            succeeded = progress.succeeded,
            skipped = progress.skipped,
            failed = progress.details,
            error = error?.message ?: if (status == QueueTaskStatus.Cancelled) "已取消" else null,
        )
    }

    private suspend fun fetchFor(ref: DanbooruRef, scope: TreeScope): DanbooruTree = when (ref) {
        is DanbooruPostRef -> fetcher.fetchTree(
            startPostId = ref.postId,
            siteRoot = ref.siteRoot,
            scope = scope,
        )
        is DanbooruPoolRef -> fetcher.fetchPool(ref.poolId, ref.siteRoot)
        is DanbooruSearchRef -> fetcher.fetchSearch(ref.tags, ref.siteRoot)
    }

    private fun previewLabel(ref: DanbooruRef): String = when (ref) {
        is DanbooruPostRef -> "Danbooru post ${ref.postId}"
        is DanbooruPoolRef -> "Danbooru pool ${ref.poolId}"
        is DanbooruSearchRef -> "Danbooru 搜索「${ref.tags}」"
    }

    private fun describeError(e: Throwable): String = when (e) {
        is GalleryDlException.EmptyResult -> "没有找到可下载的图片（${e.kind}）"
        is GalleryDlException.PostNotFound -> "这个帖子或画集不存在，或已被删除"
        is GalleryDlException.Restricted -> "需要登录才能访问（受限内容）"
        is GalleryDlException.TagLimit -> buildString {
            append("搜索的普通标签超过 Danbooru 当前账号上限")
            e.limit?.let { append("（最多 $it 个）") }
            append("。请减少普通标签；AND/OR 查询里的每个普通标签都会计数，")
            append("更复杂的查询可能需要 Gold 账号。")
        }
        is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试"
        is GalleryDlException.Network -> "网络错误：${e.message}"
        else -> e.message ?: "未知错误"
    }
}
