package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.AssetLibraryStats
import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.AssetDeleter
import io.github.universalprogressions.nexus.importer.layout.LocalCollectionService
import io.github.universalprogressions.nexus.importer.layout.UserPoolService
import io.github.universalprogressions.nexus.importer.layout.WorkPromotionService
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
import java.io.File

enum class AssetLibraryFilter(val label: String) {
    All("全部"),
    WithoutWork("无 Work"),
    Unassigned("未归属"),
}

data class AssetLibraryUiState(
    val assets: List<AssetLibrarySummary> = emptyList(),
    val stats: AssetLibraryStats = AssetLibraryStats(0, 0, 0),
    val userPools: List<Pool> = emptyList(),
    val memberPoolIds: Map<Id, Set<Id>> = emptyMap(),
    val filter: AssetLibraryFilter = AssetLibraryFilter.All,
    val loading: Boolean = true,
    val error: String? = null,
)

class AssetLibraryViewModel(
    private val database: NexusDatabase,
    private val libraryRoot: File,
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

    fun createWork(assetId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    WorkPromotionService(database).promote(assetId)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "创建 Work 失败") }
            }
        }
    }

    fun addAssetToPool(assetId: Id, poolId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = database.pools.findById(poolId)
                        ?: error("Pool 不存在")
                    if (pool.kind == PoolKind.LocalCollection) {
                        LocalCollectionService(database).addSourceAsset(
                            poolId = poolId,
                            sourceAssetId = assetId,
                            libraryRoot = libraryRoot,
                        )
                    } else {
                        UserPoolService(database).addAsset(poolId, assetId)
                    }
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "加入 Pool 失败") }
            }
        }
    }

    fun removeAssetFromPool(assetId: Id, poolId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    UserPoolService(database).removeAsset(poolId, assetId)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "移出 Pool 失败") }
            }
        }
    }

    fun deleteAsset(assetId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val deleter = AssetDeleter(database)
                    val plan = deleter.plan(assetId)
                        ?: error("Asset 不存在")
                    if (!plan.canDelete) {
                        error(plan.blockers.joinToString("；"))
                    }
                    deleter.execute(plan)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "删除 Asset 失败") }
            }
        }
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
                    val userPools = database.pools.byAuthority(PoolAuthority.User)
                    val memberPoolIds = mutableMapOf<Id, MutableSet<Id>>()
                    userPools.forEach { pool ->
                        database.pools.membersOf(pool.id).forEach { member ->
                            memberPoolIds.getOrPut(member.assetId) { mutableSetOf() }
                                .add(pool.id)
                        }
                    }
                    AssetLibraryUiState(
                        assets = assets,
                        stats = AssetLibraryStats(
                            total = all.size.toLong(),
                            withoutWork = all.count { !it.hasWork }.toLong(),
                            unassigned = all.count { it.isUnassigned }.toLong(),
                        ),
                        userPools = userPools,
                        memberPoolIds = memberPoolIds,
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
