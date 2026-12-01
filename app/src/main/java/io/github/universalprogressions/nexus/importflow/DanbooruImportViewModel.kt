package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.gallerydl.DanbooruTreeFetcher
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import io.github.universalprogressions.nexus.gallerydl.TraversalProgress
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Danbooru 导入的阶段。 */
enum class DanbooruStep {
    /** 等用户贴链接。 */
    EnterUrl,

    /** 正在拉整棵树（只拿元数据，不下载）。 */
    FetchingTree,

    /** 树已拉到，等用户确认（大系列会停在这里）。 */
    Confirm,

    /** 正在下载 + 落盘。 */
    Downloading,

    /** 完成（可能有部分失败）。 */
    Done,
}

/** Danbooru 导入的界面状态。 */
data class DanbooruImportUiState(
    val step: DanbooruStep = DanbooruStep.EnterUrl,
    val urlInput: String = "",
    val error: String? = null,

    /**
     * 拉多少。**默认只拉这一张**。
     *
     * 早期版本默认拉整棵树，但那对“只想看这一张”的用户是意外的大批量下载。
     * 现在默认保守，用户需要整棵树时自己去勾。
     */
    val scope: TreeScope = TreeScope.Single,

    /** 拉到的树；Confirm 阶段起有值。 */
    val tree: DanbooruTree? = null,
    /** 树的节点数。 */
    val nodeCount: Int = 0,
    /** 是否超过阈值、需要用户确认。 */
    val needsConfirmation: Boolean = false,
    /** 根 post id，展示用。 */
    val rootId: Long? = null,

    // ── 下载进度 ─────────────────────────────────────────────
    /** 已处理 / 总数。 */
    val progress: Pair<Int, Int>? = null,
    /** 当前在做的事。 */
    val progressLabel: String? = null,
    /** 已成功写入的 post id。 */
    val succeeded: List<Long> = emptyList(),
    /** 失败的 post 与原因。 */
    val failed: List<FailedPost> = emptyList(),
) {
    data class FailedPost(val postId: Long, val reason: String)
}

