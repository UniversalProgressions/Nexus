package io.github.universalprogressions.nexus

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.universalprogressions.nexus.collect.CollectScreen
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.authors.AuthorDetailScreen
import io.github.universalprogressions.nexus.authors.AuthorDetailViewModel
import io.github.universalprogressions.nexus.authors.AuthorMatchScreen
import io.github.universalprogressions.nexus.authors.AuthorMatchViewModel
import io.github.universalprogressions.nexus.authors.AuthorsScreen
import io.github.universalprogressions.nexus.authors.AuthorsViewModel
import io.github.universalprogressions.nexus.favorites.FavoriteEditScreen
import io.github.universalprogressions.nexus.favorites.FavoriteAuditEngine
import io.github.universalprogressions.nexus.favorites.FavoritesScreen
import io.github.universalprogressions.nexus.favorites.FavoritesViewModel
import io.github.universalprogressions.nexus.favorites.favoriteLibraryFilter
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.WorkMemberDeleter
import io.github.universalprogressions.nexus.importer.StaleRecordCleaner
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.importer.favorites.FavoriteStore
import io.github.universalprogressions.nexus.importflow.DanbooruImportScreen
import io.github.universalprogressions.nexus.importflow.DanbooruImportViewModel
import io.github.universalprogressions.nexus.importflow.DanbooruPostDownloader
import io.github.universalprogressions.nexus.importflow.ImportHomeScreen
import io.github.universalprogressions.nexus.importflow.ImportQueueStore
import io.github.universalprogressions.nexus.importflow.ImportScreen
import io.github.universalprogressions.nexus.importflow.ImportViewModel
import io.github.universalprogressions.nexus.importflow.LocalImportScreen
import io.github.universalprogressions.nexus.importflow.LocalImportViewModel
import io.github.universalprogressions.nexus.importer.layout.LocalImportService
import io.github.universalprogressions.nexus.importflow.NhentaiDirectScreen
import io.github.universalprogressions.nexus.importflow.NhentaiDirectViewModel
import io.github.universalprogressions.nexus.importflow.PixivDirectScreen
import io.github.universalprogressions.nexus.importflow.PixivDirectViewModel
import io.github.universalprogressions.nexus.download.DownloadQueueBus
import io.github.universalprogressions.nexus.download.DownloadQueueService
import io.github.universalprogressions.nexus.download.DownloadQueueScreen
import io.github.universalprogressions.nexus.download.DownloadQueueViewModel
import io.github.universalprogressions.nexus.download.TaskPayloads
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import io.github.universalprogressions.nexus.importflow.SourceAttachService
import io.github.universalprogressions.nexus.importer.NhentaiPoolImporter
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.importflow.EhentaiDirectScreen
import io.github.universalprogressions.nexus.importflow.EhentaiDirectViewModel
import io.github.universalprogressions.nexus.library.LibraryScreen
import io.github.universalprogressions.nexus.library.LibraryViewModel
import io.github.universalprogressions.nexus.library.AssetLibraryScreen
import io.github.universalprogressions.nexus.library.AssetLibraryViewModel
import io.github.universalprogressions.nexus.library.LibraryMode
import io.github.universalprogressions.nexus.library.PoolLibraryScreen
import io.github.universalprogressions.nexus.library.PoolLibraryViewModel
import io.github.universalprogressions.nexus.library.PoolDetailScreen
import io.github.universalprogressions.nexus.library.PoolDetailViewModel
import io.github.universalprogressions.nexus.library.PageViewerScreen
import io.github.universalprogressions.nexus.library.SeriesDetailScreen
import io.github.universalprogressions.nexus.library.ViewerNavigation
import io.github.universalprogressions.nexus.library.WorkDetailScreen
import io.github.universalprogressions.nexus.library.toMetadataUi
import io.github.universalprogressions.nexus.pixiv.PixivUrl
import io.github.universalprogressions.nexus.metadata.TagSyncService
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.selfcheck.AndroidSelfCheckDriver
import io.github.universalprogressions.nexus.selfcheck.FirstLaunchStore
import io.github.universalprogressions.nexus.selfcheck.SelfCheckScreen
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.universalprogressions.nexus.selfcheck.SelfCheckViewModel
import io.github.universalprogressions.nexus.storage.StorageScreen
import io.github.universalprogressions.nexus.storage.StorageViewModel
import io.github.universalprogressions.nexus.ui.AppBottomBar
import io.github.universalprogressions.nexus.ui.AppTab
import io.github.universalprogressions.nexus.ui.route
import io.github.universalprogressions.nexus.ui.statusOf
import io.github.universalprogressions.nexus.ui.tabOf

/**
 * 应用根。
 *
 * ## 导航
 *
 * 一个 [RouteStack] 加一个 `when`。四个屏幕不值得引入 Navigation 3
 * （graph、序列化、deep link 的复杂度远超收益）。
 *
 * 栈的意义在于：从详情页点标签跳到「筛选后的库」，返回能回到详情页，
 * 而不是退出应用。单路由表达不了这个。
 */
