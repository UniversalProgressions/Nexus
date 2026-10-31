package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkMember
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 库列表的状态。 */
data class LibraryUiState(
    val loading: Boolean = true,
    /** 全部 works（未筛选）。 */
    val allWorks: List<WorkSummary> = emptyList(),
    /** 当前筛选关键词；空串表示不筛。 */
    val query: String = "",
    /**
     * 当前筛选的标签。**AND 语义**：作品必须同时带所有标签。
     *
     * 空列表 = 不按标签筛。
     */
    val tagFilters: List<String> = emptyList(),
    /** 筛选后的结果，界面直接用它。 */
    val works: List<WorkSummary> = emptyList(),
    val error: String? = null,

)

/** work 详情的状态。 */
data class WorkDetailUiState(
    val loading: Boolean = true,
    val summary: WorkSummary? = null,
    val members: List<WorkMember> = emptyList(),
    /** 标签名 → 分类名，已按分类排序。 */
    val tags: List<Pair<String, String>> = emptyList(),
    val error: String? = null,

    // ── 刷新 ───────────────────────────────────────────────
    /** 刷新进行中。 */
    val refreshing: Boolean = false,
    /** 刷新结果摘要；null 表示没刷过。 */
    val refreshMessage: String? = null,
)

/**
 * 库浏览。
 *
 * ## 为什么用 `load()` 而不是 `Flow`
 *
 * 库在当前规模下（几十到几百个 work）一次读全量完全够用，
 * 而 SQLDelight 的 `asFlow()` 需要 `coroutines-extensions` 并处理查询失效通知。
 * 等数据量真的上来了再换不迟。
 *
 * 代价：导入完成后必须显式 `reload()`，否则列表是旧的。
 */
