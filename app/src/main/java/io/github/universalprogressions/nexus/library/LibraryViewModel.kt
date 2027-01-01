package io.github.universalprogressions.nexus.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkMember
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.importer.WorkDeleter
import io.github.universalprogressions.nexus.importer.WorkMemberDeleter
import io.github.universalprogressions.nexus.importer.WorkTagBackfill
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 库列表的状态。 */
data class LibraryUiState(
    val loading: Boolean = true,
    /**
     * 正在为新进入的筛选路由准备卡片（筛选/标签查询在 IO 线程进行）。
     * 此时库页面显示加载动画；返回同一路由且状态已匹配则不会置位。
     */
    val preparing: Boolean = false,
    /** 全部 works（未筛选）。 */
    val allWorks: List<WorkSummary> = emptyList(),
    /** 当前筛选关键词；空串表示不筛。 */
    val query: String = "",
    /**
     * 当前筛选的标签。**AND 语义**：作品必须同时带所有标签。
     *
     * 空列表 = 不按标签筛。
     */
    val tagFilters: List<String> = emptyList(),
    /**
     * 当前筛选的数据来源 key（`source?.site`，无来源用 [MANUAL_SOURCE_FILTER]）。
     *
     * 空集合 = 不按来源筛；多选之间是 **OR**（例如 Danbooru + nhentai = 并集），
     * 与标题/标签筛选整体是 AND。
     */
    val sourceFilters: Set<String> = emptySet(),
    /** 当前库里实际出现过的来源选项（从 allWorks 动态推导，含 work 数）。 */
    val sourceOptions: List<LibrarySourceOption> = emptyList(),
    /**
     * 全部库卡片（未筛选）。Danbooru 一棵关系树是一张卡，其他 work 各一张卡。
     * 供系列详情/删除查找成员使用，界面网格用 [cards]。
     */
    val allCards: List<LibraryCard> = emptyList(),
    /** 筛选并排序后的结果，界面直接用它。 */
    val cards: List<LibraryCard> = emptyList(),
    /** 当前排序方式。 */
    val sort: LibrarySort = LibrarySort.ADDED_NEWEST,
    /**
     * 库里**实际用到**的标签种类数（不是词表大小）。
     *
     * 顶栏展示用。读一次而已，不随筛选变化 —— 它描述的是「这个库有多大」，
     * 不是「这一屏有多少」。
     */
    val tagCount: Long = 0,
    val error: String? = null,

    // ── 多选 ───────────────────────────────────────────────
    /**
     * 是否处于多选模式。
     *
     * 用「模式」而不是「有选中项就算多选」：否则用户无法清空选择
     * 回到普通浏览（清空了就退出模式，会让人感觉被弹出去）。
     */
    val selecting: Boolean = false,
    /** 已选中的 work id。 */
    val selected: Set<Id> = emptySet(),
    /** 批量删除正在执行。 */
    val deleting: Boolean = false,
    /** 待确认的批量删除预演；非 null 时界面弹确认框。 */
    val pendingBatchDelete: List<PreviewItem>? = null,
    /** 待二次确认的「连文件一起删」预演。 */
    val pendingFileDelete: List<PreviewItem>? = null,
    /** 批量删除结果；非 null 时界面弹汇总。 */
    val deleteReport: BatchDeleteReport? = null,
)

private data class ReloadOutcome(
    val works: List<WorkSummary>,
    val allCards: List<LibraryCard>,
    val sourceOptions: List<LibrarySourceOption>,
    val tagCount: Long,
    val cards: List<LibraryCard>,
    val snapshot: LibraryUiState,
)

/**
 * 批量删除的结果汇总。
 *
 * 批量删时每个 work 都要单独算 plan（可能有 blockers），
 * 所以结果不是单一的「成功/失败」，而是三档：删掉的、跳过的、出错的。
 *
 * @param deleted 成功删除的 work 数量。
 * @param skipped 因为有 blocker 被跳过的，带原因。
 * @param failed 执行时出错的，带原因。
 * @param filesDeleted 实际删掉的文件/目录数。
 */
