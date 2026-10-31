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
    /** 当前筛选的标签名；null 表示不按标签筛。 */
    val tagFilter: String? = null,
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
                            works = applyFilters(works, current.query, current.tagFilter),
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
                works = applyFilters(current.allWorks, query, current.tagFilter),
            )
        }
    }

    /** 按标签筛选；传 null 取消。 */
    fun setTagFilter(tagName: String?) {
        _state.update { current ->
            current.copy(
                tagFilter = tagName,
                works = applyFilters(current.allWorks, current.query, tagName),
            )
        }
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
        tagFilter: String?,
    ): List<WorkSummary> {
        var result = works

        if (query.isNotBlank()) {
            val q = query.trim()
            result = result.filter { it.title.contains(q, ignoreCase = true) }
        }

        if (tagFilter != null) {
            val ids = runCatching { database.works.idsWithTag(tagFilter) }
                .getOrDefault(emptySet())
            result = result.filter { it.id in ids }
        }

        return result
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

    /** 打开一个 work 的详情。 */
    fun openWork(id: Id) {
        viewModelScope.launch {
            _detail.value = WorkDetailUiState(loading = true)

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
