package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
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
import kotlinx.coroutines.delay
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
    /** 已经存在于库里、本次没有重新下载的张数。 */
    val skipped: Int = 0,
    val failed: List<String> = emptyList(),
    /** 失败帖子的 id —— 重试时只重跑这些。 */
    val failedPostIds: List<Long> = emptyList(),
    /** 本次是否「只重试失败项」。 */
    val retryOnlyFailed: Boolean = false,
    val error: String? = null,
) {
    val isActive: Boolean
        get() = status == TaskStatus.Queued ||
            status == TaskStatus.Fetching ||
            status == TaskStatus.Downloading
}

enum class TaskStatus { Queued, Fetching, Downloading, Done, Failed }

/**
 * 「加入队列」前的预览：只拉元数据，**不下载、不写库**。
 *
 * pool / 标签搜索可能一次匹配几百上千张，先告诉用户数量再决定。
 */
data class ImportPreview(
    val url: String,
    val scope: TreeScope,
    val label: String,
    val loading: Boolean = false,
    val count: Int = 0,
    val error: String? = null,
)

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
    /** 队列持久化；进程死了也能恢复。 */
    private val queueStore: ImportQueueStore,
) : ViewModel() {

    private val postDownloader = DanbooruPostDownloader(client, writer, postImporter, root)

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

    private val _preview = MutableStateFlow<ImportPreview?>(null)
    val preview: StateFlow<ImportPreview?> = _preview.asStateFlow()

    /** 负责串行执行的 worker；同一时间只有一个。 */
    private var worker: Job? = null

    /** 防抖后的持久化任务。 */
    private var persistJob: Job? = null

    /** 预览请求；同一时间只保留最后一次。 */
    private var previewJob: Job? = null

    /** 预览成功的完整树；确认入队后一次性交给 worker，避免二次完整请求。 */
    private val previewCache = PreviewCache()

    /**
     * 恢复上次的队列。
     *
     * 进程内状态（Fetching / Downloading）不可能还在跑，一律降回 Queued 并清进度；
     * Failed / 有失败项的已完成任务原样保留，等用户重试或删除。
     */
    init {
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) { queueStore.load() }
            if (restored.isEmpty()) return@launch

            _queue.update { current ->
                val resumed = restored.map { saved ->
                    if (saved.isActive) {
                        saved.copy(
                            status = TaskStatus.Queued,
                            total = 0,
                            done = 0,
                            succeeded = 0,
                            skipped = 0,
                            failed = emptyList(),
                            error = null,
                        )
                    } else {
                        saved
                    }
                }
                (resumed + current).distinctBy { it.id }
            }
            persist()
            startWorker()
        }
    }

    /** 排队的 + 正在跑的条数，给底栏和按钮显示。 */
    val activeCount: Int get() = _queue.value.count { it.isActive }

    /**
     * 入队。
     *
     * 链接不合法时直接进队列但标 Failed —— 让用户看到"这条为什么没成"，
     * 而不是点了没反应。
     */
    fun enqueue(url: String, scope: TreeScope) {
        val ref = DanbooruUrl.parseAny(url)
        val valid = ref != null
        val task = ImportTask(
            id = UUID.randomUUID().toString(),
            url = url,
            scope = scope,
            status = if (valid) TaskStatus.Queued else TaskStatus.Failed,
            error = if (valid) null else "这不是一个受支持的 Danbooru 链接（帖子 / 画集 / 搜索）",
        )
        if (ref != null) {
            previewCache.reserve(previewCacheKey(ref, scope), task.id)
        }

        _queue.update { it + task }
        persist()
        if (valid) startWorker()
    }

    /**
     * 预览一个链接会导入多少张，**不下载、不写库**。
     *
     * 只拉元数据（帖子树 / pool / 搜索列表）。pool 和搜索可能匹配几百上千张，
     * 先给用户看数量再决定；也方便调试时只看不下载。
     */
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
        previewCache.discardCurrent()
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
            if (error == null && tree != null) {
                previewCache.remember(previewCacheKey(ref, scope), tree)
            }
        }
    }

    /** 关掉预览浮层（同时取消还在跑的预览请求）。 */
    fun dismissPreview() {
        previewJob?.cancel()
        previewCache.discardCurrent()
        _preview.value = null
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
        val remaining = _queue.value.mapTo(hashSetOf()) { it.id }
        ids.filterNot { it in remaining }.forEach(previewCache::forget)
        persist()
    }

    /** 单条删除（排队中的那条用）。 */
    fun remove(taskId: String) = remove(setOf(taskId))

    /** 清掉所有已结束的任务。 */
    fun clearFinished() {
        _queue.update { list -> list.filter { it.isActive } }
        previewCache.retainOnly(_queue.value.mapTo(hashSetOf()) { it.id })
        persist()
    }

    /**
     * 重试一条失败/有失败项的任务。
     *
     * 有 `failedPostIds` 时**只重跑失败的那几张**；整条失败（例如连列表都没拉到）
     * 才重跑全部。下载前还会用 `postImporter.hasLocalCopy()` 跳过已完整落盘的 post。
     */
    fun retry(taskId: String) {
        update(taskId) { task ->
            if (task.isActive) {
                task
            } else {
                task.copy(
                    status = TaskStatus.Queued,
                    total = 0,
                    done = 0,
                    succeeded = 0,
                    skipped = 0,
                    failed = emptyList(),
                    // 有失败 id 就只重跑这些；整条失败（比如拉列表就挂了）则重跑全部。
                    retryOnlyFailed = task.failedPostIds.isNotEmpty(),
                    error = null,
                )
            }
        }
        startWorker()
    }

    /** 取消挂起的防抖写入；把最终状态同步写一次，避免退出瞬间丢更新。 */
    override fun onCleared() {
        persistJob?.cancel()
        runCatching { queueStore.save(_queue.value) }
        super.onCleared()
    }

    /** 队列写盘（防抖 120ms，连续进度更新不会反复写文件）。 */
    private fun persist() {
        persistJob?.cancel()
        persistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(120)
            runCatching { queueStore.save(_queue.value) }
        }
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

    /**
     * 按引用类型拉取待导入的集合。
     *
     * 三种来源最终都变成 [DanbooruTree]：pool / 搜索是扁平列表，
     * 复用同一个容器，下载与写库完全走同一条路。
     */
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

    private suspend fun runTask(task: ImportTask) {
        val ref = DanbooruUrl.parseAny(task.url)
        if (ref == null) {
            finish(task.id, error = "这不是一个受支持的 Danbooru 链接（帖子 / 画集 / 搜索）")
            return
        }

        update(task.id) { it.copy(status = TaskStatus.Fetching) }

        val fetched = runCatching {
            previewCache.take(task.id) ?: fetchFor(ref, task.scope)
        }.getOrElse { e ->
            finish(task.id, error = describeError(e))
            return
        }

        // 扁平集合（pool / 搜索）和单帖：下载前先按「同 post / 同 md5 内容」过滤，
        // 避免为重复内容建一个没有文件的空 work。整棵树保持原样 —— 关系不能因为
        // 去重而断掉。
        val canPrefilter = !task.retryOnlyFailed && (
            ref is DanbooruPoolRef ||
                ref is DanbooruSearchRef ||
                (ref is DanbooruPostRef && task.scope == TreeScope.Single)
            )

        val toImport: DanbooruTree?
        val preSkipped: Int
        if (canPrefilter) {
            val kept = withContext(Dispatchers.IO) {
                fetched.nodes.filterNot { postImporter.hasLocalContent(it) }
            }
            preSkipped = fetched.nodes.size - kept.size
            toImport = if (kept.isEmpty()) {
                null
            } else {
                DanbooruTree(rootId = kept.first().id, nodes = kept)
            }
        } else {
            preSkipped = 0
            toImport = fetched
        }

        // 先写 DB：即使下载中断，库里也能看到这棵树的结构（只是还没文件）。
        if (toImport != null) {
            runCatching { treeImporter.import(toImport) }.onFailure { e ->
                finish(task.id, error = "写库失败：${e.message}")
                return
            }
        }

        val allTargets = toImport?.downloadable.orEmpty()
        // 重试只选失败项；同 post 已落盘的再跳过一次。查 DB + 看文件，放到 IO 上做。
        val selection = withContext(Dispatchers.IO) {
            selectDownloadTargets(task, allTargets, postImporter::hasLocalContent)
        }
        val targets = selection.targets
        val skipped = preSkipped + selection.skipped

        update(task.id) {
            it.copy(
                status = TaskStatus.Downloading,
                total = targets.size,
                skipped = skipped,
                retryOnlyFailed = false,
            )
        }

        var ok = 0
        val failures = mutableListOf<String>()
        val failedIds = mutableListOf<Long>()

        targets.forEachIndexed { index, post ->
            val failure = postDownloader.download(post, ref.siteRoot)
            if (failure == null) {
                ok++
            } else {
                failures += "post ${post.id}：$failure"
                failedIds += post.id
            }

            update(task.id) {
                it.copy(
                    done = index + 1,
                    succeeded = ok,
                    failed = failures.toList(),
                    failedPostIds = failedIds.toList(),
                )
            }
        }

        update(task.id) {
            it.copy(
                status = TaskStatus.Done,
                failed = failures.toList(),
                failedPostIds = failedIds.toList(),
                retryOnlyFailed = false,
            )
        }
        _finished.update { it + 1 }

        // **全部成功 → 直接出队**。正常跑完的任务没有回头看的价值，
        // 留着只会让队列越来越长。
        // 有失败（哪怕只失败一张）才留下 —— 那是用户要重试的东西。
        // 全部跳过（一张没新下）也留下：让用户看到「已存在，跳过 N 张」。
        if (failures.isEmpty() && !(ok == 0 && skipped > 0)) {
            _queue.update { list -> list.filterNot { it.id == task.id } }
            persist()
        }
    }

    private fun update(taskId: String, transform: (ImportTask) -> ImportTask) {
        _queue.update { list ->
            list.map { if (it.id == taskId) transform(it) else it }
        }
        persist()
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