/**
 * Danbooru 导入。
 *
 * ## 流程
 *
 * ```
 * 贴链接 → 拉整棵树（仅元数据）→ [超过阈值？] → 下载 → 落盘 → 写 DB
 * ```
 *
 * 见 `docs/spec/gallerydl.md` §13：
 *
 * - **导入单位 = 完整的一棵树**，不存在「只导入一部分」；
 * - **一张图 = 一个 work**；
 * - **节点数 > [CONFIRM_THRESHOLD] 时先问用户**；
 * - **中途失败保留已完成的**，失败的列出来让用户重试。
 *
 * ## 为什么不复用 ImportViewModel
 *
 * nhentai 的流程是「选目录 → 粘 URL → 拉元数据 → 登记」，
 * Danbooru 是「粘 URL → 拉整棵树 → 下载」。阶段完全不同，
 * 塞进同一个 state 只会让所有字段可选、所有分支都要判空。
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

    private val _state = MutableStateFlow(DanbooruImportUiState())
    val state: StateFlow<DanbooruImportUiState> = _state.asStateFlow()

    /** 缓存拉到的树 —— 用户确认后直接下载，不重复请求。 */
    private var fetched: DanbooruTree? = null

    fun setUrl(text: String) {
        _state.update { it.copy(urlInput = text, error = null) }
    }

    /**
     * 切换拉取范围。
     *
     * 只能在还没拉过树时切 —— 已经拉完再改范围应该重新点「查找」。
     */
    fun setScope(scope: TreeScope) {
        if (_state.value.step != DanbooruStep.EnterUrl) return
        _state.update { it.copy(scope = scope) }
    }

    /**
     * 从别处（采集页）发起一次导入，**不经过导入页面**。
     *
     * 同一时间只允许一个任务：正在跑就直接忽略 ——
     * 否则两次「拉树」会互相覆盖 `fetched`，第二个任务拿到的是第一个的树。
     *
     * 上一轮停在「完成/确认」时先复位，不然新的那次会被旧状态挡住。
     */
    fun start(url: String, scope: TreeScope) {
        val busy = _state.value.step == DanbooruStep.FetchingTree ||
            _state.value.step == DanbooruStep.Downloading
        if (busy) return

        if (_state.value.step != DanbooruStep.EnterUrl) cancel()
        setUrl(url)
        setScope(scope)
        fetchTree()
    }

    /**
     * 拉树。
     *
     * **只拿元数据**，不下载图片。节点数超过阈值时停在 [DanbooruStep.Confirm]
     * 等用户确认；否则直接开始下载。
     */
    fun fetchTree() {
        val url = _state.value.urlInput.trim()
        val ref = DanbooruUrl.parse(url)
        if (ref == null) {
            _state.update { it.copy(error = "这不是一个 Danbooru 帖子链接") }
            return
        }
        if (_state.value.step == DanbooruStep.FetchingTree) return

        viewModelScope.launch {
            _state.update {
                it.copy(
                    step = DanbooruStep.FetchingTree,
                    error = null,
                    progressLabel = "正在查找相关的图片…",
                )
            }

            runCatching {
                fetcher.fetchTree(
                    startPostId = ref.postId,
                    siteRoot = ref.siteRoot,
                    scope = _state.value.scope,
                    onProgress = { p ->
                        val label = when (p.phase) {
                            TraversalProgress.Phase.Upward -> "正在向上查找系列开头…"
                            TraversalProgress.Phase.Downward -> "已找到 ${p.found} 张…"
                        }
                        _state.update { it.copy(progressLabel = label) }
                    },
                )
            }.onSuccess { tree ->
                fetched = tree
                val needsConfirm = tree.nodes.size > CONFIRM_THRESHOLD
                _state.update {
                    it.copy(
                        step = if (needsConfirm) DanbooruStep.Confirm else DanbooruStep.Downloading,
                        tree = tree,
                        nodeCount = tree.nodes.size,
                        rootId = tree.rootId,
                        needsConfirmation = needsConfirm,
                        progressLabel = null,
                        error = null,
                    )
                }
                if (!needsConfirm) download()
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        step = DanbooruStep.EnterUrl,
                        error = describeError(e),
                        progressLabel = null,
                    )
                }
            }
        }
    }

    /** 用户在确认弹窗里点了「导入」。 */
    fun confirmAndDownload() {
        if (_state.value.step != DanbooruStep.Confirm) return
        _state.update { it.copy(step = DanbooruStep.Downloading, needsConfirmation = false) }
        download()
    }

    /** 用户取消（大系列不想导入）。 */
    fun cancel() {
        fetched = null
        _state.update {
            DanbooruImportUiState(urlInput = it.urlInput, scope = it.scope)
        }
    }

    /**
     * 下载整棵树并写库。
     *
     * 顺序：**先写 DB，再下载**。
     * 这样即使下载中断，用户也能在库里看到这棵树的结构（只是还没有文件）。
     */
    private fun download() {
        val tree = fetched ?: return

        viewModelScope.launch {
            // 1. 写 DB（幂等）
            val dbResult = runCatching { treeImporter.import(tree) }
            if (dbResult.isFailure) {
                _state.update {
                    it.copy(
                        step = DanbooruStep.Done,
                        error = "写库失败：${dbResult.exceptionOrNull()?.message}",
                    )
                }
                return@launch
            }

            // 2. 逐个下载
            val targets = tree.downloadable
            val succeeded = mutableListOf<Long>()
            val failed = mutableListOf<DanbooruImportUiState.FailedPost>()

            _state.update { it.copy(progress = 0 to targets.size, progressLabel = null) }

            targets.forEachIndexed { index, post ->
                _state.update {
                    it.copy(progressLabel = "正在下载 ${index + 1} / ${targets.size}")
                }

                val failure = downloadOne(post)
                if (failure == null) succeeded += post.id
                else failed += DanbooruImportUiState.FailedPost(post.id, failure)

                _state.update { it.copy(progress = index + 1 to targets.size) }
            }

            _state.update {
                it.copy(
                    step = DanbooruStep.Done,
                    progress = null,
                    progressLabel = null,
                    succeeded = succeeded,
                    failed = failed,
                )
            }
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

    private fun describeError(e: Throwable): String = when (e) {
        is GalleryDlException.PostNotFound -> "这个帖子不存在或已被删除"
        is GalleryDlException.Restricted -> "这个帖子需要登录才能访问"
        is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试"
        is GalleryDlException.Network -> "网络错误：${e.message}"
        else -> e.message ?: "未知错误"
    }

    companion object {
        /**
         * 超过这个节点数就先问用户。
         *
         * 30 大致是一本单行本的页数量级（§13.3）。
         * 小系列直接开下，不打断。
         */
        const val CONFIRM_THRESHOLD = 30

        private const val SITE_ROOT = "https://danbooru.donmai.us"
    }
}