data class BatchDeleteReport(
    val deleted: Int,
    val skipped: List<SkippedWork>,
    val failed: List<SkippedWork>,
    val filesDeleted: Int,
) {
    data class SkippedWork(val title: String, val reason: String)

    val hasProblems: Boolean get() = skipped.isNotEmpty() || failed.isNotEmpty()
}

/**
 * 批量删除确认里的一行 —— **预演结果**，不是实际执行结果。
 *
 * @param willDelete 能不能删（没有 blocker）。
 * @param detail 会删什么，或为什么不能删。
 */
data class PreviewItem(
    val id: Id,
    val title: String,
    val willDelete: Boolean,
    val detail: String,
    /** 这次会删掉的文件数（含目录）。0 表示只移除记录。 */
    val fileCount: Int = 0,
    /** 抽样路径，第二次确认时给用户看「到底删哪些」。 */
    val sampleFiles: List<String> = emptyList(),
)

/** work 详情的状态。 */
data class WorkDetailUiState(
    val loading: Boolean = true,
    val summary: WorkSummary? = null,
    val members: List<WorkMember> = emptyList(),
    /** 标签名 → 分类名，已按分类排序。 */
    val tags: List<Pair<String, String>> = emptyList(),
    /** 作者关联：Danbooru artist id → 当前可用的显示名（缓存缺失时 #id）。 */
    val authors: List<Pair<Long, String>> = emptyList(),
    val error: String? = null,

    // ── 刷新 ───────────────────────────────────────────────
    /** 刷新进行中。 */
    val refreshing: Boolean = false,
    /** 刷新结果摘要；null 表示没刷过。 */
    val refreshMessage: String? = null,

    // 删除不在这里 —— 它已移到库列表的多选（见 LibraryUiState.deleteReport）。
    // 详情页的删除入口已移除：删一个作品需要先看“会删什么”，
    // 而那是批量操作更适合承担的事。
)

/**
 * 库浏览。
 *
 * ## 为什么用 `load()` 而不是 `Flow`
 *
 * 库在当前规模下（几十到几百个 work）一次读全量完全够用，
 * 而 SQLDelight 的 `asFlow()` 需要 `coroutines-extensions` 并处理查询失效通知。
 * 等数据量真的上来了再换不迟。
 *
 * 代价：导入完成后必须显式 `reload()`，否则列表是旧的。
 */
