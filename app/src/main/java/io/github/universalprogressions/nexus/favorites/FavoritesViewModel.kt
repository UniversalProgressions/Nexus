package io.github.universalprogressions.nexus.favorites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.database.TagRepository
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.database.WorkRepository
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.importer.favorites.FavoriteBackup
import io.github.universalprogressions.nexus.importer.favorites.FavoriteProblem
import io.github.universalprogressions.nexus.importer.favorites.FavoriteRecord
import io.github.universalprogressions.nexus.importer.favorites.FavoriteStore
import io.github.universalprogressions.nexus.metadata.TagSyncService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

data class FavoritesUiState(
    val loading: Boolean = true,
    val records: List<FavoriteRecord> = emptyList(),
    val problems: List<FavoriteProblem> = emptyList(),
    val error: String? = null,
    /** 收藏 id → 本地最新匹配作品的封面缓存（含“无匹配”的 null 结果）。 */
    val thumbnailSlots: Map<String, FavoriteThumbnailSlot> = emptyMap(),
    /** 生成这些缩略图时的库写入 revision；库变了旧 slot 自动失效。 */
    val thumbnailRevision: Long? = null,
)

data class FavoriteThumbnailSlot(
    /** 对应的 `site + query`；记录被编辑后旧 slot 不匹配。 */
    val key: String,
    /** null 表示已查过但没有本地匹配/封面。 */
    val thumbnail: FavoriteThumbnail?,
)

data class FavoriteSaveState(
    val saving: Boolean = false,
    val error: String? = null,
)

data class BackupActionResult(
    val success: Boolean,
    val message: String,
)

data class FavoriteSyncStatus(
    val running: Boolean = false,
    val fetched: Int = 0,
    val total: Int = 0,
    val done: Int = 0,
    val downloaded: Int = 0,
    val failed: Int = 0,
    val error: String? = null,
)

