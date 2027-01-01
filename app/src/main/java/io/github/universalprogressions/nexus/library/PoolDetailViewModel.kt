package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.UserPoolService
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PoolDetailUiState(
    val pool: Pool? = null,
    val displayTitle: String = "",
    val note: String = "",
    val members: List<AssetLibrarySummary> = emptyList(),
    val allAssets: List<AssetLibrarySummary> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val deleted: Boolean = false,
) {
    val isUserPool: Boolean get() = pool?.authority == PoolAuthority.User
    val canAddReference: Boolean
        get() = pool?.authority == PoolAuthority.User && pool.kind == PoolKind.CustomCollection
}

class PoolDetailViewModel(
    private val database: NexusDatabase,
    private val poolIdText: String,
) : ViewModel() {

    private val _state = MutableStateFlow(PoolDetailUiState())
    val state: StateFlow<PoolDetailUiState> = _state.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val poolId = Id.fromUuidString(poolIdText)
                        ?: error("非法 Pool ID")
                    val pool = database.pools.findById(poolId)
                        ?: error("Pool 不存在")
                    val summary = database.poolSearch.all().firstOrNull { it.id == poolId }
                    val allAssets = database.assetLibrary.all()
                    val byId = allAssets.associateBy { it.id }
                    val members = database.pools.membersOf(poolId).mapNotNull { byId[it.assetId] }
                    PoolDetailUiState(
                        pool = pool,
                        displayTitle = summary?.displayTitle ?: pool.title,
                        note = summary?.note.orEmpty(),
                        members = members,
                        allAssets = allAssets,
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

    fun addAsset(assetId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    UserPoolService(database).addAsset(pool.id, assetId)
                }
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "添加 Asset 失败") }
            }
            reload()
        }
    }

    fun removeAsset(assetId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    UserPoolService(database).removeAsset(pool.id, assetId)
                }
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "移出 Asset 失败") }
            }
            reload()
        }
    }

    fun deletePool() {
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    UserPoolService(database).delete(pool.id)
                }
            }
            result.fold(
                onSuccess = { _state.update { it.copy(deleted = true) } },
                onFailure = { error ->
                    _state.update { it.copy(error = error.message ?: "删除 Pool 失败") }
                },
            )
        }
    }
}