@Composable
fun NexusAppRoot(
    /** 来自外部的一次性启动意图（目前只有悬浮窗）。null 表示正常启动。 */
    launchIntent: LaunchIntent? = null,
    /** 意图已处理，告诉调用方可以清掉了。 */
    onLaunchHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val firstLaunch = remember { FirstLaunchStore(context) }

    var selfCheckDone by rememberSaveable { mutableStateOf(firstLaunch.isSelfCheckDone()) }

    if (!selfCheckDone) {
        val vm: SelfCheckViewModel = viewModel {
            SelfCheckViewModel(AndroidSelfCheckDriver(context, firstLaunch))
        }
        SelfCheckScreen(vm = vm, onPassed = { selfCheckDone = true })
        return
    }

    var stack by rememberSaveable(stateSaver = RouteStackSaver) {
        mutableStateOf(RouteStack.ROOT)
    }

    /**
     * 查看器切到相邻 work 时的入场方向：
     * +1 = 下一个 work（从右滑入），-1 = 上一个 work（从左滑入），0 = 首次进入/返回。
     * 方向只由导航动作决定，不再用「库卡片位置」和「关系树位置」比较。
     */
    var viewerEnterDirection by remember { mutableStateOf(0) }
    LaunchedEffect(stack.current) {
        // 离开查看器后清掉上一次的方向，避免从标签筛选库返回查看器时重播动画。
        if (stack.current !is Route.Viewer) viewerEnterDirection = 0
    }

    // 按路由保存每一屏的 `rememberSaveable` 状态（列表滚动位置、搜索框开合…）。
    //
    // 不加这个，从作品返回库会**跳回列表顶部**：`when (current)` 只组合当前路由，
    // 离开库时 `LibraryScreen` 整个被拆掉，它内部的 `LazyGridState` 也跟着丢了。
    // 用 `SaveableStateHolder` 把状态挂在路由 key 上，回来时原样恢复。
    val screenState = rememberSaveableStateHolder()
    // 每个过滤库页面（按完整 route encode 区分）持有自己的滚动状态。
    // 不从 rememberSaveable 的恢复时机碰运气：离开库进查看器再返回时，必须回到原位置。
    val libraryGridStates = remember { mutableMapOf<String, LazyGridState>() }

    // ── 处理启动意图 ────────────────────────────────────────
    //
    // 放在 selfCheck 之后：自检是前提，没通过之前什么也做不了。
    // 处理完立刻回调，避免重组时重复跳转。
    LaunchedEffect(launchIntent) {
        when (launchIntent) {
            is LaunchIntent.OpenDanbooruImport -> {
                stack = stack.push(Route.DanbooruImport(launchIntent.url))
                onLaunchHandled()
            }

            is LaunchIntent.OpenCollect -> {
                stack = stack.push(Route.Collect(launchIntent.url))
                onLaunchHandled()
            }

            is LaunchIntent.OpenNhentaiDownload -> {
                stack = stack.push(Route.NhentaiDirect(launchIntent.url))
                onLaunchHandled()
            }

            null -> Unit
        }
    }

    val libraryVm: LibraryViewModel = viewModel {
        LibraryViewModel(
            database = AppGraph.database(context),
            refresher = AppGraph.workRefresher(context),
            deleter = AppGraph.workDeleter(context),
            memberDeleter = WorkMemberDeleter(AppGraph.database(context)),
        )
    }

    val poolLibraryVm: PoolLibraryViewModel = viewModel {
        PoolLibraryViewModel(AppGraph.database(context))
    }
    val assetLibraryVm: AssetLibraryViewModel = viewModel {
        AssetLibraryViewModel(
            database = AppGraph.database(context),
            libraryRoot = AppGraph.libraryRoot(context),
        )
    }

    val favoritesVm: FavoritesViewModel = viewModel {
        val favoriteStore = FavoriteStore(AppGraph.libraryRoot(context))
        val favoritesClient = AppGraph.danbooruClient()
        FavoritesViewModel(
            store = favoriteStore,
            tagRepository = AppGraph.database(context).tags,
            client = favoritesClient,
            tagSync = TagSyncService(AppGraph.database(context), favoritesClient),
            auditEngine = FavoriteAuditEngine(
                store = favoriteStore,
                client = favoritesClient,
                postImporter = DanbooruPostImporter(
                    database = AppGraph.database(context),
                    deviceId = AppGraph.DEVICE_ID,
                    rootId = AppGraph.ROOT_ID,
                ),
            ),
            workRepository = AppGraph.database(context).works,
        )
    }

    // ── 导入任务（全局共享一份）────────────────────────────────
    //
    // 三处共用**同一个** VM：
    //   - 采集页发起导入（发起后不跳页，留在原地继续浏览）
    //   - 底栏显示「任务 N」
    //   - 导入页显示进度与结果
    //
    // 放在 `Route.DanbooruImport` 分支里的话，只有那一屏看得见它 ——
    // 采集页就无法「发起但不跳转」。
    val danbooruVm: DanbooruImportViewModel = viewModel {
        DanbooruImportViewModel(
            context = context,
            fetcher = AppGraph.danbooruTreeFetcher(),
        )
    }
    val importQueue by danbooruVm.queue.collectAsStateWithLifecycle()
    val unifiedQueue by DownloadQueueBus.queue.collectAsStateWithLifecycle()
    val unifiedActiveCount = unifiedQueue.tasks.count {
        it.status == io.github.universalprogressions.nexus.queue.TaskStatus.Running ||
            it.status == io.github.universalprogressions.nexus.queue.TaskStatus.Queued ||
            it.status == io.github.universalprogressions.nexus.queue.TaskStatus.Paused
    }
    // 排队中 + 正在跑的，都算「在做」—— 底栏和采集页按钮都用它
    val importRunning = importQueue.any { it.isActive }

    // 有任务结束就让库刷新，否则得手动切一次标签才看到新内容。
    // 用 VM 的计数器而不是从队列里数 —— 成功的任务会被移出队列，数不到了。
    val finishedCount by danbooruVm.finishedCount.collectAsStateWithLifecycle()
    LaunchedEffect(finishedCount) {
        if (finishedCount > 0) libraryVm.reload()
    }

    // 启动后台影子迁移：旧 Work 保留，新 Pool/Work v4 sidecar 补齐；阻塞或失败可重试。
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            AppGraph.runWorkPoolShadowMigrationIfNeeded(context)
        }
        libraryVm.reload()
        poolLibraryVm.reload()
        assetLibraryVm.reload()
    }

    // 统一的返回处理：先看栈能不能退，退不了才交还给系统。
    BackHandler(enabled = stack.canGoBack) {
        stack.pop()?.let { stack = it }
    }

    // ── 底部导航 ─────────────────────────────────────────────
    //
    // 标签页是**横向**的：切过去不叠栈，而是重置成「库 + 目标页」。
    // 这样从任何标签页返回都回到库，而不是退回到上一个标签。
    val currentTab = tabOf(stack.current)
    val libraryBase = stack.entries.firstOrNull() as? Route.Library ?: Route.Library()
    val openLibraryMode: (LibraryMode) -> Unit = { mode ->
        stack = when (mode) {
            LibraryMode.Work -> RouteStack(listOf(libraryBase))
            LibraryMode.Pool -> RouteStack(listOf(libraryBase, Route.Pools))
            LibraryMode.Assets -> RouteStack(listOf(libraryBase, Route.Assets))
        }
    }
    val onSelectTab: (AppTab) -> Unit = { tab ->
        val base = stack.entries.firstOrNull() as? Route.Library ?: Route.Library()
        val target = tab.route()
        stack = if (target == null) {
            RouteStack(listOf(base))
        } else {
            RouteStack(listOf(base, target))
        }
    }
    val bottomStatus = remember(stack.current, unifiedActiveCount) {
        val root = AppGraph.libraryRoot(context)
        statusOf(
            backgroundTasks = unifiedActiveCount,
            hasAllFilesPermission = Environment.isExternalStorageManager(),
            freeBytes = runCatching { root.usableSpace }.getOrDefault(0L),
        )
    }
    val bottomBar: @Composable () -> Unit = {
        AppBottomBar(current = currentTab, onSelect = onSelectTab, status = bottomStatus)
    }

    // 从库卡片 / 系列成员 / 作品详情点击后的统一入口：
    // 单图 work 直接进查看器；多页 work（如 nhentai）先看详情网格。
    val openWorkFromLibrary: (WorkSummary) -> Unit = { work ->
        libraryVm.openWork(work.id)
        val showsSingleImage = work.memberCount == 1L && work.coverPath != null
        if (showsSingleImage) {
            viewerEnterDirection = 0
            stack = stack.push(Route.Viewer(work.id.asUuidString(), page = 0))
        } else {
            stack = stack.push(Route.Detail(work.id.asUuidString()))
        }
    }

    // Danbooru pool 的更新同步复用统一队列里的 Danbooru 导入任务：
    // 重新拉取当前 pool，只补下载本地缺失/不完整的 post，全部成功后更新 Pool 顺序与 sidecar。
    val syncDanbooruPool: (String) -> Unit = { url ->
        DownloadQueueService.enqueue(
            context.applicationContext,
            TaskPayloads.danbooruImportTask(url, TreeScope.Single),
        )
    }

    when (val current = stack.current) {
    is Route.Library -> screenState.SaveableStateProvider(current.encode()) {
      val gridState = libraryGridStates.getOrPut(current.encode()) { LazyGridState() }
      LibraryRoute(
                route = current,
                libraryVm = libraryVm,
                onOpenWork = openWorkFromLibrary,
                onOpenSeries = { rootId ->
                    stack = stack.push(Route.Series(rootId.asUuidString()))
                },
                onImport = { stack = stack.push(Route.Import) },
                onOpenFavorites = { stack = stack.push(Route.Favorites) },
                onOpenAuthors = { stack = stack.push(Route.Authors) },
                onOpenPools = { openLibraryMode(LibraryMode.Pool) },
                onOpenAssets = { openLibraryMode(LibraryMode.Assets) },
                onSaveFavoriteQuery = { query ->
                    stack = stack.push(Route.FavoriteEdit(id = null, presetQuery = query))
                },
                bottomBar = bottomBar,
                onFiltersChanged = { tags, sources ->
                    // 换筛选是横向移动，替换栈顶而不是入栈 ——
                    // 否则用户要连按两次返回。
                    stack = stack.replaceTop(
                        current.copy(tagFilters = tags, sourceFilters = sources.sorted()),
                    )
                },
                onOpenTag = { tag ->
                    // 在库列表里点一个**已经筛选的**标签，把它从筛选里去掉
                    // （或加上）。这样多选不用另开界面。
                    val next = if (tag in current.tagFilters) {
                        current.tagFilters - tag
                    } else {
                        current.tagFilters + tag
                    }
                    libraryVm.prepareRoute(next, current.sourceFilters.toSet())
                    stack = stack.replaceTop(current.copy(tagFilters = next))
                },
        onOpenSource = { key ->
                    val selected = current.sourceFilters.toSet()
                    val next = if (key in selected) selected - key else selected + key
                    libraryVm.prepareRoute(current.tagFilters, next)
                    stack = stack.replaceTop(current.copy(sourceFilters = next.sorted()))
        },
        gridState = gridState,
      )
        }

        Route.Pools -> screenState.SaveableStateProvider(current.encode()) {
            PoolLibraryScreen(
                vm = poolLibraryVm,
                onSelectMode = openLibraryMode,
                onOpenPool = { poolId ->
                    stack = stack.push(Route.PoolDetail(poolId.asUuidString()))
                },
                bottomBar = bottomBar,
            )
        }

        Route.Assets -> screenState.SaveableStateProvider(current.encode()) {
            AssetLibraryScreen(
                vm = assetLibraryVm,
                onSelectMode = openLibraryMode,
                bottomBar = bottomBar,
            )
        }

        is Route.PoolDetail -> {
            val poolDetailVm: PoolDetailViewModel = viewModel(key = "pool-detail:${current.poolId}") {
                PoolDetailViewModel(
                    database = AppGraph.database(context),
                    poolIdText = current.poolId,
                    libraryRoot = AppGraph.libraryRoot(context),
                    auditEngine = AppGraph.danbooruPoolAuditEngine(context),
                )
            }
            screenState.SaveableStateProvider(current.encode()) {
                PoolDetailScreen(
                    vm = poolDetailVm,
                    onBack = { stack.pop()?.let { stack = it } },
                    onDeleted = { stack.pop()?.let { stack = it } },
                    onOpenMember = { index ->
                        stack = stack.push(Route.PoolViewer(current.poolId, index))
                    },
                    onSyncDanbooruPool = syncDanbooruPool,
                    onRetryDanbooruPoolSync = { taskId ->
                        DownloadQueueService.retryTask(context.applicationContext, taskId)
                    },
                )
            }
        }

        is Route.PoolViewer -> {
            val poolDetailVm: PoolDetailViewModel = viewModel(key = "pool-detail:${current.poolId}") {
                PoolDetailViewModel(
                    database = AppGraph.database(context),
                    poolIdText = current.poolId,
                    libraryRoot = AppGraph.libraryRoot(context),
                    auditEngine = AppGraph.danbooruPoolAuditEngine(context),
                )
            }
            val poolState by poolDetailVm.state.collectAsStateWithLifecycle()
            val detail by libraryVm.detail.collectAsStateWithLifecycle()
            var pageIndex by remember(current.poolId) { mutableStateOf(current.index) }
            val currentWork = poolState.members.getOrNull(pageIndex)
                ?.let { asset -> poolState.memberWorks[asset.id] }
            // 当前 Pool 成员若有对应 Work，复用库页查看器同一套 Work 详情加载，
            // 这样底部「元数据」里的来源、标签等信息与从库页打开完全一致。
            LaunchedEffect(pageIndex, poolState.pool?.id, currentWork?.id) {
                if (currentWork != null) libraryVm.openWork(currentWork.id)
            }
            if (poolState.pool == null) {
                Text(poolState.error ?: "正在打开…")
            } else {
                val metadata = currentWork?.let { work ->
                    if (detail.summary?.id == work.id) detail.toMetadataUi() else null
                }
                PageViewerScreen(
                    paths = poolState.members.map { it.path },
                    pageAssetIds = poolState.members.map { it.id },
                    initialIndex = current.index,
                    onBack = { stack.pop()?.let { stack = it } },
                    onPageChanged = { pageIndex = it },
                    workKey = "pool:${current.poolId}",
                    contentReady = true,
                    metadata = metadata,
                    showMetadataButton = currentWork != null,
                    onOpenTag = { tag ->
                        libraryVm.prepareRoute(listOf(tag), emptySet())
                        stack = stack.push(Route.Library(tagFilters = listOf(tag)))
                    },
                )
            }
        }

        Route.Favorites -> screenState.SaveableStateProvider(current.encode()) { FavoritesScreen(
            vm = favoritesVm,
            onBack = { stack.pop()?.let { stack = it } },
            onOpenFavorite = { id -> stack = stack.push(Route.FavoriteEdit(id)) },
            onOpenLibrary = { query ->
                val filter = favoriteLibraryFilter(query)
                if (filter != null) {
                    // 立即进入带加载动画的过滤库路由；筛选计算在 IO 线程完成。
                    libraryVm.prepareRoute(filter.tagFilters, filter.sourceFilters.toSet())
                    stack = stack.push(
                        Route.Library(
                            tagFilters = filter.tagFilters,
                            sourceFilters = filter.sourceFilters,
                        ),
                    )
                }
            },
            onCreate = { stack = stack.push(Route.FavoriteEdit(null)) },
        ) }

        Route.Authors -> screenState.SaveableStateProvider(current.encode()) {
            val authorsVm: AuthorsViewModel = viewModel { AuthorsViewModel(context) }
            LaunchedEffect(Unit) { authorsVm.reload() }
            AuthorsScreen(
                vm = authorsVm,
                onBack = { stack.pop()?.let { stack = it } },
                onOpenAuthor = { artistId -> stack = stack.push(Route.Author(artistId)) },
                bottomBar = bottomBar,
            )
        }

        is Route.Author -> screenState.SaveableStateProvider(current.encode()) {
            val authorVm: AuthorDetailViewModel = viewModel(key = "author-${current.artistId}") {
                AuthorDetailViewModel(context, current.artistId)
            }
            LaunchedEffect(current.artistId) { authorVm.reload() }
            AuthorDetailScreen(
                vm = authorVm,
                artistId = current.artistId,
                onBack = { stack.pop()?.let { stack = it } },
                onOpenWork = { workId ->
                    libraryVm.openWork(workId)
                    stack = stack.push(Route.Detail(workId.asUuidString()))
                },
                bottomBar = bottomBar,
            )
        }

        is Route.AuthorMatch -> screenState.SaveableStateProvider(current.encode()) {
            val workId = Id.fromUuidString(current.workId)
            if (workId == null) {
                LaunchedEffect(current.workId) { stack = stack.pop() ?: stack }
            } else {
                val matchVm: AuthorMatchViewModel = viewModel(key = "author-match-${current.workId}") {
                    AuthorMatchViewModel(context, workId)
                }
                val close = {
                    libraryVm.openWork(workId)
                    stack.pop()?.let { stack = it } ?: Unit
                }
                AuthorMatchScreen(
                    vm = matchVm,
                    onBack = close,
                    onBound = close,
                )
            }
        }

        is Route.FavoriteEdit -> screenState.SaveableStateProvider(current.encode()) {
            FavoriteEditScreen(
                vm = favoritesVm,
                recordId = current.id,
                presetQuery = current.presetQuery,
                onOpenCollect = { url -> stack = stack.push(Route.Collect(presetUrl = url)) },
                onBack = { stack.pop()?.let { stack = it } },
            )
        }

        Route.ImportHome -> screenState.SaveableStateProvider(current.encode()) { ImportHomeScreen(
            onLocalImport = { stack = stack.push(Route.Import) },
            onLocalMediaImport = { stack = stack.push(Route.LocalImport) },
            onDanbooruImport = { stack = stack.push(Route.DanbooruImport()) },
            onNhentaiDirect = { stack = stack.push(Route.NhentaiDirect()) },
            onEhentaiDirect = { stack = stack.push(Route.EhentaiDirect) },
            onPixivDirect = { stack = stack.push(Route.PixivDirect()) },
            onDownloadQueue = { stack = stack.push(Route.DownloadQueue) },
            bottomBar = bottomBar,
        ) }

        Route.DownloadQueue -> screenState.SaveableStateProvider(current.encode()) {
            val queueVm: DownloadQueueViewModel = viewModel { DownloadQueueViewModel(context) }
            DownloadQueueScreen(
                vm = queueVm,
                onBack = { stack.pop()?.let { stack = it } },
                bottomBar = bottomBar,
            )
        }

        Route.Import -> screenState.SaveableStateProvider(current.encode()) {
            val importVm: ImportViewModel = viewModel {
                ImportViewModel(
                    browser = AppGraph.browser(),
                    importer = NhentaiPoolImporter(
                        database = AppGraph.database(context),
                        hasher = Sha256Hasher(),
                        deviceId = AppGraph.DEVICE_ID,
                        rootId = AppGraph.ROOT_ID,
                    ),
                    organizer = PoolGalleryOrganizer(AppGraph.database(context)),
                    root = AppGraph.libraryRoot(context),
                )
            }
            ResumeEffect { importVm.refreshPermission() }

            ImportScreen(
                vm = importVm,
                onFinished = {
                    libraryVm.reload()
                    // 导入完成回库列表，清掉中间层级
                    stack = stack.resetToRoot()
                },
                bottomBar = bottomBar,
            )
        }

        Route.LocalImport -> screenState.SaveableStateProvider(current.encode()) {
            val localImportVm: LocalImportViewModel = viewModel {
                LocalImportViewModel(
                    browser = AppGraph.browser(),
                    service = LocalImportService(
                        database = AppGraph.database(context),
                        hasher = Sha256Hasher(),
                    ),
                    root = AppGraph.libraryRoot(context),
                )
            }
            ResumeEffect { localImportVm.refreshPermission() }

            LocalImportScreen(
                vm = localImportVm,
                onFinished = {
                    libraryVm.reload()
                    poolLibraryVm.reload()
                    assetLibraryVm.reload()
                    stack = stack.resetToRoot()
                },
                bottomBar = bottomBar,
            )
        }

        is Route.NhentaiDirect -> screenState.SaveableStateProvider(current.encode()) {
            val directVm: NhentaiDirectViewModel = viewModel {
                NhentaiDirectViewModel(
                    context = context,
                    client = AppGraph.nhentaiClient(),
                )
            }
            LaunchedEffect(current.presetUrl) {
                if (current.presetUrl.isNotBlank()) directVm.presetUrl(current.presetUrl)
            }
            NhentaiDirectScreen(
                vm = directVm,
                onBack = { stack.pop()?.let { stack = it } },
                onFinished = {
                    libraryVm.reload()
                    stack = stack.resetToRoot()
                },
                bottomBar = bottomBar,
            )
        }

        Route.EhentaiDirect -> screenState.SaveableStateProvider(current.encode()) {
            val ehentaiVm: EhentaiDirectViewModel = viewModel {
                EhentaiDirectViewModel(
                    context = context,
                    client = AppGraph.ehentaiClient(),
                )
            }
            EhentaiDirectScreen(
                vm = ehentaiVm,
                onBack = { stack.pop()?.let { stack = it } },
                onFinished = {
                    libraryVm.reload()
                    stack = stack.resetToRoot()
                },
                bottomBar = bottomBar,
            )
        }

        is Route.PixivDirect -> screenState.SaveableStateProvider(current.encode()) {
            // 每个作品路由单独一份状态：否则从另一个 post 进入时会共享 URL/task，
            // 上一个任务的进度会在下一次队列广播前残留在新页面上。
            val pixivVm: PixivDirectViewModel = viewModel(key = "pixiv-direct:${current.presetUrl}") {
                PixivDirectViewModel(context)
            }
            LaunchedEffect(current.presetUrl) {
                if (current.presetUrl.isNotBlank()) pixivVm.presetUrl(current.presetUrl)
            }
            PixivDirectScreen(
                vm = pixivVm,
                onBack = { stack.pop()?.let { stack = it } },
                onFinished = {
                    libraryVm.reload()
                    stack = stack.resetToRoot()
                },
                onOpenQueue = { stack = stack.push(Route.DownloadQueue) },
                bottomBar = bottomBar,
            )
        }

        is Route.DanbooruImport -> screenState.SaveableStateProvider(current.encode()) {
            // VM 在顶层共享（见上），这里只负责按路由把链接灌进去。
            //
            // 预填链接：从悬浮窗进来时带上剪贴板里的 URL，用户不用再粘。
            //
            // 从采集页的「导入」菜单进来时会带 scope + autoStart：
            // 带链接且要求自动开始时直接入队（分享、悬浮窗那条路）。
            // 采集页现在是**自己入队**的，不走这条。
            LaunchedEffect(current.presetUrl, current.scope, current.autoStart) {
                if (current.autoStart && current.presetUrl.isNotBlank()) {
                    danbooruVm.enqueue(current.presetUrl, current.scope)
                }
            }

            DanbooruImportScreen(
                vm = danbooruVm,
                onBack = { stack.pop()?.let { stack = it } },
                onFinished = {
                    libraryVm.reload()
                    stack = stack.resetToRoot()
                },
                presetUrl = current.presetUrl,
                onSaveFavoriteQuery = { query ->
                    stack = stack.push(Route.FavoriteEdit(id = null, presetQuery = query))
                },
                bottomBar = bottomBar,
            )
        }

        is Route.Collect -> screenState.SaveableStateProvider(current.encode()) { CollectScreen(
            presetUrl = current.presetUrl,
            onOpenImport = { url, scope ->
                // **入队**，不是立刻下载：用户可以连着排好几条，
                // 队列在后台串行跑，页面不阻塞。
                danbooruVm.enqueue(url, scope)
            },
            // 画集 / 搜索页：跳到下载页，那边的 LaunchedEffect 会自动预览数量。
            onOpenCollectionImport = { url ->
                stack = stack.push(Route.DanbooruImport(url))
            },
            onOpenDirectDownload = { url ->
                if (PixivUrl.parse(url) != null) {
                    stack = stack.push(Route.PixivDirect(url))
                } else {
                    stack = stack.push(Route.NhentaiDirect(url))
                }
            },
            queuedCount = unifiedActiveCount,
            bottomBar = bottomBar,
        ) }

        Route.Storage -> screenState.SaveableStateProvider(current.encode()) {
            val storageVm: StorageViewModel = viewModel {
                val storageClient = AppGraph.danbooruClient()
                StorageViewModel(
                    database = AppGraph.database(context),
                    organizer = AppGraph.libraryOrganizer(context),
                    recovery = AppGraph.libraryRecovery(context),
                    doctor = AppGraph.doctorChecker(context),
                    staleCleaner = StaleRecordCleaner(AppGraph.database(context)),
                    root = AppGraph.libraryRoot(context),
                    backfill = AppGraph.danbooruMetadataBackfill(context),
                    danbooruClient = storageClient,
                    postDownloader = DanbooruPostDownloader(
                        client = storageClient,
                        writer = DanbooruLibraryWriter(Sha256Hasher()),
                        postImporter = DanbooruPostImporter(
                            database = AppGraph.database(context),
                            deviceId = AppGraph.DEVICE_ID,
                            rootId = AppGraph.ROOT_ID,
                        ),
                        root = AppGraph.libraryRoot(context),
                    ),
                )
            }
            StorageScreen(
                vm = storageVm,
                bottomBar = bottomBar,
            )
        }

        is Route.Detail -> screenState.SaveableStateProvider(current.encode()) {
            var targetPoolId by remember(current.workId) { mutableStateOf<Id?>(null) }
            var checked by remember(current.workId) { mutableStateOf(false) }
            LaunchedEffect(current.workId) {
                targetPoolId = withContext(Dispatchers.IO) {
                    Id.fromUuidString(current.workId)?.let { workId ->
                        AppGraph.database(context).pools.findById(workId)?.id
                    }
                }
                checked = true
            }
            val poolId = targetPoolId
            if (!checked) {
                Text("正在打开…")
            } else if (poolId != null) {
                // 旧收藏/作者/下载结果仍可能带着旧 Work ID 进来；已被 Pool 投影的
                // 对象直接打开 Pool 详情，避免把多成员旧 Work 当成新模型 Work。
                val poolDetailVm: PoolDetailViewModel = viewModel(
                    key = "pool-detail-work:${current.workId}",
                ) {
                    PoolDetailViewModel(
                        database = AppGraph.database(context),
                        poolIdText = poolId.asUuidString(),
                        libraryRoot = AppGraph.libraryRoot(context),
                        auditEngine = AppGraph.danbooruPoolAuditEngine(context),
                    )
                }
                PoolDetailScreen(
                    vm = poolDetailVm,
                    onBack = { stack.pop()?.let { stack = it } },
                    onDeleted = { stack.pop()?.let { stack = it } },
                    onOpenMember = { index ->
                        stack = stack.push(Route.PoolViewer(poolId.asUuidString(), index))
                    },
                    onSyncDanbooruPool = syncDanbooruPool,
                    onRetryDanbooruPoolSync = { taskId ->
                        DownloadQueueService.retryTask(context.applicationContext, taskId)
                    },
                )
            } else {
                WorkDetailScreen(
                    vm = libraryVm,
                    onBack = { stack.pop()?.let { stack = it } },
                    onOpenPage = { index ->
                        viewerEnterDirection = 0
                        stack = stack.push(
                            Route.Viewer(current.workId, index),
                        )
                    },
                    onFilterByTags = { tags ->
                        // 入栈：返回时回到这个作品，而不是退出
                        stack = stack.push(Route.Library(tagFilters = tags))
                    },
                    onOpenAuthorMatch = {
                        stack = stack.push(Route.AuthorMatch(current.workId))
                    },
                    // 删除不在详情页做了 —— 改到库列表多选（见 LibraryScreen）
                )
            }
        }

        is Route.Series -> screenState.SaveableStateProvider(current.encode()) {
            val seriesKey = Id.fromUuidString(current.rootWorkId)
            if (seriesKey != null) {
                SeriesDetailScreen(
                    vm = libraryVm,
                    seriesKey = seriesKey,
                    onBack = { stack.pop()?.let { stack = it } },
                    onOpenWork = openWorkFromLibrary,
                )
            } else {
                LaunchedEffect(current.rootWorkId) {
                    stack = stack.pop() ?: stack
                }
            }
        }

        is Route.Viewer -> {
            // 确保 detail 已加载。
            //
            // 从库列表**直接**跳进来时（单图 work）还没调过 openWork，
            // 所以不能依赖「进 Viewer 前已经 openWork」这个隐含前提。
            // 路由自带 workId 就是为了这个。
            val workId = Id.fromUuidString(current.workId)
            LaunchedEffect(current.workId) {
                workId?.let { libraryVm.openWork(it) }
            }

            val detail by libraryVm.detail.collectAsStateWithLifecycle()
            val viewerSequence by libraryVm.viewerSequence.collectAsStateWithLifecycle()

            // 上一项/下一项、树序列回落库卡片、位置显示统一由 ViewerNavigation 决定；
            // 这里只负责把结果接到路由和查看器参数。
            val viewerPosition = workId?.let { id ->
                ViewerNavigation.position(
                    current = id,
                    viewerSequence = viewerSequence,
                    cards = libraryVm.state.value.cards,
                )
            }
            val position = viewerPosition?.let { it.index to it.total }
            val positionLabel = if (viewerPosition?.isTree == true) "树" else null
            // detail.summary 还停留在上一个 work 时不能算就绪；否则旧内容会提前触发动效，
            // 也允许在加载窗口里误触发下一次切 work。
            val contentReady = workId != null &&
                !detail.loading &&
                detail.summary?.id == workId

            // 只有 **detail 已加载完** 才允许跳到相邻 work。
            //
            // 加载中 members 是空的，此时「翻到末页」的判定会误触发（0 >= 0），
            // 于是一碰屏幕就跳走。
            // `PageViewerScreen` 内部也挡了一层（paths 为空时 goTo 直接 return），
            // 这里是第二层：把回调本身也置空，连 UI 暗示都不给。
            val readyId: Id? = workId?.takeIf { contentReady }
            val sourceAttachService = remember {
                SourceAttachService(
                    database = AppGraph.database(context),
                    nhentaiClient = AppGraph.nhentaiClient(),
                    ehentaiClient = AppGraph.ehentaiClient(),
                )
            }

            val goNext: (() -> Unit)? = readyId?.let { id ->
                {
                    ViewerNavigation.target(
                        current = id,
                        step = +1,
                        viewerSequence = viewerSequence,
                        cards = libraryVm.state.value.cards,
                    )?.let { target ->
                        // 用 replaceTop 而不是 push：
                        // 翻 10 个作品不该在返回栈里留 10 层。
                        viewerEnterDirection = +1
                        stack = stack.replaceTop(
                            Route.Viewer(target.workId.asUuidString(), page = target.page),
                        )
                    }
                }
            }

            val goPrevious: (() -> Unit)? = readyId?.let { id ->
                {
                    ViewerNavigation.target(
                        current = id,
                        step = -1,
                        viewerSequence = viewerSequence,
                        cards = libraryVm.state.value.cards,
                    )?.let { target ->
                        viewerEnterDirection = -1
                        stack = stack.replaceTop(
                            Route.Viewer(target.workId.asUuidString(), page = target.page),
                        )
                    }
                }
            }

            PageViewerScreen(
                paths = detail.members.map { it.path },
                // 每一页对应的 assetId：删「本页」时要按 asset 定位，光有路径不够。
                pageAssetIds = detail.members.map { it.assetId },
                initialIndex = current.page,
                onBack = { stack.pop()?.let { stack = it } },
                workPosition = position,
                workPositionLabel = positionLabel,
                workKey = current.workId,
                contentReady = contentReady,
                enterDirection = viewerEnterDirection,
                // 元数据在 openWork() 时已经取回来了，这里只是排版；
                // detail 还没加载完时是 null，浮层会显示「还在加载…」。
                metadata = detail.toMetadataUi(),
                // 点标签 → 入栈一个按该标签筛选的库列表；返回时回到这个查看器。
                // 先清掉标题搜索，否则会变成「标题 ∩ 标签」，看起来像只搜到当前这张。
                onOpenTag = { tag ->
                    libraryVm.prepareRoute(listOf(tag), emptySet())
                    stack = stack.push(Route.Library(tagFilters = listOf(tag)))
                },
                onDeletePage = { assetId ->
                    workId?.let { libraryVm.deleteMember(it, assetId) }
                },
                onAttachSource = workId?.let { id ->
                    { input ->
                        val outcome = sourceAttachService.attach(id, input)
                        if (outcome.success) libraryVm.openWork(id)
                        outcome
                    }
                },
                onNextWork = goNext,
                onPreviousWork = goPrevious,
            )
        }
    }
}

