package io.github.universalprogressions.nexus.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.importer.StaleRecordCleaner
import io.github.universalprogressions.nexus.importflow.DanbooruPostDownloader
import io.github.universalprogressions.nexus.importer.DanbooruMetadataBackfill
import io.github.universalprogressions.nexus.importer.layout.GalleryDirectoryMigration
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.LibraryRecovery
import io.github.universalprogressions.nexus.importer.layout.LibraryRoot
import io.github.universalprogressions.nexus.importer.layout.LibrarySidecar
import io.github.universalprogressions.nexus.importer.layout.RecoveryProblem
import io.github.universalprogressions.nexus.importer.layout.UserDataBackupFiles
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.permission.StoragePermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val STORAGE_PERMISSION_ERROR =
    "无法读取库根目录：没有「所有文件访问」权限。请在系统设置中允许 Nexus 访问所有文件。"

/** 存储页的状态。 */
data class StorageUiState(
    val loading: Boolean = true,

    // ── 库根 ─────────────────────────────────────────────
    /** 库根路径，展示用。 */
    val rootPath: String = "",
    /** 库根是否已初始化（有 `.nomedia` 与标识文件）。 */
    val rootReady: Boolean = false,
    val rootError: String? = null,

    // ── 作品清单 ─────────────────────────────────────────
    val works: List<WorkSummary> = emptyList(),
    /** 仍有成员文件落在外部（非 Nexus 可删）位置的遗留作品。 */
    val organizable: List<WorkSummary> = emptyList(),
    /** 成员文件的全部位置都由 Nexus 管理的作品数（按 location.kind 计算）。 */
    val managedWorkCount: Int = 0,
    /** 没有任何 member location 的空壳/异常作品数。 */
    val locationlessWorkCount: Int = 0,
    /** 只有 work 骨架、成员文件还没下载的 Danbooru 作品。 */
    val pendingDownloads: List<WorkSummary> = emptyList(),
    /** 正在重试下载的 work；同一时间只做一条。 */
    val downloadRetryingIds: Set<Id> = emptySet(),
    /** 最近一次重试失败的原因，按 work id。 */
    val downloadRetryErrors: Map<Id, String> = emptyMap(),
    /** 重试成功后的提示；普通刷新会清除。 */
    val downloadRetryMessage: String? = null,

    // ── 整理 ─────────────────────────────────────────────
    /** 正在整理的 work id（仅单个整理时）。 */
    val organizing: String? = null,
    /** 批量整理进行中。 */
    val batchRunning: Boolean = false,
    /** 批量进度（已完成 / 总数）。 */
    val batchProgress: Pair<Int, Int>? = null,
    /** 当前作品的文件写入进度（已完成 / 总数）。 */
    val organizeProgress: Pair<Int, Int>? = null,
    /** 整理结果，展示后清空。 */
    val organizeMessage: String? = null,

    // ── 恢复 ─────────────────────────────────────────────
    val recovering: Boolean = false,
    /** 恢复过程中的阶段文案。 */
    val recoveryPhase: String? = null,
    /** 恢复结果；非 null 时界面弹报告。 */
    val recoveryReport: RecoveryReport? = null,

    // ── Doctor ───────────────────────────────────────────
    val checking: Boolean = false,
    /** 检查结果；null 表示还没跑过。 */
    val doctorReport: DoctorChecker.Report? = null,
    val doctorError: String? = null,

    // ── Danbooru 元数据回填 ──────────────────────────────
    val backfilling: Boolean = false,
    /** 已处理 / 总数。 */
    val backfillProgress: Pair<Int, Int>? = null,
    /** 当前正在处理的作品标题。 */
    val backfillCurrent: String? = null,
    /** 上一次回填结果；非 null 时界面弹报告。 */
    val backfillReport: BackfillReport? = null,
    val backfillError: String? = null,

    // ── 无效记录 ──────────────────────────────────────────
    /** 正在盘点。 */
    val staleScanning: Boolean = false,
    /** 盘点结果；null 表示还没跑过。 */
    val staleReport: StaleRecordCleaner.Report? = null,
    /** 清理结果文案，展示后清空。 */
    val staleMessage: String? = null,

    // ── 用户数据备份 ──────────────────────────────────────
    val userBackupBusy: Boolean = false,
    val userBackupMessage: String? = null,
    val userBackupError: String? = null,
)

