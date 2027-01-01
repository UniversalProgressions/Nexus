package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.PoolSummary
import io.github.universalprogressions.nexus.importer.layout.UserPoolService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PoolCardUi(
    val summary: PoolSummary,
    val coverPath: String?,
)

data class PoolLibraryUiState(
    val cards: List<PoolCardUi> = emptyList(),
    val allPoolCount: Int = 0,
    val query: String = "",
    val tagQuery: String = "",
    val loading: Boolean = true,
    val error: String? = null,
)

/** 把 Pool 搜索里的逗号分隔标签拆成 AND 标签列表。 */
internal fun poolTagFilters(tagQuery: String): List<String> =
    tagQuery.split(',').map { it.trim() }.filter { it.isNotBlank() }

/** 移除一个已应用标签后的输入串；用于筛选摘要里的单标签移除。 */
internal fun poolTagQueryAfterRemoving(tagQuery: String, tag: String): String =
    poolTagFilters(tagQuery).filterNot { it == tag }.joinToString(", ")

class PoolLibraryViewModel(
    private val database: NexusDatabase,
) : ViewModel() {

    private val _state = MutableStateFlow(PoolLibraryUiState())
    val state: StateFlow<PoolLibraryUiState> = _state.asStateFlow()

    init {
        reload()
    }

    /** 搜索浮层点「应用」时一次性提交标题与标签，只触发一次查询。 */
    fun applySearch(query: String, tagQuery: String) {
        _state.update { it.copy(query = query, tagQuery = tagQuery) }
        reload()
    }

    fun createPool(title: String) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    UserPoolService(database).create(title)
                }
            }.onFailure {
                _state.update { state ->
                    state.copy(error = it.message ?: "创建 Pool 失败")
                }
            }
            reload()
        }
    }

    fun reload() {
        val query = _state.value.query
        val tagQuery = _state.value.tagQuery
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val tags = poolTagFilters(tagQuery)
                    val all = database.poolSearch.all()
                    val summaries = database.poolSearch.search(tags, query)
                    val cards = summaries.map { summary ->
                        PoolCardUi(
                            summary = summary,
                            coverPath = summary.coverAssetId?.let { assetId ->
                                val locations = database.assets.locationsOf(assetId)
                                (locations.firstOrNull { it.isPrimary } ?: locations.firstOrNull())
                                    ?.path
                            },
                        )
                    }
                    PoolLibraryUiState(
                        cards = cards,
                        allPoolCount = all.size,
                        query = query,
                        tagQuery = tagQuery,
                        loading = false,
                    )
                }
            }
            result.fold(
                onSuccess = { _state.value = it },
                onFailure = {
                    _state.update { state ->
                        state.copy(loading = false, error = it.message ?: "读取 Pool 失败")
                    }
                },
            )
        }
    }
}
