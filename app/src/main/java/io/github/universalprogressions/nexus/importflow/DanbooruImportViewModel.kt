package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.gallerydl.DanbooruTreeFetcher
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** 队列里的一条导入任务。 */
data class ImportTask(
    val id: String,
    val url: String,
    val scope: TreeScope,
    val status: TaskStatus = TaskStatus.Queued,
    /** 需要下载的张数；拉树之后才知道。 */
    val total: Int = 0,
    /** 已处理张数。 */
    val done: Int = 0,
    val succeeded: Int = 0,
    val failed: List<String> = emptyList(),
    val error: String? = null,
) {
    val isActive: Boolean
        get() = status == TaskStatus.Queued ||
            status == TaskStatus.Fetching ||
            status == TaskStatus.Downloading
}

enum class TaskStatus { Queued, Fetching, Downloading, Done, Failed }

/**
 * Danbooru 导入**队列**。
 *
 * ## 为什么是队列而不是"一个正在跑的任务"
 *
 * 采集时用户是连着点的：看到一张想要、下一张也想要。
 * 以前跑起来之后按钮就变灰，必须等上一张下载完才能点下一张 ——
 * 这是纯粹的等待，不是能力限制。
 *
 * ## 串行而不是并发
 *
 * 下载受网络和 FIO 限制，并发只会互相抢带宽，还会撞上站点的限流。
 * 排队 + 一次一个，总量反而更快，进度也好读。
 *
 * ## 寿命
 *
 * 这个 VM 挂在 Activity 的 ViewModelStore 上：切标签、换页面都不会中断。
 * 只有 Activity 真的结束才取消（进程被杀除外 —— 那种情况需要前台服务，
 * 是另一个量级的事）。
 */