/**
 * 恢复报告 —— 恢复跑完之后展示给用户。
 *
 * 刻意不复用 `LibraryRecovery.RecoveryResult`：那个带着 `File` 与内部类型，
 * 直接塞进 UI state 既不好展示也不好做单元测试。
 */
data class RecoveryReport(
    val worksRecovered: Int,
    val poolsRecovered: Int = 0,
    val assetsLinked: Int,
    val unlistedCount: Int,
    val unlistedSamples: List<String>,
    /** 已去重、已格式化的「问题」描述。 */
    val problems: List<String>,
    val elapsedMillis: Long,
)

/** 「回填 Danbooru 元数据」的结果。 */
data class BackfillReport(
    val updated: Int,
    val total: Int,
    val skipped: Int,
    val failedCount: Int,
    /** 最多展示前几条失败原因。 */
    val failedSamples: List<String>,
    val elapsedMillis: Long,
)

/** 存储页对作品文件位置的分类结果。 */
internal data class LibraryStorageClassification(
    /** 仍有文件位于非 Nexus 可删位置的遗留作品。 */
    val externalWorks: List<WorkSummary>,
    /** 所有成员 location 都由 Nexus 管理的作品数。 */
    val managedWorkCount: Int,
    /** 没有任何成员 location 的作品数（空壳或待诊断）。 */
    val locationlessWorkCount: Int,
    /** 空骨架的 Danbooru 作品：可按帖子 ID 重试下载。 */
    val pendingDanbooruDownloads: List<WorkSummary>,
)

/**
 * 用成员位置的真实 [LocationKind] 给库分类 —— 不读 Work 上的人工归属。
 *
 * 只要有一个位置是外部（非 Managed/Torrent），这个作品就需要整理/检查；
 * 没有任何 location 的作品两边都不算，交给诊断卡处理。
 */
internal fun classifyLibraryStorage(
    summaries: List<WorkSummary>,
    locationKinds: Map<Id, Set<LocationKind>>,
): LibraryStorageClassification {
    val external = ArrayList<WorkSummary>()
    val pendingDownloads = ArrayList<WorkSummary>()
    var managedCount = 0
    var locationlessCount = 0
    for (summary in summaries) {
        val kinds = locationKinds[summary.id].orEmpty()
        if (kinds.any { !it.allowsFileDeletion }) external += summary
        if (kinds.isNotEmpty() && kinds.all { it.allowsFileDeletion }) managedCount++
        if (kinds.isEmpty()) locationlessCount++
        if (summary.source?.site == LibraryPath.SITE_DANBOORU && summary.memberCount == 0L) {
            pendingDownloads += summary
        }
    }
    return LibraryStorageClassification(external, managedCount, locationlessCount, pendingDownloads)
}

/**
 * 存储管理。
 *
 * 做两件事，都是**明确的用户动作**（不自动）：
 *
 * - **整理**：把就地的 work 搬进 Nexus 布局（storage-layout.md §6）；
 * - **恢复**：从磁盘的 sidecar 重建 DB（§7.1）。
 *
 * ## 为什么恢复要用户手动触发
 *
 * 恢复会读遍整个库、算所有文件的 hash，是重操作；库正常时跑它没有意义。
 * 自动跑只会在每次启动拖慢冷启动。
 */