class LibraryViewModel(
    private val database: NexusDatabase,
    private val refresher: WorkRefresher,
) : ViewModel() {

    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private val _detail = MutableStateFlow(WorkDetailUiState())
    val detail: StateFlow<WorkDetailUiState> = _detail.asStateFlow()

    init {
        reload()
    }

    /** 重新读库。导入完成后调用。 */
    fun reload() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }

            val outcome = withContext(Dispatchers.IO) {
                runCatching { database.works.summaries() }
            }

            outcome.fold(
                onSuccess = { works ->
                    _state.update { current ->
                        current.copy(
                            loading = false,
                            allWorks = works,
                            works = applyFilters(works, current.query, current.tagFilters),
                            error = null,
                        )
                    }
                },
                onFailure = { e ->
                    // message 对某些 SQLite 异常是 null，把类型也带上，
                    // 否则用户（和我们）只能看到“读取库失败：null”。
                    val detail = e.message?.takeIf { it.isNotBlank() }
                        ?: e.cause?.message?.takeIf { it.isNotBlank() }
                        ?: "（无详细信息）"
                    _state.update {
                        it.copy(
                            loading = false,
                            error = "读取库失败：${e.javaClass.simpleName}\n$detail",
                        )
                    }
                },
            )
        }
    }

    /** 按标题关键词筛选（本地筛，数据量小）。 */
    fun onQueryChange(query: String) {
        _state.update { current ->
            current.copy(
                query = query,
                works = applyFilters(current.allWorks, query, current.tagFilters),
            )
        }
    }

    /** 设置标签筛选（AND）。传空列表取消。 */
    fun setTagFilters(tagNames: List<String>) {
        _state.update { current ->
            current.copy(
                tagFilters = tagNames,
                works = applyFilters(current.allWorks, current.query, tagNames),
            )
        }
    }

    /** 在筛选里加/去一个标签。 */
    fun toggleTagFilter(tagName: String) {
        val current = _state.value.tagFilters
        setTagFilters(
            if (tagName in current) current - tagName else current + tagName,
        )
    }

    /**
     * 应用筛选。
     *
     * 标题筛选在前端做 —— 库量小，没必要每次敲一个字都查库。
     * 标签筛选交给数据库（点击触发，频率低）。
     */
    private fun applyFilters(
        works: List<WorkSummary>,
        query: String,
        tagFilters: List<String>,
    ): List<WorkSummary> {
        var result = works

        if (query.isNotBlank()) {
            val q = query.trim()
            result = result.filter { it.title.contains(q, ignoreCase = true) }
        }

        if (tagFilters.isNotEmpty()) {
            // idsWithAllTags 返回 null 表示不筛，这里已经排除了空列表，
            // 所以 null 只可能是内部异常，保守当空集处理。
            val ids = runCatching { database.works.idsWithAllTags(tagFilters) }
                .getOrNull() ?: emptySet()
            result = result.filter { it.id in ids }
        }

        return result
    }

    // ------------------------------------------------------------------ 扫描

    // ------------------------------------------------------------------ 刷新作品

    /**
     * 刷新当前打开的作品：只重扫它的目录，把磁盘变化同步回来。
     *
     * ## 为什么不扫全盘
     *
     * 实测 `/storage/emulated/0` 上有 2.5 万个媒体文件，全盘首次扫描要好几分钟；
     * 而且产出的只是无归属的 asset —— 没有 work、没有标签，用户用不了。
     *
     * 一本漫画的边界只有用户知道，所以库的构成由**导入**决定，
     * 扫描只维护**已有内容**。
     */
    fun refreshCurrentWork() {
        val current = _detail.value
        val summary = current.summary ?: return
        if (current.refreshing) return

        viewModelScope.launch {
            _detail.update { it.copy(refreshing = true, refreshMessage = null) }

            val paths = current.members.map { it.assetId.asUuidString() to it.path }
            val outcome = runCatching { refresher.refresh(paths) }

            if (outcome.isFailure) {
                val e = outcome.exceptionOrNull()
                _detail.update {
                    it.copy(
                        refreshing = false,
                        refreshMessage = "刷新失败：${e?.javaClass?.simpleName}: ${e?.message}",
                    )
                }
                return@launch
            }

            val result = outcome.getOrThrow()

            // 重新读数据（location 可能变了），但**不重建整个 state** ——
            // 重建会把刚算出来的 refreshMessage 冲掉。
            val reloaded = withContext(Dispatchers.IO) {
                runCatching {
                    database.works.members(summary.id) to database.works.tags(summary.id)
                        .map { (name, category) -> name to category.wireName }
                }
            }

            _detail.update { current2 ->
                val (members, tags) = reloaded.getOrDefault(current2.members to current2.tags)
                current2.copy(
                    refreshing = false,
                    refreshMessage = result.summary,
                    members = members,
                    tags = tags,
                )
            }
        }
    }

    /** 关掉刷新结果提示。 */
    fun dismissRefreshMessage() {
        _detail.update { it.copy(refreshMessage = null) }
    }

    /** 标签前缀补全：只返回**确实被用过**的标签。 */
    suspend fun suggestTags(prefix: String, limit: Long = 10): List<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                database.db.searchQueries
                    .selectUsedTagPrefix(prefix, limit)
                    .executeAsList()
                    .map { it.name }
            }.getOrDefault(emptyList())
        }

    /**
     * 打开一个 work 的详情。
     *
     * @param keepMessage 保留当前的刷新提示。
     *   刷新完需要重读数据，但不能把刚算出来的「已刷新 N 项」冲掉。
     */
    fun openWork(id: Id, keepMessage: Boolean = false) {
        viewModelScope.launch {
            val previousMessage = if (keepMessage) _detail.value.refreshMessage else null
            _detail.value = WorkDetailUiState(loading = true, refreshMessage = previousMessage)

            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val summary = database.works.summaries().firstOrNull { it.id == id }
                    val members = database.works.members(id)
                    val tags = database.works.tags(id)
                        .map { (name, category) -> name to category.wireName }
                    Triple(summary, members, tags)
                }
            }

            outcome.fold(
                onSuccess = { (summary, members, tags) ->
                    _detail.value = WorkDetailUiState(
                        loading = false,
                        summary = summary,
                        members = members,
                        tags = tags,
                        error = if (summary == null) "这个作品已不存在" else null,
                        // 重读数据不应冲掉刷新提示
                        refreshMessage = previousMessage,
                    )
                },
                onFailure = { e ->
                    val detail = e.message?.takeIf { it.isNotBlank() }
                        ?: e.cause?.message?.takeIf { it.isNotBlank() }
                        ?: "（无详细信息）"
                    _detail.value = WorkDetailUiState(
                        loading = false,
                        error = "读取详情失败：${e.javaClass.simpleName}\n$detail",
                    )
                },
            )
        }
    }

    /** 关闭详情，回到列表。 */
    fun closeWork() {
        _detail.value = WorkDetailUiState()
    }
}
