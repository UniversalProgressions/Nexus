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

class PoolLibraryViewModel(
    private val database: NexusDatabase,
) : ViewModel() {

    private val _state = MutableStateFlow(PoolLibraryUiState())
    val state: StateFlow<PoolLibraryUiState> = _state.asStateFlow()

    init {
        reload()
    }

    fun setQuery(value: String) {
        _state.update { it.copy(query = value) }
        reload()
    }

    fun setTagQuery(value: String) {
        _state.update { it.copy(tagQuery = value) }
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
                    val tags = tagQuery.split(',').map { it.trim() }.filter { it.isNotBlank() }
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
