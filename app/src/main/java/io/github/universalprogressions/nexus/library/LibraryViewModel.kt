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
    val works: List<WorkSummary> = emptyList(),
    val error: String? = null,
)

/** work 详情的状态。 */
data class WorkDetailUiState(
    val loading: Boolean = true,
    val summary: WorkSummary? = null,
    val members: List<WorkMember> = emptyList(),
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
                    _state.value = LibraryUiState(loading = false, works = works)
                },
                onFailure = { e ->
                    _state.value = LibraryUiState(
                        loading = false,
                        error = "读取库失败：${e.message}",
                    )
                },
            )
        }
    }

    /** 打开一个 work 的详情。 */
    fun openWork(id: Id) {
        viewModelScope.launch {
            _detail.value = WorkDetailUiState(loading = true)

            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val summary = database.works.summaries().firstOrNull { it.id == id }
                    val members = database.works.members(id)
                    summary to members
                }
            }

            outcome.fold(
                onSuccess = { (summary, members) ->
                    _detail.value = WorkDetailUiState(
                        loading = false,
                        summary = summary,
                        members = members,
                        error = if (summary == null) "这个作品已不存在" else null,
                    )
                },
                onFailure = { e ->
                    _detail.value = WorkDetailUiState(
                        loading = false,
                        error = "读取详情失败：${e.message}",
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
