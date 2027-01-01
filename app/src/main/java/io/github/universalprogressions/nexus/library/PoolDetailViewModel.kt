package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.importer.layout.LocalCollectionService
import io.github.universalprogressions.nexus.importer.layout.PoolUserLayerService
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
import java.io.File

data class PoolDetailUiState(
    val pool: Pool? = null,
    val displayTitle: String = "",
    val note: String = "",
    val members: List<AssetLibrarySummary> = emptyList(),
    /** 成员 Asset 对应的单图 Work（若有）；Pool 详情卡片复用库页 Work 卡片。 */
    val memberWorks: Map<Id, WorkSummary> = emptyMap(),
    /** 当前显示排序；默认保持 Pool 自身的有序成员。 */
    val sort: PoolMemberSort = PoolMemberSort.POOL_ORDER,
    val allAssets: List<AssetLibrarySummary> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val deleted: Boolean = false,
    val userTags: List<PoolUserLayerService.UserTagView> = emptyList(),
    val sourceArtists: List<PoolUserLayerService.ArtistView> = emptyList(),
    val userArtists: List<PoolUserLayerService.ArtistView> = emptyList(),
) {
    val isUserPool: Boolean get() = pool?.authority == PoolAuthority.User
    val canAddAsset: Boolean
        get() = pool?.authority == PoolAuthority.User
}

class PoolDetailViewModel(
    private val database: NexusDatabase,
    private val poolIdText: String,
    private val libraryRoot: File,
) : ViewModel() {

    private val _state = MutableStateFlow(PoolDetailUiState())
    val state: StateFlow<PoolDetailUiState> = _state.asStateFlow()

    private var poolOrderedMembers: List<AssetLibrarySummary> = emptyList()
    private var memberWorksById: Map<Id, WorkSummary> = emptyMap()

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
                    val workSummaries = database.works.summaries().associateBy { it.id }
                    val memberWorks = members.mapNotNull { asset ->
                        database.works.worksContaining(asset.id).firstOrNull()
                            ?.let { workSummaries[it] }
                            ?.let { work -> asset.id to work }
                    }.toMap()
                    val layer = PoolUserLayerService(database)
                    PoolDetailUiState(
                        pool = pool,
                        displayTitle = summary?.displayTitle ?: pool.title,
                        note = summary?.note.orEmpty(),
                        members = members,
                        memberWorks = memberWorks,
                        allAssets = allAssets,
                        loading = false,
                        userTags = layer.userTags(poolId),
                        sourceArtists = layer.sourceArtists(poolId),
                        userArtists = layer.userArtists(poolId),
                    )
                }
            }
            result.fold(
                onSuccess = { loaded ->
                    poolOrderedMembers = loaded.members
                    memberWorksById = loaded.memberWorks
                    val sort = _state.value.sort
                    _state.value = loaded.copy(
                        sort = sort,
                        members = sortPoolMembers(loaded.members, loaded.memberWorks, sort),
                    )
                },
                onFailure = {
                    _state.update { state ->
                        state.copy(loading = false, error = it.message ?: "读取 Pool 失败")
                    }
                },
            )
        }
    }

    /** 只改变显示排序；不写数据库，也不改变 Pool 成员持久化顺序。 */
    fun setSort(sort: PoolMemberSort) {
        _state.update { state ->
            if (state.sort == sort) {
                state
            } else {
                state.copy(
                    sort = sort,
                    members = sortPoolMembers(poolOrderedMembers, memberWorksById, sort),
                )
            }
        }
    }

    fun addAsset(assetId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    if (pool.kind == PoolKind.LocalCollection) {
                        LocalCollectionService(database).addSourceAsset(
                            poolId = pool.id,
                            sourceAssetId = assetId,
                            libraryRoot = libraryRoot,
                        )
                    } else {
                        UserPoolService(database).addAsset(pool.id, assetId)
                    }
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "添加 Asset 失败") }
            }
        }
    }

    fun removeAsset(assetId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    UserPoolService(database).removeAsset(pool.id, assetId)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "移出 Asset 失败") }
            }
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

    fun renamePool(title: String) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    UserPoolService(database).rename(pool.id, title)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "Pool 改名失败") }
            }
        }
    }

    /** 来源 Pool 和用户 Pool 都可以有用户备注；这里只改用户层。 */
    fun setNote(note: String) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val poolId = Id.fromUuidString(poolIdText)
                        ?: error("非法 Pool ID")
                    val existing = database.pools.userNoteOf(poolId)
                    database.pools.setUserNote(poolId, note.trim(), existing?.displayTitle)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "保存备注失败") }
            }
        }
    }

    fun addUserTag(name: String) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    PoolUserLayerService(database).addTag(pool.id, name)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "添加用户标签失败") }
            }
        }
    }

    fun removeUserTag(tagId: Id) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    PoolUserLayerService(database).removeTag(pool.id, tagId)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "移除用户标签失败") }
            }
        }
    }

    fun addUserArtist(artistId: Long) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    PoolUserLayerService(database).addUserArtist(pool.id, artistId)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "添加用户 artist 失败") }
            }
        }
    }

    fun removeUserArtist(artistId: Long) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val pool = requireNotNull(_state.value.pool)
                    PoolUserLayerService(database).removeUserArtist(pool.id, artistId)
                }
            }.onSuccess {
                reload()
            }.onFailure { error ->
                _state.update { it.copy(error = error.message ?: "移除用户 artist 失败") }
            }
        }
    }
}