class LibraryViewModel(
    private val database: NexusDatabase,
    private val refresher: WorkRefresher,
    private val deleter: WorkDeleter,
    /** 删作品里的单张图片（查看器里的「删除本页」）。 */
    private val memberDeleter: WorkMemberDeleter,
) : ViewModel() {

    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private val _detail = MutableStateFlow(WorkDetailUiState())
    val detail: StateFlow<WorkDetailUiState> = _detail.asStateFlow()

    /**
     * 查看器当前的关系树序列（DFS 先序）。
     *
     * 没有关系或只有自己时也只是单元素列表，查看器按 size > 1 判断后仍用库顺序。
     * 每次 [openWork] 重新计算 —— 关系补全/删除后不需要手动失效，下一次打开就是新树。
     */
    private val _viewerSequence = MutableStateFlow<List<Id>?>(null)
    val viewerSequence: StateFlow<List<Id>?> = _viewerSequence.asStateFlow()

    /** 递增的请求号，防止慢的旧 openWork 覆盖用户刚打开的新 work。 */
    private var openWorkRequest = 0

    /** 当前确认框对应的待删 work。选中的可能是系列卡，删除时已展开成成员 work。 */
    private var pendingDeleteIds: List<Id> = emptyList()

    /**
     * 打开作品时补全词表缺失的标签（来源标签）。
     *
     * 早期导入会把词表里没有的标签丢掉；磁盘上仍保留原始 sidecar，
     * 所以能在打开时离线补——见 [WorkTagBackfill]。
     */
    private val tagBackfill by lazy { WorkTagBackfill(database) }

    init {
        reload()
    }

    /** 重新读库。导入完成后调用。 */
    fun reload() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val snapshot = _state.value

            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    // 一次读齐：作品列表 + 全部父子边 + 标签种类数（顶栏要显示）。
                    // 卡片分组（虚拟系列）完全从 work + work_edge 推导，不落库。
                    // 新模型里已经有 Pool 的旧 Work 只是迁移投影：Work 搜索不再展示它们，
                    // 它们由 Pool 搜索/详情承载。旧 Work 行仍保留给写入和更新路径。
                    val poolIds = database.pools.allIds()
                    val works = database.works.summaries()
                        .filterNot { it.id in poolIds }
                    val workIds = works.mapTo(hashSetOf()) { it.id }
                    val edges = database.works.allEdges().filter {
                        it.parentId in workIds && it.childId in workIds
                    }
                    val allCards = LibraryCards.build(works, edges)
                    val tagCount = database.db.searchQueries.countUsedTags().executeAsOne()
                    val options = librarySourceOptions(works)
                    val updated = snapshot.copy(
                        allWorks = works,
                        allCards = allCards,
                        sourceOptions = options,
                        tagCount = tagCount,
                    )
                    // 筛选查询也放到 IO；否则进入过滤库时首帧之后会在主线程重新算一遍。
                    val cards = viewCards(updated)
                    ReloadOutcome(
                        works = works,
                        allCards = allCards,
                        sourceOptions = options,
                        tagCount = tagCount,
                        cards = cards,
                        snapshot = snapshot,
                    )
                }
            }

            outcome.fold(
                onSuccess = { result ->
                    _state.update { current ->
                        val sameView = current.query == result.snapshot.query &&
                            current.tagFilters == result.snapshot.tagFilters &&
                            current.sourceFilters == result.snapshot.sourceFilters &&
                            current.sort == result.snapshot.sort
                        val updated = current.copy(
                            loading = false,
                            allWorks = result.works,
                            allCards = result.allCards,
                            sourceOptions = result.sourceOptions,
                            tagCount = result.tagCount,
                            error = null,
                        )
                        if (sameView) {
                            updated.copy(cards = result.cards, preparing = false)
                        } else {
                            // 筛选已改变：旧快照的 cards 不能覆盖新的准备结果。
                            updated
                        }
                    }
                },
                onFailure = { e ->
                    // message 对某些 SQLite 异常是 null，把类型也带上，
                    // 否则用户（和我们）只能看到“读取库失败：null”。
                    val detail = e.message?.takeIf { it.isNotBlank() }
                        ?: e.cause?.message?.takeIf { it.isNotBlank() }
                        ?: "（无详细信息）"
                    _state.update {
                        it.copy(
                            loading = false,
                            error = "读取库失败：${e.javaClass.simpleName}\n$detail",
                        )
                    }
                },
            )
        }
    }

    /**
     * 进入一个库路由时调用：筛选变化时立刻进入 preparing（UI 播放加载动画），
     * 在 IO 线程算出卡片后再展示。筛选已匹配则直接返回（从作品返回不重播动画）。
     */
    fun prepareRoute(
        tagFilters: List<String>,
        sourceFilters: Set<String>,
        query: String = "",
    ) {
        val nextTags = tagFilters.distinct()
        val nextQuery = query.trim()
        val current = _state.value
        if (
            current.query == nextQuery &&
            current.tagFilters == nextTags &&
            current.sourceFilters == sourceFilters
        ) {
            return
        }
        val snapshot = current.copy(
            query = nextQuery,
            tagFilters = nextTags,
            sourceFilters = sourceFilters,
            preparing = true,
            error = null,
        )
        _state.update { snapshot }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { viewCards(snapshot) }
            }
            outcome.fold(
                onSuccess = { cards ->
                    _state.update { now ->
                        val stillSame = now.query == snapshot.query &&
                            now.tagFilters == snapshot.tagFilters &&
                            now.sourceFilters == snapshot.sourceFilters
                        if (stillSame) {
                            now.copy(cards = cards, preparing = false, error = null)
                        } else {
                            now
                        }
                    }
                },
                onFailure = { e ->
                    _state.update { now ->
                        val stillSame = now.query == snapshot.query &&
                            now.tagFilters == snapshot.tagFilters &&
                            now.sourceFilters == snapshot.sourceFilters
                        if (stillSame) {
                            now.copy(
                                preparing = false,
                                error = "筛选失败：${e.javaClass.simpleName}: ${e.message ?: ""}",
                            )
                        } else {
                            now
                        }
                    }
                },
            )
        }
    }

    // ------------------------------------------------------------------ 多选

    /**
     * 进入多选模式，并把 [first] 作为第一个选中项。
     *
     * 从长按触发：用户长按那一张，那一张就该被选中 —— Android 惯例。
     */
    fun startSelecting(first: Id) {
        _state.update { it.copy(selecting = true, selected = setOf(first)) }
    }

    /** 退出多选，清空选择。 */
    fun stopSelecting() {
        _state.update { it.copy(selecting = false, selected = emptySet()) }
    }

    /**
     * 切换某一项的选中状态。
     *
     * 只在多选模式下生效 —— 普通模式下点卡片是进详情，不是选中。
     */
    fun toggleSelected(id: Id) {
        _state.update { current ->
            if (!current.selecting) return@update current
            val next = if (id in current.selected) {
                current.selected - id
            } else {
                current.selected + id
            }
            current.copy(selected = next)
        }
    }

    /** 全选当前**筛选后**的列表。 */
    fun selectAll() {
        _state.update { current ->
            if (!current.selecting) return@update current
            current.copy(selected = current.cards.map { it.key }.toSet())
        }
    }

    /** 取消全选（但留在多选模式）。 */
    fun clearSelection() {
        _state.update { it.copy(selected = emptySet()) }
    }

    /** 把选中的库卡片展开成实际要删的 work（系列卡 = 全部成员）。 */
    private fun selectedWorkIds(state: LibraryUiState): List<Id> =
        state.selected.flatMap { key ->
            state.allCards.firstOrNull { it.key == key }?.members?.map { it.id }
                ?: listOf(key)
        }.distinct()

    /**
     * 批量删除选中的 work。
     *
     * ## 为什么逐个 plan + 逐个执行
     *
     * `WorkDeleter.plan()` 是**单个 work** 的预演，而且可能返回 blockers
     * （目录里有不属于这个 work 的文件）。批量时不能因为一个被阻止就全放弃 ——
     * 那样用户得先手动清一个目录再来一次。
     *
     * 策略：能删的删；有 blocker 的**跳过并记录原因**；执行出错的也记录。
     * 最后给一份汇总，用户自己判断要不要手动处理被跳过的。
     */
    fun deleteSelected() {
        val state = _state.value
        if (state.deleting || state.selected.isEmpty()) return

        requestDelete(selectedWorkIds(state))
    }

    /**
     * 请求删除一组 work（系列详情里的单张/多选，或库页面选中的卡片展开后的 work）。
     *
     * 第一阶段只算预演，弹确认框；不删任何东西。默认动作永远是「只从库中移除」。
     */
    fun requestDelete(workIds: List<Id>) {
        val state = _state.value
        if (state.deleting || workIds.isEmpty()) return
        val ids = workIds.distinct()
        pendingDeleteIds = ids

        // 注意这里 **不删文件**：默认动作永远是「只从库中移除」。
        viewModelScope.launch {
            val preview = buildPreview(
                ids = ids,
                works = _state.value.allWorks,
                includeFiles = false,
            )
            _state.update { it.copy(pendingBatchDelete = preview) }
        }
    }

    /** 用户取消批量删除。 */
    fun cancelBatchDelete() {
        pendingDeleteIds = emptyList()
        _state.update { it.copy(pendingBatchDelete = null) }
    }

    /**
     * 用户在第一个对话框里选了「同时删除文件」→ 准备**第二次确认**。
     *
     * 这里重新算一遍计划（这次带上 `includeFiles`），因为第一次的口径是
     * 「只移除记录」，两边数字不一样，不能让用户看着旧数字点头。
     */
    fun prepareFileDelete() {
        val state = _state.value
        if (state.deleting || pendingDeleteIds.isEmpty()) return

        viewModelScope.launch {
            val preview = buildPreview(
                ids = pendingDeleteIds,
                works = _state.value.allWorks,
                includeFiles = true,
            )
            // 一个都删不了就别弹第二次确认了，空对话框只会让人困惑。
            if (preview.none { it.willDelete }) return@launch
            _state.update { it.copy(pendingBatchDelete = null, pendingFileDelete = preview) }
        }
    }

    /** 用户取消「删除文件」。 */
    fun cancelFileDelete() {
        pendingDeleteIds = emptyList()
        _state.update { it.copy(pendingFileDelete = null) }
    }

    /** 算出预演列表。[includeFiles] 决定 Original 的作品要不要连文件一起删。 */
    private suspend fun buildPreview(
        ids: List<Id>,
        works: List<WorkSummary>,
        includeFiles: Boolean,
    ): List<PreviewItem> = withContext(Dispatchers.IO) {
        val titles = works.associate { it.id to it.title }

        ids.map { id ->
            val title = titles[id]?.ifBlank { "（无标题）" } ?: id.asUuidString()
            val plan = runCatching { deleter.plan(id, includeFiles) }.getOrNull()

            when {
                plan == null -> PreviewItem(
                    id = id,
                    title = title,
                    willDelete = false,
                    detail = "找不到这个作品",
                )

                !plan.canDelete -> PreviewItem(
                    id = id,
                    title = title,
                    willDelete = false,
                    detail = plan.blockers.joinToString("；") { it.describe() },
                )

                else -> PreviewItem(
                    id = id,
                    title = title,
                    willDelete = true,
                    detail = describePlan(plan),
                    fileCount = plan.files.size + plan.folders.size,
                    sampleFiles = plan.files.take(5).map { it.absolutePath },
                )
            }
        }
    }

    /**
     * 用户确认后真正执行。
     *
     * 预演到执行之间状态可能变化，所以这里**重新 plan** 一次，
     * 不直接拿预演结果去执行。
     */
    fun confirmBatchDelete(includeFiles: Boolean = false) {
        val state = _state.value
        if (state.deleting || pendingDeleteIds.isEmpty()) return
        val ids = pendingDeleteIds

        viewModelScope.launch {
            _state.update {
                it.copy(
                    deleting = true,
                    pendingBatchDelete = null,
                    pendingFileDelete = null,
                )
            }

            val titles = state.allWorks.associate { it.id to it.title }

            var deleted = 0
            var filesDeleted = 0
            val skipped = mutableListOf<BatchDeleteReport.SkippedWork>()
            val failed = mutableListOf<BatchDeleteReport.SkippedWork>()

            withContext(Dispatchers.IO) {
                ids.forEach { id ->
                    val title = titles[id]?.ifBlank { "（无标题）" } ?: id.asUuidString()

                    val plan = runCatching { deleter.plan(id, includeFiles) }.getOrNull()
                    if (plan == null) {
                        failed += BatchDeleteReport.SkippedWork(title, "找不到这个作品")
                        return@forEach
                    }

                    if (!plan.canDelete) {
                        val reason = plan.blockers.joinToString("；") { it.describe() }
                        skipped += BatchDeleteReport.SkippedWork(title, reason)
                        return@forEach
                    }

                    runCatching { deleter.execute(plan) }.fold(
                        onSuccess = { r ->
                            deleted++
                            filesDeleted += r.deletedFolders + r.deletedFiles
                            if (r.errors.isNotEmpty()) {
                                failed += BatchDeleteReport.SkippedWork(
                                    title,
                                    r.errors.joinToString("；"),
                                )
                            }
                        },
                        onFailure = { e ->
                            failed += BatchDeleteReport.SkippedWork(
                                title,
                                e.message ?: e.javaClass.simpleName,
                            )
                        },
                    )
                }
            }

            _state.update {
                it.copy(
                    deleting = false,
                    selecting = false,
                    selected = emptySet(),
                    deleteReport = BatchDeleteReport(
                        deleted = deleted,
                        skipped = skipped,
                        failed = failed,
                        filesDeleted = filesDeleted,
                    ),
                )
            }
            pendingDeleteIds = emptyList()
            reload()
        }
    }

    /** 关闭批量删除结果。 */
    fun dismissDeleteReport() {
        _state.update { it.copy(deleteReport = null) }
    }

    /** 一句话说清一个删除计划会删什么。 */
    private fun describePlan(plan: WorkDeleter.Plan): String = when {
        plan.folders.isNotEmpty() ->
            "删除整个目录（${plan.folders.size} 个）"

        plan.files.isNotEmpty() ->
            "删除 ${plan.files.size} 个文件，目录保留"

        else ->
            "只从库中移除（文件不动）"
    }

    /** 按标题关键词筛选（本地筛，数据量小）。 */
    fun onQueryChange(query: String) {
        _state.update { current ->
            val next = current.copy(query = query)
            next.copy(cards = viewCards(next))
        }
    }

    /** 设置标签筛选（AND）。传空列表取消。 */
    fun setTagFilters(tagNames: List<String>) {
        _state.update { current ->
            val next = current.copy(tagFilters = tagNames)
            next.copy(cards = viewCards(next))
        }
    }

    /** 设置来源筛选；空集合取消。来源之间是 OR。 */
    fun setSourceFilters(sourceKeys: Set<String>) {
        _state.update { current ->
            val next = current.copy(sourceFilters = sourceKeys)
            next.copy(cards = viewCards(next))
        }
    }

    /**
     * 一次应用整组搜索条件（搜索浮层的「应用」按钮）。
     *
     * 标题和标签一起提交、只触发一次筛选；不再每点一个标签就查一次库。
     */
    fun applySearch(
        query: String,
        tagNames: List<String>,
        sourceFilters: Set<String> = emptySet(),
    ) {
        _state.update { current ->
            val next = current.copy(
                query = query.trim(),
                tagFilters = tagNames.distinct(),
                sourceFilters = sourceFilters,
            )
            next.copy(cards = viewCards(next))
        }
    }

    /** 切换库页面排序方式。 */
    fun setSort(sort: LibrarySort) {
        _state.update { current ->
            val next = current.copy(sort = sort)
            next.copy(cards = viewCards(next))
        }
    }

    /** 在筛选里加/去一个标签。 */
    fun toggleTagFilter(tagName: String) {
        val current = _state.value.tagFilters
        setTagFilters(
            if (tagName in current) current - tagName else current + tagName,
        )
    }

    /**
     * 应用筛选。
     *
     * 标题筛选在前端做 —— 库量小，没必要每次敲一个字都查库。
     * 标签筛选交给数据库（点击触发，频率低）。
     */
    private fun applyFilters(
        works: List<WorkSummary>,
        query: String,
        tagFilters: List<String>,
        sourceFilters: Set<String>,
    ): List<WorkSummary> {
        var result = works

        if (query.isNotBlank()) {
            val q = query.trim()
            result = result.filter { it.title.contains(q, ignoreCase = true) }
        }

        if (tagFilters.isNotEmpty()) {
            // idsWithAllTags 返回 null 表示不筛，这里已经排除了空列表，
            // 所以 null 只可能是内部异常，保守当空集处理。
            val ids = runCatching { database.works.idsWithAllTags(tagFilters) }
                .getOrNull() ?: emptySet()
            result = result.filter { it.id in ids }
        }

        if (sourceFilters.isNotEmpty()) {
            // 多选来源是并集（OR）；标题/标签条件在上面已经过滤，整体是 AND。
            result = result.filter { work ->
                librarySourceKeys(work).any { key -> key in sourceFilters }
            }
        }

        return result
    }

    /**
     * 从完整的卡片列表算出当前可见的卡片：
     * 先按 work 级筛选得到命中集合，再保留有成员命中的系列并在卡片上记下命中的成员，
     * 最后按 [LibraryUiState.sort] 排序。
     */
    private fun viewCards(state: LibraryUiState): List<LibraryCard> {
        val filterActive = state.query.isNotBlank() ||
            state.tagFilters.isNotEmpty() ||
            state.sourceFilters.isNotEmpty()
        val matchingIds = if (filterActive) {
            applyFilters(state.allWorks, state.query, state.tagFilters, state.sourceFilters)
                .mapTo(hashSetOf()) { it.id }
        } else {
            emptySet()
        }
        return LibraryCards.view(
            cards = state.allCards,
            matchingWorkIds = matchingIds,
            filterActive = filterActive,
            sort = state.sort,
        )
    }

    // ------------------------------------------------------------------ 扫描

    // ------------------------------------------------------------------ 刷新作品

    /**
     * 刷新当前打开的作品：只重扫它的目录，把磁盘变化同步回来。
     *
     * ## 为什么不扫全盘
     *
     * 实测 `/storage/emulated/0` 上有 2.5 万个媒体文件，全盘首次扫描要好几分钟；
     * 而且产出的只是无归属的 asset —— 没有 work、没有标签，用户用不了。
     *
     * 一本漫画的边界只有用户知道，所以库的构成由**导入**决定，
     * 扫描只维护**已有内容**。
     */
    fun refreshCurrentWork() {
        val current = _detail.value
        val summary = current.summary ?: return
        if (current.refreshing) return

        viewModelScope.launch {
            _detail.update { it.copy(refreshing = true, refreshMessage = null) }

            val paths = current.members.map { it.assetId.asUuidString() to it.path }
            val outcome = runCatching { refresher.refresh(paths) }

            if (outcome.isFailure) {
                val e = outcome.exceptionOrNull()
                _detail.update {
                    it.copy(
                        refreshing = false,
                        refreshMessage = "刷新失败：${e?.javaClass?.simpleName}: ${e?.message}",
                    )
                }
                return@launch
            }

            val result = outcome.getOrThrow()

            // 重新读数据（location 可能变了），但**不重建整个 state** ——
            // 重建会把刚算出来的 refreshMessage 冲掉。
            val reloaded = withContext(Dispatchers.IO) {
                runCatching {
                    database.works.members(summary.id) to database.works.tags(summary.id)
                        .map { (name, category) -> name to category.wireName }
                }
            }

            _detail.update { current2 ->
                val (members, tags) = reloaded.getOrDefault(current2.members to current2.tags)
                current2.copy(
                    refreshing = false,
                    refreshMessage = result.summary,
                    members = members,
                    tags = tags,
                )
            }
        }
    }

    // ------------------------------------------------------------------ 删除

    // 单条删除的三个方法（requestDelete / cancelDelete / confirmDelete）已移除 ——
    // 删除统一走库列表的多选（见 deleteSelected）。
    //
    // 保留 `deleter` 依赖：批量删除仍然用它。

    /** 关掉刷新结果提示。 */
    fun dismissRefreshMessage() {
        _detail.update { it.copy(refreshMessage = null) }
    }

    /** 标签前缀补全：只返回**确实被用过**的标签。 */
    suspend fun suggestTags(prefix: String, limit: Long = 10): List<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                database.db.searchQueries
                    .selectUsedTagPrefix(prefix, limit)
                    .executeAsList()
                    .map { it.name }
            }.getOrDefault(emptyList())
        }

    /**
     * 打开一个 work 的详情。
     *
     * @param keepMessage 保留当前的刷新提示。
     *   刷新完需要重读数据，但不能把刚算出来的「已刷新 N 项」冲掉。
     */
    /**
     * 删掉当前作品里的一页（查看器的「删除本页」）。
     *
     * 刷新策略：删完重新 openWork —— 页列表、封面、成员数全是从这里来的，
     * 不重读的话查看器还显示着已经不存在的页。
     */
    fun deleteMember(workId: Id, assetId: Id) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { memberDeleter.delete(workId, assetId) }.getOrNull()
            }
            // 失败也要重开：文件可能已经没了，界面该反映真实状态。
            openWork(workId)
            if (result == null || !result.deleted) {
                _detail.update {
                    it.copy(error = result?.reason ?: "删除这一页失败")
                }
            }
            reload()
        }
    }
    fun openWork(id: Id, keepMessage: Boolean = false) {
        val request = ++openWorkRequest
        viewModelScope.launch {
            val previousMessage = if (keepMessage) _detail.value.refreshMessage else null
            _detail.value = WorkDetailUiState(loading = true, refreshMessage = previousMessage)

            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val summaries = database.works.summaries()
                    val summary = summaries.firstOrNull { it.id == id }
                    // 打开时顺手补全历史导入丢掉的标签（只写缺失项）。
                    if (summary != null) {
                        runCatching { tagBackfill.backfill(id) }
                    }
                    val members = database.works.members(id)
                    val tags = database.works.tags(id)
                        .map { (name, category) -> name to category.wireName }
                    val authors = database.artists.workArtists(id).map { relation ->
                        relation.artistId to (
                            database.artists.find(relation.artistId)?.name
                                ?: "#${relation.artistId}"
                            )
                    }
                    OpenWorkData(
                        summary = summary,
                        members = members,
                        tags = tags,
                        authors = authors,
                        sequence = DanbooruTreeOrder.sequence(
                            current = id,
                            works = summaries,
                            edges = database.works.allEdges(),
                        ),
                    )
                }
            }

            // 用户已经在慢请求期间点了别的 work：这次结果作废。
            if (request != openWorkRequest) return@launch

            outcome.fold(
                onSuccess = { data ->
                    _detail.value = WorkDetailUiState(
                        loading = false,
                        summary = data.summary,
                        members = data.members,
                        tags = data.tags,
                        authors = data.authors,
                        error = if (data.summary == null) "这个作品已不存在" else null,
                        // 重读数据不应冲掉刷新提示
                        refreshMessage = previousMessage,
                    )
                    _viewerSequence.value = data.sequence
                },
                onFailure = { e ->
                    val detail = e.message?.takeIf { it.isNotBlank() }
                        ?: e.cause?.message?.takeIf { it.isNotBlank() }
                        ?: "（无详细信息）"
                    _detail.value = WorkDetailUiState(
                        loading = false,
                        error = "读取详情失败：${e.javaClass.simpleName}\n$detail",
                    )
                    _viewerSequence.value = null
                },
            )
        }
    }

    private data class OpenWorkData(
        val summary: WorkSummary?,
        val members: List<WorkMember>,
        val tags: List<Pair<String, String>>,
        val authors: List<Pair<Long, String>>,
        val sequence: List<Id>?,
    )

    /** 关闭详情，回到列表。 */
    fun closeWork() {
        _detail.value = WorkDetailUiState()
    }

}