class FavoritesViewModel(
    private val store: FavoriteStore,
    /** 本地词表优先；快照里没有的新标签再走 [client] 的 `/tags.json`。 */
    private val tagRepository: TagRepository? = null,
    private val client: DanbooruClient? = null,
    private val tagSync: TagSyncService? = null,
    private val auditEngine: FavoriteAuditEngine? = null,
    private val workRepository: WorkRepository? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(FavoritesUiState())
    val state: StateFlow<FavoritesUiState> = _state.asStateFlow()

    private val _saveState = MutableStateFlow(FavoriteSaveState())
    val saveState: StateFlow<FavoriteSaveState> = _saveState.asStateFlow()

    private val _backupResult = MutableStateFlow<BackupActionResult?>(null)
    val backupResult: StateFlow<BackupActionResult?> = _backupResult.asStateFlow()

    val syncStates: StateFlow<Map<String, FavoriteSyncStatus>> = FavoriteSyncBus.states

    private val _auditRunningId = MutableStateFlow<String?>(null)
    val auditRunningId: StateFlow<String?> = _auditRunningId.asStateFlow()

    private val _auditReport = MutableStateFlow<FavoriteAuditReport?>(null)
    val auditReport: StateFlow<FavoriteAuditReport?> = _auditReport.asStateFlow()

    private var reloadJob: Job? = null
    /** 仅主线程改；防止同一收藏的缩略图被重复并发请求。 */
    private val thumbnailLoadingKeys = mutableSetOf<String>()
    private var thumbnailSummaries: List<WorkSummary>? = null
    private var thumbnailSummariesRevision: Long? = null
    /** 可见卡片的缩略图查询串行执行；首次 summaries 也只会加载一遍。 */
    private val thumbnailQueryMutex = Mutex()

    init {
        reload()
    }

    fun reload() {
        reloadJob?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        reloadJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.scan() } }
            result.onSuccess { scan ->
                val revision = withContext(Dispatchers.IO) {
                    runCatching { workRepository?.changeRevision() }.getOrNull()
                }
                val previous = _state.value
                val sameRevision = revision != null &&
                    revision == previous.thumbnailRevision
                val keptSlots = if (sameRevision) {
                    previous.thumbnailSlots.filter { (favoriteId, slot) ->
                        val record = scan.records.firstOrNull { it.meta.id == favoriteId }
                        record != null && favoriteThumbnailKey(record) == slot.key
                    }
                } else {
                    emptyMap()
                }
                _state.value = FavoritesUiState(
                    loading = false,
                    records = scan.records,
                    problems = scan.problems,
                    thumbnailSlots = keptSlots,
                    thumbnailRevision = revision,
                )
                resolveMissingCategories(scan.records)
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        loading = false,
                        error = error.message ?: "读取收藏失败",
                    )
                }
            }
        }
    }

    /**
     * 只为实际出现在屏幕上的收藏解析缩略图。
     *
     * 结果（含无匹配的 null）按 `favorite id + query/site + 库 revision` 缓存；
     * 同一卡片滚出再滚回、切回收藏页都直接命中缓存，不再查询。
     * 无网络请求；只用本地索引 + 内存里的 summaries 快照。
     */
    fun ensureThumbnail(favoriteId: String) {
        val repository = workRepository ?: return
        val current = _state.value
        val revision = current.thumbnailRevision ?: return
        val record = current.records.firstOrNull { it.meta.id == favoriteId } ?: return
        val key = favoriteThumbnailKey(record)
        if (current.thumbnailSlots[favoriteId]?.key == key) return
        val loadingKey = "$favoriteId\u0000$key\u0000$revision"
        if (!thumbnailLoadingKeys.add(loadingKey)) return

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    thumbnailQueryMutex.withLock {
                        val summaries = thumbnailSummaries
                            ?.takeIf { thumbnailSummariesRevision == revision }
                            ?: repository.summaries().also { fresh ->
                                if (revision >= (thumbnailSummariesRevision ?: Long.MIN_VALUE)) {
                                    thumbnailSummaries = fresh
                                    thumbnailSummariesRevision = revision
                                }
                            }
                        val resolved = resolveFavoriteThumbnails(
                            records = listOf(record),
                            summaries = summaries,
                            idsByTagSet = { tagSets -> repository.idsByAllTagSets(tagSets) },
                        )
                        resolved[favoriteId]
                    }
                }
            }
            thumbnailLoadingKeys.remove(loadingKey)
            val thumbnail = result.getOrNull()
            if (result.isFailure) return@launch
            _state.update { state ->
                val live = state.records.firstOrNull { it.meta.id == favoriteId }
                if (live == null ||
                    state.thumbnailRevision != revision ||
                    favoriteThumbnailKey(live) != key
                ) {
                    state
                } else {
                    state.copy(
                        thumbnailSlots = state.thumbnailSlots +
                            (favoriteId to FavoriteThumbnailSlot(key, thumbnail)),
                    )
                }
            }
        }
    }

    /**
     * 列表先出来，再为缺少分类的关键词补徽标（单标签和复合查询都覆盖）。
     *
     * - 每个派生关键词独立解析：`-comic` 查 `comic`，`~tag` 查 `tag`；
     * - 本地词表命中就立即写入；否则查询 Danbooru `/tags.json`；
     * - 分类只是缓存，写回 meta.json 时不动 updatedAt / sync；
     * - 网络失败不显示错误（列表仍可用），下次 reload 再补。
     */
    private suspend fun resolveMissingCategories(records: List<FavoriteRecord>) {
        val resolved = mutableMapOf<String, TagCategory?>()
        for (record in records) {
            val categories = record.meta.keywordCategories.toMutableMap()
            for (tag in record.meta.tagLookupNames()) {
                if (categories.containsKey(tag)) continue
                val category = resolved.getOrPut(tag) { resolveTagCategory(tag) } ?: continue
                categories[tag] = category.wireName
                val updated = withContext(Dispatchers.IO) {
                    runCatching { store.setKeywordCategories(record.meta.id, categories.toMap()) }
                        .getOrNull()
                } ?: continue
                _state.update { current ->
                    current.copy(
                        records = current.records.map {
                            if (it.meta.id == updated.meta.id) updated else it
                        },
                    )
                }
            }
        }
    }

    private suspend fun resolveTagCategory(tag: String): TagCategory? {
        tagRepository?.let { repository ->
            val local = withContext(Dispatchers.IO) {
                runCatching { repository.resolve(tag)?.category }.getOrNull()
            }
            if (local != null && local != TagCategory.Unknown) return local
        }
        tagSync?.let { sync ->
            val resolved = withContext(Dispatchers.IO) {
                runCatching { sync.resolveSavedQuery(tag) }.getOrNull()
            }
            if (resolved != null && resolved.category != TagCategory.Unknown) {
                return resolved.category
            }
        }
        val remote = runCatching { client?.fetchTag(tag) }.getOrNull() ?: return null
        return TagCategory.fromCode(remote.category).takeIf { it != TagCategory.Unknown }
    }

    /**
     * 新建（[id] == null）或更新。关键词由查询派生；只有保存成功才清空保存状态。
     */
    fun save(
        id: String?,
        title: String,
        query: String,
        note: String,
        onSaved: () -> Unit,
    ) {
        if (_saveState.value.saving) return
        if (query.isBlank()) {
            _saveState.value = FavoriteSaveState(error = "查询不能为空")
            return
        }
        _saveState.value = FavoriteSaveState(saving = true)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val keywords = FavoriteStore.keywordsFromQuery(query)
                    if (id == null) {
                        store.create(title, query, keywords, note)
                    } else {
                        store.update(id, title, query, keywords, note)
                    }
                }
            }
            result.onSuccess {
                _saveState.value = FavoriteSaveState()
                reload()
                onSaved()
            }.onFailure {
                _saveState.value = FavoriteSaveState(error = it.message ?: "保存失败")
            }
        }
    }

    fun clearSaveState() {
        _saveState.value = FavoriteSaveState()
    }

    fun dismissAuditReport() {
        _auditReport.value = null
    }

    /**
     * 全量核对（只读）：不下载、不删除、不标坏。同一时间只允许一个核对；
     * 同步或另一个核对进行中时拒绝启动。
     */
    fun audit(id: String) {
        if (_auditRunningId.value != null) return
        if (FavoriteSyncBus.states.value.values.any { it.running }) {
            _auditReport.value = FavoriteAuditReport(
                favoriteId = id,
                error = "同步正在运行；完成后再进行全量核对。",
            )
            return
        }
        val engine = auditEngine
        if (engine == null) {
            _auditReport.value = FavoriteAuditReport(id, error = "全量核对服务不可用")
            return
        }
        _auditRunningId.value = id
        viewModelScope.launch {
            val report = runCatching { engine.audit(id) }.getOrElse { error ->
                FavoriteAuditReport(
                    favoriteId = id,
                    error = "核对异常：${error.message ?: error.javaClass.simpleName}",
                )
            }
            _auditRunningId.value = null
            _auditReport.value = report
            reload()
        }
    }

    fun dismissBackupResult() {
        _backupResult.value = null
    }

    fun reportBackupError(message: String) {
        _backupResult.value = BackupActionResult(false, message)
    }

    /** 可供导入的备份文件，最新的在前。 */
    fun listBackupFiles(): List<File> =
        runCatching {
            File(store.libraryRoot, "backups")
                .listFiles { file -> file.isFile && file.name.startsWith("favorites-") && file.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
        }.getOrDefault(emptyList())

    fun restoreBackupFile(file: File) {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        if (text == null) {
            reportBackupError("无法读取备份文件：${file.name}")
            return
        }
        restoreBackup(text)
    }

    /**
     * 导出所有有效收藏到库根 `backups/favorites-<UTC时间>.json`。
     * 只含查询与描述，不含已下载媒体、账号或 API key。
     */
    fun exportBackup() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val scan = store.scan()
                    val now = Instant.now()
                    val dir = File(store.libraryRoot, "backups")
                    if (!dir.isDirectory && !dir.mkdirs()) {
                        error("无法创建备份目录 ${dir.absolutePath}")
                    }
                    val stamp = now.toString().replace(":", "").replace("-", "")
                    var file = File(dir, "favorites-$stamp.json")
                    var suffix = 2
                    while (file.exists()) {
                        file = File(dir, "favorites-$stamp-${suffix++}.json")
                    }
                    val tmp = File(dir, file.name + ".part")
                    tmp.writeText(FavoriteBackup.encode(scan.records, now), Charsets.UTF_8)
                    if (!tmp.renameTo(file)) {
                        val text = tmp.readText(Charsets.UTF_8)
                        tmp.delete()
                        file.writeText(text, Charsets.UTF_8)
                    }
                    buildString {
                        append("已导出 ${scan.records.size} 条收藏（查询、描述、分类缓存和同步状态）到：\n")
                        append(file.absolutePath)
                        append("\n不包含已下载的图片/视频，也不包含 Danbooru 账号凭据。")
                        if (scan.problems.isNotEmpty()) {
                            append("\n另有 ${scan.problems.size} 条损坏的收藏未导出。")
                        }
                    }
                }
            }
            _backupResult.value = result.fold(
                onSuccess = { BackupActionResult(true, it) },
                onFailure = { BackupActionResult(false, "导出失败：${it.message ?: it.javaClass.simpleName}") },
            )
        }
    }

    /** 从 JSON 备份恢复；只补缺失 id，不覆盖已有收藏。 */
    fun restoreBackup(text: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val records = FavoriteBackup.decode(text)
                    var added = 0
                    var skipped = 0
                    for (record in records) {
                        if (store.importIfAbsent(record)) added++ else skipped++
                    }
                    "已导入 $added 条收藏，跳过 $skipped 条已存在的收藏。"
                }
            }
            _backupResult.value = result.fold(
                onSuccess = { BackupActionResult(true, it) },
                onFailure = { BackupActionResult(false, "导入失败：${it.message ?: it.javaClass.simpleName}") },
            )
            reload()
        }
    }

    fun delete(id: String) {
        FavoriteSyncBus.remove(id)
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { store.delete(id) } }
            reload()
        }
    }
}