class StorageViewModel(
    private val database: NexusDatabase,
    private val organizer: LibraryOrganizer,
    private val recovery: LibraryRecovery,
    private val doctor: DoctorChecker,
    /** 盘点 / 清理「数据库里有、磁盘上没有」的记录。 */
    private val staleCleaner: StaleRecordCleaner,
    /** 库根。由 `AppGraph.libraryRoot(context)` 给出。 */
    private val root: File,
    /** 回填 Danbooru sidecar 的 raw/md5 与 asset.md5。 */
    private val backfill: DanbooruMetadataBackfill,
    /** 取重试所需的 Danbooru post 元数据。 */
    private val danbooruClient: DanbooruClient,
    /** 与普通导入/收藏同步共用的幂等单帖下载器。 */
    private val postDownloader: DanbooruPostDownloader,
) : ViewModel() {

    private val _state = MutableStateFlow(StorageUiState(rootPath = root.absolutePath))
    val state: StateFlow<StorageUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    /** 重新读库根状态与作品清单。 */
    fun refresh(clearDownloadRetryMessage: Boolean = true) {
        viewModelScope.launch {
            _state.update {
                if (clearDownloadRetryMessage) {
                    it.copy(loading = true, downloadRetryMessage = null)
                } else {
                    it.copy(loading = true)
                }
            }

            // File.listFiles() 在部分 ROM 的未授权状态仍可能返回非 null/空数组，
            // 不能拿它当权限判断；这里必须问 Android 的 All Files Access 状态。
            val hasAllFilesAccess = StoragePermission.isGranted()
            val rootResult = if (hasAllFilesAccess) LibraryRoot.ensure(root) else null
            if (hasAllFilesAccess && rootResult?.ok == true) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        GalleryDirectoryMigration(database)
                            .migrateLegacyNhentaiDirectories(root)
                    }
                }
            }

            val (summaries, locationKinds) = withContext(Dispatchers.IO) {
                database.works.summaries() to database.works.locationKindsByWork()
            }
            val classification = classifyLibraryStorage(summaries, locationKinds)

            _state.update {
                it.copy(
                    loading = false,
                    rootReady = hasAllFilesAccess &&
                        rootResult?.ok == true &&
                        LibraryRoot.looksLikeRoot(root),
                    rootError = if (hasAllFilesAccess) {
                        rootResult?.errors?.firstOrNull()
                    } else {
                        STORAGE_PERMISSION_ERROR
                    },
                    works = summaries,
                    organizable = classification.externalWorks,
                    managedWorkCount = classification.managedWorkCount,
                    locationlessWorkCount = classification.locationlessWorkCount,
                    pendingDownloads = classification.pendingDanbooruDownloads,
                )
            }
        }
    }

    // ------------------------------------------------------------ 待下载重试

    /**
     * 重试一个只有骨架的 Danbooru 作品。
     *
     * 空 work 是持久的 pending 标记：重启/被杀/队列清空后都能再发现。
     * 重试按 work_source 的站点 id 重新取元数据，复用幂等下载器；成功后它按
     * source identity 找到原 work 并挂上成员。
     */
    fun retryPendingDownload(workId: Id) {
        val current = _state.value
        if (current.downloadRetryingIds.isNotEmpty()) return
        val summary = current.pendingDownloads.firstOrNull { it.id == workId } ?: return
        val postId = summary.source?.post?.toLongOrNull()
        if (summary.source?.site != LibraryPath.SITE_DANBOORU || postId == null) {
            _state.update {
                it.copy(
                    downloadRetryErrors = it.downloadRetryErrors +
                        (workId to "没有可用的 Danbooru post id"),
                )
            }
            return
        }

        _state.update {
            it.copy(
                downloadRetryingIds = it.downloadRetryingIds + workId,
                downloadRetryErrors = it.downloadRetryErrors - workId,
                downloadRetryMessage = null,
            )
        }
        viewModelScope.launch {
            val result = runCatching {
                val post = danbooruClient.fetchPost(
                    postId = postId,
                    siteRoot = DanbooruClient.DEFAULT_SITE_ROOT,
                )
                postDownloader.download(post, DanbooruClient.DEFAULT_SITE_ROOT)
            }
            result.fold(
                onSuccess = { failure ->
                    if (failure == null) {
                        _state.update {
                            it.copy(
                                downloadRetryingIds = it.downloadRetryingIds - workId,
                                downloadRetryMessage =
                                    "已重新下载：${summary.title}（post $postId）",
                            )
                        }
                        refresh(clearDownloadRetryMessage = false)
                    } else {
                        _state.update {
                            it.copy(
                                downloadRetryingIds = it.downloadRetryingIds - workId,
                                downloadRetryErrors = it.downloadRetryErrors + (workId to failure),
                            )
                        }
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            downloadRetryingIds = it.downloadRetryingIds - workId,
                            downloadRetryErrors = it.downloadRetryErrors + (
                                workId to "请求失败：${error.message ?: error.javaClass.simpleName}"
                            ),
                        )
                    }
                },
            )
        }
    }

    // ------------------------------------------------------------ 整理

    /**
     * 批量整理：把当前所有「就地」的作品一次搬进托管布局。
     *
     * 界面上**只有一个入口**（不逐个列出作品）：逐个整理既没有可用性
     * （作品多时要一个个点），又会让存储页白渲染几百行。
     *
     * 逐个跑、不并行 —— 写盘本来就受 I/O 限制，并行只会打爆 FUSE，
     * 而且中途失败时用户更容易看懂“卡在哪一个”。
     *
     * 单个失败**不中断**后续：最后给出「成功 N / 失败 M」的汇总，
     * 失败的会留在「可以整理」列表里，用户可以重试。
     */
    fun organizeAll() {
        val pending = _state.value.organizable
        if (pending.isEmpty()) return
        if (_state.value.organizing != null || _state.value.batchRunning) return

        viewModelScope.launch { runOrganize(pending) }
    }

    /** 共用的整理实现：单个与批量走同一条路径，只是列表长度不同。 */
    private suspend fun runOrganize(works: List<WorkSummary>) {
        val batch = works.size > 1

        _state.update {
            it.copy(
                // 单个时把 id 填上，界面靠它显示「这一行在忙」；批量时为 null
                organizing = if (batch) null else works.first().id.asUuidString(),
                batchRunning = batch,
                batchProgress = if (batch) 0 to works.size else null,
                organizeProgress = null,
                organizeMessage = null,
            )
        }

        var succeeded = 0
        val failures = mutableListOf<String>()
        // 单个时需要把原始结果给出具体描述，批量只给汇总
        var singleResult: LibraryOrganizer.Result? = null

        works.forEachIndexed { index, work ->
            val result = organizer.organize(
                workId = work.id,
                root = root,
                style = styleFor(work),
                deleteSource = false,
                onProgress = { done, total ->
                    _state.update { it.copy(organizeProgress = done to total) }
                },
            )

            if (!batch) singleResult = result

            when (result) {
                is LibraryOrganizer.Result.Success,
                is LibraryOrganizer.Result.AlreadyManaged,
                -> succeeded++

                is LibraryOrganizer.Result.PartiallyWritten,
                is LibraryOrganizer.Result.Failed,
                -> failures += "${work.title}：${describeOrganize(result)}"
            }

            if (batch) {
                _state.update { it.copy(batchProgress = index + 1 to works.size) }
            }
        }

        val message = if (!batch) {
            singleResult?.let(::describeOrganize) ?: "没有可整理的作品"
        } else if (failures.isEmpty()) {
            "已整理 $succeeded 个作品。"
        } else {
            "成功 $succeeded 个，失败 ${failures.size} 个：\n" +
                failures.take(5).joinToString("\n") { "· $it" } +
                if (failures.size > 5) "\n…… 还有 ${failures.size - 5} 个" else ""
        }

        _state.update {
            it.copy(
                organizing = null,
                batchRunning = false,
                batchProgress = null,
                organizeProgress = null,
                organizeMessage = message,
            )
        }
        refresh()
    }

    private fun describeOrganize(result: LibraryOrganizer.Result): String = when (result) {
        is LibraryOrganizer.Result.Success ->
            "已整理到 ${result.target.workDir.name}，写入 ${result.files.size} 个文件" +
                if (result.locationsMoved > 0) {
                    "，迁移 ${result.locationsMoved} 条位置记录"
                } else {
                    ""
                }

        is LibraryOrganizer.Result.AlreadyManaged ->
            "这个作品的成员文件已经在 Nexus 布局下"

        is LibraryOrganizer.Result.PartiallyWritten -> {
            val failures = result.result.failures
            "部分失败：${failures.size} 个文件没写进去（" +
                failures.joinToString("、") { it.file.name } +
                "）。库未改动，可以重试。"
        }

        is LibraryOrganizer.Result.Failed -> when (result.reason) {
            LibraryOrganizer.Reason.WorkNotFound -> "找不到这个作品"
            LibraryOrganizer.Reason.NoMembers -> "这个作品没有可用的文件"
            LibraryOrganizer.Reason.TargetExists ->
                "目标目录已存在，没有覆盖。请先清理库里的同名目录。"
            LibraryOrganizer.Reason.LocationsFailed ->
                "文件已写入，但位置迁移失败；源文件已保留，请重试。" +
                    (result.detail?.let { "（$it）" } ?: "")
            LibraryOrganizer.Reason.NewModelSyncFailed ->
                "文件已整理，但新模型或 v4 sidecar 写入失败；可以重试同步。" +
                    (result.detail?.let { "（$it）" } ?: "")
        }
    }

    fun dismissOrganizeMessage() {
        _state.update { it.copy(organizeMessage = null) }
    }

    /**
     * 从 work 的元数据推出路径风格。
     *
     * 就地的 work 可能已经有 sidecar（`GalleryImporter` 写的 `nhentai.json`），
     * 也可能没有（用户手工登记的）。能读就读，读不到就按来源给最小可用值。
     */
    private fun styleFor(work: WorkSummary): LibraryOrganizer.Style {
        val site = work.source?.site ?: LibraryPath.SITE_NHENTAI
        val post = work.source?.post ?: work.id.asUuidString()

        val text = work.sidecarPath
            ?.let { path -> runCatching { File(path).readText() }.getOrNull() }
        val sidecar = text?.let(LibrarySidecar::decodeOrNull)
        val current = text?.let(GallerySidecarV3::decodeOrNull)
        val firstSource = current?.sources?.firstOrNull()

        return LibraryOrganizer.Style(
            site = site,
            workId = post,
            kind = firstSource?.sourceKind
                ?: sidecar?.kind
                ?: if (site == LibraryPath.SITE_NHENTAI) "gallery" else "artist_post",
            artist = sidecar?.artist,
            tags = current?.sources?.flatMap { source ->
                source.tags.map {
                    LibrarySidecar.Tag(
                        name = it.rawName,
                        category = it.rawCategory ?: "general",
                    )
                }
            } ?: sidecar?.tags.orEmpty(),
            url = firstSource?.url?.takeIf { it.isNotBlank() } ?: sidecar?.url,
        )
    }

    // ------------------------------------------------------------ 恢复

    /**
     * 从磁盘重建 DB。
     *
     * **不删任何东西**，只往 DB 里补。跑完给出报告。
     */
    fun recover() {
        if (_state.value.recovering) return
        if (!StoragePermission.isGranted()) {
            _state.update { it.copy(rootReady = false, rootError = STORAGE_PERMISSION_ERROR) }
            return
        }

        viewModelScope.launch {
            _state.update {
                it.copy(recovering = true, recoveryPhase = "准备中", recoveryReport = null)
            }

            val result = recovery.recover(
                root = root,
                verifyContent = true,
                onProgress = { p ->
                    val phase = when (p.phase) {
                        LibraryRecovery.RecoveryProgress.Phase.Sidecars ->
                            "找到 ${p.sidecars} 个 sidecar，准备恢复"
                        LibraryRecovery.RecoveryProgress.Phase.Works ->
                            "恢复作品 ${p.done} / ${p.sidecars}"
                    }
                    _state.update { it.copy(recoveryPhase = phase) }
                },
            )

            _state.update {
                it.copy(
                    recovering = false,
                    recoveryPhase = null,
                    recoveryReport = RecoveryReport(
                        worksRecovered = result.worksRecovered,
                        poolsRecovered = result.poolsRecovered,
                        assetsLinked = result.assetsLinked,
                        unlistedCount = result.unlistedFiles.size,
                        unlistedSamples = result.unlistedFiles.take(5).map { f -> f.name },
                        problems = result.problems.map(::describe).distinct(),
                        elapsedMillis = result.elapsedMillis,
                    ),
                )
            }
            refresh()
        }
    }

    fun dismissRecoveryReport() {
        _state.update { it.copy(recoveryReport = null) }
    }

    /**
     * 回填 Danbooru 元数据：
     * - 重新拉每个 post 的原始 JSON → sidecar 的 `raw` / `md5`；
     * - 把 md5 写进 `asset` 表。
     *
     * 已经回填过的作品会跳过，所以中途退出后可以再点一次继续。
     * 网络请求由 [DanbooruClient] 节流（1 req/s），1000 个作品约 17–20 分钟。
     */
    fun backfillMetadata() {
        if (_state.value.backfilling) return

        viewModelScope.launch {
            _state.update {
                it.copy(
                    backfilling = true,
                    backfillProgress = 0 to 0,
                    backfillCurrent = null,
                    backfillReport = null,
                    backfillError = null,
                )
            }

            val result = runCatching {
                backfill.run { p ->
                    _state.update {
                        it.copy(
                            backfillProgress = p.done to p.total,
                            backfillCurrent = p.current.takeIf { title -> title.isNotBlank() },
                        )
                    }
                }
            }

            result.fold(
                onSuccess = { r ->
                    _state.update {
                        it.copy(
                            backfilling = false,
                            backfillProgress = null,
                            backfillCurrent = null,
                            backfillReport = BackfillReport(
                                updated = r.updated,
                                total = r.total,
                                skipped = r.skipped,
                                failedCount = r.failed.size,
                                failedSamples = r.failed.take(10),
                                elapsedMillis = r.elapsedMillis,
                            ),
                        )
                    }
                    refresh()
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            backfilling = false,
                            backfillProgress = null,
                            backfillCurrent = null,
                            backfillError = e.message ?: e.javaClass.simpleName,
                        )
                    }
                },
            )
        }
    }

    fun dismissBackfillReport() {
        _state.update { it.copy(backfillReport = null, backfillError = null) }
    }

    private fun describe(problem: RecoveryProblem): String = when (problem) {
        is RecoveryProblem.RootMissing -> "库根不存在或无法读取：${problem.path}"
        is RecoveryProblem.UnreadableSidecar -> "sidecar 无法解析：${problem.path}"
        is RecoveryProblem.WorkWithoutFiles -> "作品的文件都不在了：${problem.path}"
        is RecoveryProblem.MissingMember -> "缺少文件：${problem.path}"
        is RecoveryProblem.ContentMismatch ->
            "文件内容与 sidecar 记录不符（可能被替换过）：${problem.path}"
        is RecoveryProblem.WorkAssetConflict ->
            "Work sidecar 指向的 Asset 已被其他 Work 占用：${problem.path}"
        is RecoveryProblem.UnresolvedSourceParent ->
            "Work sidecar 的来源父引用找不到对应 Work：${problem.site}/" +
                "${problem.sourceKind}/${problem.sourceId}（${problem.sidecarPath}）"
    }

    // ------------------------------------------------------------ Doctor

    /**
     * 跑一遍一致性检查。
     *
     * **只读**，不会改任何数据。发现问题后该怎么做由用户决定
     * （通常是跑一次「从磁盘恢复」）。
     */
    // ------------------------------------------------------------ 无效记录

    /**
     * 盘点「数据库里有、磁盘上没有」的记录。
     *
     * **只读，不删**。让用户先看到有哪些，再决定清不清。
     */
    fun inspectStale() {
        if (_state.value.staleScanning) return

        viewModelScope.launch {
            _state.update { it.copy(staleScanning = true, staleMessage = null) }

            val report = withContext(Dispatchers.IO) {
                runCatching { staleCleaner.inspect() }.getOrNull()
            }

            _state.update {
                it.copy(
                    staleScanning = false,
                    staleReport = report,
                    staleMessage = if (report == null) "盘点失败" else it.staleMessage,
                )
            }
        }
    }

    /**
     * 清理盘点出来的记录。**只删 DB 行，不碰磁盘**。
     *
     * 执行时会重新算一遍，不拿旧报告当依据。
     */
    fun cleanStale() {
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                runCatching { staleCleaner.clean() }.getOrNull()
            }

            val report = withContext(Dispatchers.IO) {
                runCatching { staleCleaner.inspect() }.getOrNull()
            }

            _state.update {
                it.copy(
                    staleReport = report,
                    staleMessage = if (removed == null) {
                        "清理失败"
                    } else {
                        "已清理 " + removed + " 条记录"
                    },
                )
            }
        }
    }

    /** 关掉清理结果提示。 */
    fun dismissStaleMessage() {
        _state.update { it.copy(staleMessage = null) }
    }
    fun runDoctor() {
        if (_state.value.checking) return

        viewModelScope.launch {
            _state.update { it.copy(checking = true, doctorError = null) }

            val report: DoctorChecker.Report? = runCatching { doctor.check() }
                .onFailure { e ->
                    _state.update {
                        it.copy(
                            checking = false,
                            doctorError = "检查失败：${e.message}",
                        )
                    }
                }
                .getOrNull() ?: return@launch

            _state.update { it.copy(checking = false, doctorReport = report) }
        }
    }

    fun clearDoctorReport() {
        _state.update { it.copy(doctorReport = null) }
    }

    fun listUserBackups(): List<File> =
        UserDataBackupFiles(database, root).list()

    fun exportUserBackup() {
        if (_state.value.userBackupBusy) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    userBackupBusy = true,
                    userBackupMessage = null,
                    userBackupError = null,
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    UserDataBackupFiles(database, root).export()
                }
            }
            result.fold(
                onSuccess = { exported ->
                    _state.update {
                        it.copy(
                            userBackupBusy = false,
                            userBackupMessage = "已导出用户数据备份到：\n${exported.file.absolutePath}\n" +
                                "包含用户标签、注释、用户 artists、用户 Pool 与用户 Work 边；不包含媒体和来源元数据。",
                        )
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            userBackupBusy = false,
                            userBackupError = "导出用户备份失败：${error.message ?: error.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    fun restoreUserBackup(file: File) {
        if (_state.value.userBackupBusy) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    userBackupBusy = true,
                    userBackupMessage = null,
                    userBackupError = null,
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val files = UserDataBackupFiles(database, root)
                    files.read(file)
                    // 覆盖/合并用户层前先保存当前状态，恢复后仍可回退。
                    val safety = files.export()
                    val report = files.restore(file)
                    safety.file to report
                }
            }
            result.fold(
                onSuccess = { (safetyFile, report) ->
                    _state.update {
                        it.copy(
                            userBackupBusy = false,
                            userBackupMessage = buildString {
                                append("已从 ${file.name} 恢复用户数据。")
                                append("\n恢复前当前用户数据已自动备份到：\n")
                                append(safetyFile.absolutePath)
                                append(
                                    "\n恢复 Work ${report.restoredWorks} 条、来源 Pool " +
                                        "${report.restoredSourcePools} 条、用户 Pool " +
                                        "${report.restoredUserPools} 条。",
                                )
                                val missing = report.unresolvedWorkIds.size +
                                    report.unresolvedSourcePoolIds.size +
                                    report.unresolvedAssets.size +
                                    report.unresolvedWorkEdgeEndpoints.size
                                if (missing > 0) {
                                    append("\n有 $missing 条引用未解析，媒体/来源对象不存在，未创建新对象。")
                                }
                                if (report.skippedUserPoolIds.isNotEmpty()) {
                                    append("\n跳过用户 Pool ${report.skippedUserPoolIds.size} 个。")
                                }
                            },
                        )
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            userBackupBusy = false,
                            userBackupError = "恢复用户备份失败：${error.message ?: error.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    fun dismissUserBackupMessage() {
        _state.update { it.copy(userBackupMessage = null, userBackupError = null) }
    }
}