class DanbooruImportViewModel(
    private val client: DanbooruClient,
    private val fetcher: DanbooruTreeFetcher,
    private val treeImporter: DanbooruTreeImporter,
    private val writer: DanbooruLibraryWriter,
    /** 把已落盘的文件登记成 work 的成员（asset / location / tagging）。 */
    private val postImporter: DanbooruPostImporter,
    /** Nexus 库根。 */
    private val root: File,
) : ViewModel() {

    private val _queue = MutableStateFlow<List<ImportTask>>(emptyList())
    val queue: StateFlow<List<ImportTask>> = _queue.asStateFlow()

    /**
     * 已结束的任务数（成功或失败都算）。
     *
     * 单独一个计数器，而不是从 [queue] 里数 —— 成功的任务会被**移出队列**，
     * 数不到了；但调用方（库刷新）仍然需要知道"有东西跑完了"。
     */
    private val _finished = MutableStateFlow(0)
    val finishedCount: StateFlow<Int> = _finished.asStateFlow()

    /** 负责串行执行的 worker；同一时间只有一个。 */
    private var worker: Job? = null

    /** 排队的 + 正在跑的条数，给底栏和按钮显示。 */
    val activeCount: Int get() = _queue.value.count { it.isActive }

    /**
     * 入队。
     *
     * 链接不合法时直接进队列但标 Failed —— 让用户看到"这条为什么没成"，
     * 而不是点了没反应。
     */
    fun enqueue(url: String, scope: TreeScope) {
        val valid = DanbooruUrl.parse(url) != null
        val task = ImportTask(
            id = UUID.randomUUID().toString(),
            url = url,
            scope = scope,
            status = if (valid) TaskStatus.Queued else TaskStatus.Failed,
            error = if (valid) null else "这不是一个 Danbooru 帖子链接",
        )

        _queue.update { it + task }
        if (valid) startWorker()
    }

    /**
     * 删掉若干条任务。
     *
     * **正在跑的两条状态（Fetching / Downloading）删不掉** —— 删了也停不下来，
     * 留着只会让人以为"取消成功了"。等它跑完再删。
     */
    fun remove(ids: Set<String>) {
        if (ids.isEmpty()) return
        _queue.update { list ->
            list.filterNot { task ->
                task.id in ids &&
                    task.status != TaskStatus.Fetching &&
                    task.status != TaskStatus.Downloading
            }
        }
    }

    /** 单条删除（排队中的那条用）。 */
    fun remove(taskId: String) = remove(setOf(taskId))

    /** 清掉所有已结束的任务。 */
    fun clearFinished() {
        _queue.update { list -> list.filter { it.isActive } }
    }

    private fun startWorker() {
        if (worker?.isActive == true) return

        worker = viewModelScope.launch {
            while (true) {
                val next = _queue.value.firstOrNull { it.status == TaskStatus.Queued }
                    ?: break
                // 单条失败不能终止整个队列
                runCatching { runTask(next) }
            }
        }
    }

    private suspend fun runTask(task: ImportTask) {
        val ref = DanbooruUrl.parse(task.url)
        if (ref == null) {
            finish(task.id, error = "这不是一个 Danbooru 帖子链接")
            return
        }

        update(task.id) { it.copy(status = TaskStatus.Fetching) }

        val tree = runCatching {
            fetcher.fetchTree(startPostId = ref.postId, siteRoot = ref.siteRoot, scope = task.scope)
        }.getOrElse { e ->
            finish(task.id, error = describeError(e))
            return
        }

        // 先写 DB：即使下载中断，库里也能看到这棵树的结构（只是还没文件）。
        runCatching { treeImporter.import(tree) }.onFailure { e ->
            finish(task.id, error = "写库失败：${e.message}")
            return
        }

        val targets = tree.downloadable
        update(task.id) {
            it.copy(status = TaskStatus.Downloading, total = targets.size)
        }

        var ok = 0
        val failures = mutableListOf<String>()

        targets.forEachIndexed { index, post ->
            val failure = downloadOne(post)
            if (failure == null) ok++ else failures += "post ${post.id}：$failure"

            update(task.id) {
                it.copy(done = index + 1, succeeded = ok, failed = failures.toList())
            }
        }

        update(task.id) { it.copy(status = TaskStatus.Done, failed = failures.toList()) }
        _finished.update { it + 1 }

        // **全部成功 → 直接出队**。正常跑完的任务没有回头看的价值，
        // 留着只会让队列越来越长。
        // 有失败（哪怕只失败一张）才留下 —— 那是用户要重试的东西。
        if (failures.isEmpty()) {
            _queue.update { list -> list.filterNot { it.id == task.id } }
        }
    }

    /**
     * 下载并写入一张图。
     *
     * @return null 表示成功；非 null 是失败原因。
     */
    private suspend fun downloadOne(post: DanbooruPostDto): String? =
        withContext(Dispatchers.IO) {
            val url = post.resolveUrl(SITE_ROOT) ?: return@withContext "没有可下载的文件"

            val bytes = runCatching {
                client.openDownload(url).use { response ->
                    if (!response.isSuccessful) {
                        return@withContext "HTTP ${response.code}"
                    }
                    response.body?.bytes()
                }
            }.getOrElse { e ->
                return@withContext "下载失败：${e.message}"
            } ?: return@withContext "响应为空"

            when (val r = writer.write(post, bytes, root, url)) {
                is DanbooruLibraryWriter.Result.Success -> {
                    // 光落盘不够 —— 还要写 asset / location / work_asset，
                    // 否则库里能看到 work 但它是空的（无封面、0 页）。
                    val assetId = postImporter.import(post, r)
                    if (assetId == null) "找不到对应的 work" else null
                }

                is DanbooruLibraryWriter.Result.Failed -> r.reason.name
            }
        }

    private fun update(taskId: String, transform: (ImportTask) -> ImportTask) {
        _queue.update { list ->
            list.map { if (it.id == taskId) transform(it) else it }
        }
    }

    private fun finish(taskId: String, error: String? = null) {
        update(taskId) {
            it.copy(
                status = if (error == null) TaskStatus.Done else TaskStatus.Failed,
                error = error,
            )
        }
        _finished.update { it + 1 }
    }

    private fun describeError(e: Throwable): String = when (e) {
        is GalleryDlException.PostNotFound -> "这个帖子不存在或已被删除"
        is GalleryDlException.Restricted -> "这个帖子需要登录才能访问"
        is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试"
        is GalleryDlException.Network -> "网络错误：${e.message}"
        else -> e.message ?: "未知错误"
    }

    private companion object {
        /** 与提取器保持一致：danbooru 主站。 */
        const val SITE_ROOT = "https://danbooru.donmai.us"
    }
}
