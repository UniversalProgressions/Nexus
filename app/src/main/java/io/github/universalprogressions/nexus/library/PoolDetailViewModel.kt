package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.download.DownloadQueueBus
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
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
    /** 来源是 Danbooru pool 时对应的远端 id 与 URL；用于更新同步/全量核对。 */
    val danbooruPoolId: Long? = null,
    val danbooruPoolUrl: String? = null,
    val auditRunning: Boolean = false,
    val auditReport: DanbooruPoolAuditReport? = null,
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
    private val auditEngine: DanbooruPoolAuditEngine? = null,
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
                    val danbooruPoolSource = database.pools.sourcesOf(poolId).firstOrNull {
                        it.site.equals("danbooru", ignoreCase = true) && it.sourceKind == "pool"
                    }
                    val danbooruPoolId = danbooruPoolSource?.sourceId?.toLongOrNull()
                    val danbooruPoolUrl = danbooruPoolId?.let { id ->
                        danbooruPoolSource.url?.takeIf { it.isNotBlank() }
                            ?: "${DanbooruClient.DEFAULT_SITE_ROOT}/pools/$id"
                    }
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
                        danbooruPoolId = danbooruPoolId,
                        danbooruPoolUrl = danbooruPoolUrl,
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
                    val previous = _state.value
                    _state.value = loaded.copy(
                        sort = sort,
                        members = sortPoolMembers(loaded.members, loaded.memberWorks, sort),
                        auditRunning = previous.auditRunning,
                        auditReport = previous.auditReport,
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

    /**
     * 全量核对（只读）：拉取远端 pool 元数据与 post_ids，和本地 Pool 成员/内容比较。
     * 不下载、不修改成员；同步进行中时拒绝启动。
     */
    fun auditDanbooruPool() {
        val current = _state.value
        val remotePoolId = current.danbooruPoolId ?: return
        val poolId = Id.fromUuidString(poolIdText) ?: return
        if (current.auditRunning) return

        val syncTask = findLatestDanbooruPoolSyncTask(
            DownloadQueueBus.queue.value.tasks,
            remotePoolId,
        )
        if (isActivePoolSyncTask(syncTask)) {
            _state.update {
                it.copy(
                    auditReport = DanbooruPoolAuditReport(
                        poolId = poolIdText,
                        remotePoolId = remotePoolId,
                        error = "同步正在运行；完成后再进行全量核对。",
                    ),
                )
            }
            return
        }
        val engine = auditEngine
        if (engine == null) {
            _state.update {
                it.copy(
                    auditReport = DanbooruPoolAuditReport(
                        poolId = poolIdText,
                        remotePoolId = remotePoolId,
                        error = "全量核对服务不可用",
                    ),
                )
            }
            return
        }
        val siteRoot = DanbooruUrl.parseAny(current.danbooruPoolUrl.orEmpty())
            ?.siteRoot
            ?: DanbooruClient.DEFAULT_SITE_ROOT
        _state.update { it.copy(auditRunning = true, auditReport = null) }
        viewModelScope.launch {
            val report = runCatching {
                engine.audit(poolId, remotePoolId, siteRoot)
            }.getOrElse { error ->
                DanbooruPoolAuditReport(
                    poolId = poolIdText,
                    remotePoolId = remotePoolId,
                    error = "核对异常：${error.message ?: error.javaClass.simpleName}",
                )
            }
            _state.update { it.copy(auditRunning = false, auditReport = report) }
        }
    }

    fun dismissAuditReport() {
        _state.update { it.copy(auditReport = null) }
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
