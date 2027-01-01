package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.AssetLibraryStats
import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.NexusDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AssetLibraryFilter(val label: String) {
    All("全部"),
    WithoutWork("无 Work"),
    Unassigned("未归属"),
}

data class AssetLibraryUiState(
    val assets: List<AssetLibrarySummary> = emptyList(),
    val stats: AssetLibraryStats = AssetLibraryStats(0, 0, 0),
    val filter: AssetLibraryFilter = AssetLibraryFilter.All,
    val loading: Boolean = true,
    val error: String? = null,
)

class AssetLibraryViewModel(
    private val database: NexusDatabase,
) : ViewModel() {

    private val _state = MutableStateFlow(AssetLibraryUiState())
    val state: StateFlow<AssetLibraryUiState> = _state.asStateFlow()

    init {
        reload()
    }

    fun setFilter(filter: AssetLibraryFilter) {
        _state.update { it.copy(filter = filter) }
        reload()
    }

    fun reload() {
        val filter = _state.value.filter
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val library = database.assetLibrary
                    val all = library.all()
                    val assets = when (filter) {
                        AssetLibraryFilter.All -> all
                        AssetLibraryFilter.WithoutWork -> all.filter { !it.hasWork }
                        AssetLibraryFilter.Unassigned -> all.filter { it.isUnassigned }
                    }
                    AssetLibraryUiState(
                        assets = assets,
                        stats = AssetLibraryStats(
                            total = all.size.toLong(),
                            withoutWork = all.count { !it.hasWork }.toLong(),
                            unassigned = all.count { it.isUnassigned }.toLong(),
                        ),
                        filter = filter,
                        loading = false,
                    )
                }
            }
            result.fold(
                onSuccess = { _state.value = it },
                onFailure = {
                    _state.update { state ->
                        state.copy(loading = false, error = it.message ?: "读取 Asset 失败")
                    }
                },
            )
        }
    }
}