/**
 * 库列表这一屏。
 *
 * 抽出来是因为它需要两个 effect（刷新库 + 同步筛选），
 * 塞在 `when` 分支里会让主函数太长。
 */
@Composable
private fun LibraryRoute(
    route: Route.Library,
    libraryVm: LibraryViewModel,
    onOpenWork: (WorkSummary) -> Unit,
    onOpenSeries: (Id) -> Unit,
    onImport: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenAuthors: () -> Unit,
    onOpenPools: () -> Unit,
    onOpenAssets: () -> Unit,
    onSaveFavoriteQuery: (String) -> Unit,
    bottomBar: @Composable () -> Unit,
    onFiltersChanged: (List<String>, Set<String>) -> Unit,
    onOpenTag: (String) -> Unit,
    onOpenSource: (String) -> Unit,
    gridState: LazyGridState,
) {
    // 从别的屏幕回来时刷新，否则新导入的书不会出现
    LaunchedEffect(Unit) { libraryVm.reload() }

    // 路由带了筛选条件就同步给 ViewModel
    LaunchedEffect(route.tagFilters, route.sourceFilters) {
        val wantedSources = route.sourceFilters.toSet()
        val current = libraryVm.state.value
        if (current.tagFilters != route.tagFilters || current.sourceFilters != wantedSources) {
            libraryVm.prepareRoute(route.tagFilters, wantedSources)
        }
    }

    LibraryScreen(
        vm = libraryVm,
        onOpenWork = onOpenWork,
        onOpenSeries = onOpenSeries,
    onImport = onImport,
    onOpenFavorites = onOpenFavorites,
    onOpenAuthors = onOpenAuthors,
    onOpenPools = onOpenPools,
    onOpenAssets = onOpenAssets,
    onSaveFavoriteQuery = onSaveFavoriteQuery,
        bottomBar = bottomBar,
        onFiltersChanged = onFiltersChanged,
        onOpenTag = onOpenTag,
        onOpenSource = onOpenSource,
        gridState = gridState,
    )
}

/** [RouteStack] 的 `rememberSaveable` 序列化。 */
private val RouteStackSaver: Saver<RouteStack, String> = Saver(
    save = { it.encode() },
    restore = { RouteStack.decode(it) },
)

/**
 * 组件回到前台时执行一次 [onResume]。
 *
 * 用于权限检查：用户可能在系统设置里开了权限再切回来。
 */
@Composable
private fun ResumeEffect(onResume: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
