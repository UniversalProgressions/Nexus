package io.github.universalprogressions.nexus.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.importer.StaleRecordCleaner
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.LibraryRecovery
import io.github.universalprogressions.nexus.importer.layout.LibraryRoot
import io.github.universalprogressions.nexus.importer.layout.LibrarySidecar
import io.github.universalprogressions.nexus.importer.layout.RecoveryProblem
import io.github.universalprogressions.nexus.model.Ownership
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
    /** 处于「就地」状态、可以整理的。 */
    val organizable: List<WorkSummary> = emptyList(),
    /** 已托管的。 */
    val managed: List<WorkSummary> = emptyList(),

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

    // ── 无效记录 ──────────────────────────────────────────
    /** 正在盘点。 */
    val staleScanning: Boolean = false,
    /** 盘点结果；null 表示还没跑过。 */
    val staleReport: StaleRecordCleaner.Report? = null,
    /** 清理结果文案，展示后清空。 */
    val staleMessage: String? = null,
)

/**
 * 恢复报告 —— 恢复跑完之后展示给用户。
 *
 * 刻意不复用 `LibraryRecovery.RecoveryResult`：那个带着 `File` 与内部类型，
 * 直接塞进 UI state 既不好展示也不好做单元测试。
 */
data class RecoveryReport(
    val worksRecovered: Int,
    val assetsLinked: Int,
    val unlistedCount: Int,
    val unlistedSamples: List<String>,
    /** 已去重、已格式化的「问题」描述。 */
    val problems: List<String>,
    val elapsedMillis: Long,
)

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
) : ViewModel() {

    private val _state = MutableStateFlow(StorageUiState(rootPath = root.absolutePath))
    val state: StateFlow<StorageUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    /** 重新读库根状态与作品清单。 */
    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }

            val rootResult = LibraryRoot.ensure(root)

            val summaries = withContext(Dispatchers.IO) { database.works.summaries() }

            _state.update {
                it.copy(
                    loading = false,
                    rootReady = rootResult.ok && LibraryRoot.looksLikeRoot(root),
                    rootError = rootResult.errors.firstOrNull(),
                    works = summaries,
                    organizable = summaries.filter { s -> s.ownership == Ownership.Original },
                    managed = summaries.filter { s -> s.ownership == Ownership.Managed },
                )
            }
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
            "这个作品已经在托管中"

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

        val sidecar = work.sidecarPath
            ?.let { path -> runCatching { File(path).readText() }.getOrNull() }
            ?.let(LibrarySidecar::decodeOrNull)

        return LibraryOrganizer.Style(
            site = site,
            workId = post,
            kind = sidecar?.kind
                ?: if (site == LibraryPath.SITE_NHENTAI) "gallery" else "artist_post",
            artist = sidecar?.artist,
            tags = sidecar?.tags.orEmpty(),
            url = sidecar?.url,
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

    private fun describe(problem: RecoveryProblem): String = when (problem) {
        is RecoveryProblem.RootMissing -> "库根不存在：${problem.path}"
        is RecoveryProblem.UnreadableSidecar -> "sidecar 无法解析：${problem.path}"
        is RecoveryProblem.WorkWithoutFiles -> "作品的文件都不在了：${problem.path}"
        is RecoveryProblem.MissingMember -> "缺少文件：${problem.path}"
        is RecoveryProblem.ContentMismatch ->
            "文件内容与 sidecar 记录不符（可能被替换过）：${problem.path}"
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
}
