package io.github.universalprogressions.nexus

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.universalprogressions.nexus.collect.CollectScreen
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.WorkMemberDeleter
import io.github.universalprogressions.nexus.importer.StaleRecordCleaner
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.importflow.DanbooruImportScreen
import io.github.universalprogressions.nexus.importflow.DanbooruImportViewModel
import io.github.universalprogressions.nexus.importflow.DanbooruStep
import io.github.universalprogressions.nexus.importflow.ImportHomeScreen
import io.github.universalprogressions.nexus.importflow.ImportScreen
import io.github.universalprogressions.nexus.importflow.ImportViewModel
import io.github.universalprogressions.nexus.library.LibraryScreen
import io.github.universalprogressions.nexus.library.LibraryViewModel
import io.github.universalprogressions.nexus.library.PageViewerScreen
import io.github.universalprogressions.nexus.library.WorkDetailScreen
import io.github.universalprogressions.nexus.library.toMetadataUi
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.selfcheck.AndroidSelfCheckDriver
import io.github.universalprogressions.nexus.selfcheck.FirstLaunchStore
import io.github.universalprogressions.nexus.selfcheck.SelfCheckScreen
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
            client = AppGraph.danbooruClient(),
            fetcher = AppGraph.danbooruTreeFetcher(),
            treeImporter = DanbooruTreeImporter(AppGraph.database(context)),
            writer = DanbooruLibraryWriter(Sha256Hasher()),
            postImporter = DanbooruPostImporter(
                database = AppGraph.database(context),
                deviceId = AppGraph.DEVICE_ID,
                rootId = AppGraph.ROOT_ID,
            ),
            root = AppGraph.libraryRoot(context),
        )
    }
    val danbooruState by danbooruVm.state.collectAsStateWithLifecycle()
    val importRunning = danbooruState.step == DanbooruStep.FetchingTree ||
        danbooruState.step == DanbooruStep.Downloading

    // 导入跑完要让库刷新，否则得手动切一次标签才看到新内容。
    LaunchedEffect(danbooruState.step) {
        if (danbooruState.step == DanbooruStep.Done) libraryVm.reload()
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
    val onSelectTab: (AppTab) -> Unit = { tab ->
        val base = stack.entries.firstOrNull() as? Route.Library ?: Route.Library()
        val target = tab.route()
        stack = if (target == null) {
            RouteStack(listOf(base))
        } else {
            RouteStack(listOf(base, target))
        }
    }
    val bottomStatus = remember(stack.current, importRunning) {
        val root = AppGraph.libraryRoot(context)
        statusOf(
            // 目前只有导入这一种后台任务；服务层的做种/下载队列落地后在这里累加。
            backgroundTasks = if (importRunning) 1 else 0,
            hasAllFilesPermission = Environment.isExternalStorageManager(),
            freeBytes = runCatching { root.usableSpace }.getOrDefault(0L),
        )
    }
    val bottomBar: @Composable () -> Unit = {
        AppBottomBar(current = currentTab, onSelect = onSelectTab, status = bottomStatus)
    }

    when (val current = stack.current) {
        is Route.Library -> LibraryRoute(
            route = current,
            libraryVm = libraryVm,
            onOpenWork = { work ->
                libraryVm.openWork(work.id)
                // 只有一个成员且文件可用 → 直接进大图查看器。
                //
                // 判据是**成员数**，不是来源：Danbooru 单图、Pixiv 单页
                // 都只有 1 张，先看网格纯属多余。而 nhentai 漫画有多页，
                // 网格是有用的（能跳页），不该跳过。
                //
                // `coverPath != null` 是必要的附加条件：文件全丢时
                // 成员数仍是 1，但直接进查看器只会看到一片空白，
                // 不如留在详情页显示“文件不在了”。
                val showsSingleImage = work.memberCount == 1L && work.coverPath != null
                stack = if (showsSingleImage) {
                    stack.push(Route.Viewer(work.id.asUuidString(), page = 0))
                } else {
                    stack.push(Route.Detail(work.id.asUuidString()))
                }
            },
            onImport = { stack = stack.push(Route.Import) },
            bottomBar = bottomBar,
            onTagFiltersChanged = { tags ->
                // 换筛选是横向移动，替换栈顶而不是入栈 ——
                // 否则用户要连按两次返回。
                stack = stack.replaceTop(Route.Library(tagFilters = tags))
            },
            onOpenTag = { tag ->
                // 在库列表里点一个**已经筛选的**标签，把它从筛选里去掉
                // （或加上）。这样多选不用另开界面。
                val next = if (tag in current.tagFilters) {
                    current.tagFilters - tag
                } else {
                    current.tagFilters + tag
                }
                stack = stack.replaceTop(Route.Library(tagFilters = next))
            },
        )

        Route.ImportHome -> ImportHomeScreen(
            onLocalImport = { stack = stack.push(Route.Import) },
            onDanbooruImport = { stack = stack.push(Route.DanbooruImport()) },
            bottomBar = bottomBar,
        )

        Route.Import -> {
            val importVm: ImportViewModel = viewModel {
                ImportViewModel(
                    browser = AppGraph.browser(),
                    importer = AppGraph.importer(context),
                    organizer = AppGraph.libraryOrganizer(context),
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

        is Route.DanbooruImport -> {
            // VM 在顶层共享（见上），这里只负责按路由把链接灌进去。
            //
            // 预填链接：从悬浮窗进来时带上剪贴板里的 URL，用户不用再粘。
            //
            // 从采集页的「导入」菜单进来时会带 scope + autoStart：
            // 那边的菜单已经替用户做完选择，这一屏不该再让选一遍。
            LaunchedEffect(current.presetUrl, current.scope, current.autoStart) {
                if (current.presetUrl.isBlank()) return@LaunchedEffect
                if (!current.autoStart) {
                    danbooruVm.setUrl(current.presetUrl)
                    return@LaunchedEffect
                }

                // 上一轮停在「完成」或「等你确认」时先复位，否则新的那次会被旧状态挡住。
                // 正在拉到一半/下载中则不动它 —— 那种情况下用户该看到的是当前进度。
                when (danbooruVm.state.value.step) {
                    DanbooruStep.Done, DanbooruStep.Confirm -> danbooruVm.cancel()
                    else -> Unit
                }

                danbooruVm.setUrl(current.presetUrl)
                danbooruVm.setScope(current.scope)
                if (danbooruVm.state.value.step == DanbooruStep.EnterUrl) {
                    danbooruVm.fetchTree()
                }
            }

            DanbooruImportScreen(
                vm = danbooruVm,
                onBack = { stack.pop()?.let { stack = it } },
                onFinished = {
                    libraryVm.reload()
                    stack = stack.resetToRoot()
                },
                bottomBar = bottomBar,
            )
        }

        is Route.Collect -> CollectScreen(
            presetUrl = current.presetUrl,
            onOpenImport = { url, scope ->
                // **不跳页**：导入在后台跑，用户留在当前网页继续看。
                // 进度通过工具条按钮和底栏「任务 N」反馈。
                danbooruVm.start(url, scope)
            },
            importRunning = importRunning,
            importProgress = danbooruState.progress,
            bottomBar = bottomBar,
        )

        Route.Storage -> {
            val storageVm: StorageViewModel = viewModel {
                StorageViewModel(
                    database = AppGraph.database(context),
                    organizer = AppGraph.libraryOrganizer(context),
                    recovery = AppGraph.libraryRecovery(context),
                    doctor = AppGraph.doctorChecker(context),
                    staleCleaner = StaleRecordCleaner(AppGraph.database(context)),
                    root = AppGraph.libraryRoot(context),
                )
            }
            StorageScreen(
                vm = storageVm,
                bottomBar = bottomBar,
            )
        }

        is Route.Detail -> WorkDetailScreen(
            vm = libraryVm,
            onBack = { stack.pop()?.let { stack = it } },
            onOpenPage = { index ->
                stack = stack.push(
                    Route.Viewer(current.workId, index),
                )
            },
            onFilterByTags = { tags ->
                // 入栈：返回时回到这个作品，而不是退出
                stack = stack.push(Route.Library(tagFilters = tags))
            },
            // 删除不在详情页做了 —— 改到库列表多选（见 LibraryScreen）
        )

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

            // 按库列表顺序找相邻 work。
            //
            // 这里读的是 libraryVm.state（当前筛选后的列表），
            // 所以「翻页」发生在用户屏幕上看到的那个顺序里。
            val position = workId?.let { libraryVm.workPosition(it) }

            // 只有 **detail 已加载完** 才允许跳到相邻 work。
            //
            // 加载中 members 是空的，此时「翻到末页」的判定会误触发（0 >= 0），
            // 于是一碰屏幕就跳走。
            // `PageViewerScreen` 内部也挡了一层（paths 为空时 goTo 直接 return），
            // 这里是第二层：把回调本身也置空，连 UI 暗示都不给。
            val readyId: Id? = workId?.takeIf { !detail.loading }

            val goNext: (() -> Unit)? = readyId?.let { id ->
                {
                    libraryVm.neighbourWork(id, +1)?.let { next ->
                        // 用 replaceTop 而不是 push：
                        // 翻 10 个作品不该在返回栈里留 10 层。
                        stack = stack.replaceTop(
                            Route.Viewer(next.id.asUuidString(), page = 0),
                        )
                    }
                }
            }

            val goPrevious: (() -> Unit)? = readyId?.let { id ->
                {
                    libraryVm.neighbourWork(id, -1)?.let { prev ->
                        stack = stack.replaceTop(
                            Route.Viewer(prev.id.asUuidString(), page = 0),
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
                // 元数据在 openWork() 时已经取回来了，这里只是排版；
                // detail 还没加载完时是 null，浮层会显示「还在加载…」。
                metadata = detail.toMetadataUi(),
                onDeletePage = { assetId ->
                    workId?.let { libraryVm.deleteMember(it, assetId) }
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
    onImport: () -> Unit,
    bottomBar: @Composable () -> Unit,
    onTagFiltersChanged: (List<String>) -> Unit,
    onOpenTag: (String) -> Unit,
) {
    // 从别的屏幕回来时刷新，否则新导入的书不会出现
    LaunchedEffect(Unit) { libraryVm.reload() }

    // 路由带了筛选条件就同步给 ViewModel
    LaunchedEffect(route.tagFilters) { libraryVm.setTagFilters(route.tagFilters) }

    LibraryScreen(
        vm = libraryVm,
        onOpenWork = onOpenWork,
        onImport = onImport,
        bottomBar = bottomBar,
        onTagFiltersChanged = onTagFiltersChanged,
        onOpenTag = onOpenTag,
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
