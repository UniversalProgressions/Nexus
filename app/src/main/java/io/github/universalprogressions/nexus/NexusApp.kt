package io.github.universalprogressions.nexus

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.importflow.ImportScreen
import io.github.universalprogressions.nexus.importflow.ImportViewModel
import io.github.universalprogressions.nexus.library.LibraryScreen
import io.github.universalprogressions.nexus.library.LibraryViewModel
import io.github.universalprogressions.nexus.library.PageViewerScreen
import io.github.universalprogressions.nexus.library.WorkDetailScreen
import io.github.universalprogressions.nexus.selfcheck.AndroidSelfCheckDriver
import io.github.universalprogressions.nexus.selfcheck.FirstLaunchStore
import io.github.universalprogressions.nexus.selfcheck.SelfCheckScreen
import io.github.universalprogressions.nexus.selfcheck.SelfCheckViewModel

/**
 * 应用的顶层路由。
 *
 * ## 为什么不用 Navigation 库
 *
 * 现在只有三个屏幕（库 / 详情 / 导入），用一个 sealed class + `when` 就够。
 * 引入 Navigation 3 要处理 graph、序列化、deep link 等一堆东西，
 * 对三个屏幕来说是过度设计。
 *
 * 等屏幕真的多起来（或需要 deep link）再换。
 */
private sealed interface Route {
    /**
     * 库列表。
     *
     * @param tagFilter 从详情页点标签跳过来时带的筛选条件。
     *   放在路由里而不是只存在 ViewModel —— 否则进程回收后筛选会丢。
     */
    data class Library(val tagFilter: String? = null) : Route

    data class Detail(val workId: String) : Route
    data class Viewer(val page: Int) : Route
    data object Import : Route
}

/**
 * 应用根。
 */
@Composable
fun NexusAppRoot() {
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

    // 路由栈：这里只有两层，用简单状态代替
    var route by rememberSaveable(
        stateSaver = androidx.compose.runtime.saveable.Saver(
            save = { r ->
                when (r) {
                    is Route.Detail -> "detail:${r.workId}"
                    is Route.Viewer -> "viewer:${r.page}"
                    Route.Import -> "import"
                    is Route.Library -> "library:${r.tagFilter.orEmpty()}"
                }
            },
            restore = { s ->
                when {
                    s.startsWith("detail:") -> Route.Detail(s.removePrefix("detail:"))
                    s.startsWith("viewer:") ->
                        Route.Viewer(s.removePrefix("viewer:").toIntOrNull() ?: 0)
                    s == "import" -> Route.Import
                    s.startsWith("library:") ->
                        Route.Library(s.removePrefix("library:").ifBlank { null })
                    else -> Route.Library()
                }
            },
        ),
    ) { mutableStateOf<Route>(Route.Library()) }

    val libraryVm: LibraryViewModel = viewModel {
        LibraryViewModel(
            database = AppGraph.database(context),
            refresher = AppGraph.workRefresher(context),
        )
    }

    when (val current = route) {
        is Route.Library -> {
            // 从导入页回来时刷新，否则新导入的书不会出现
            LaunchedRefresh(libraryVm)

            // 路由里带了筛选条件就同步给 ViewModel。
            // 这样从详情页点标签跳回来时，筛选能生效。
            LaunchedEffect(current.tagFilter) {
                libraryVm.setTagFilter(current.tagFilter)
            }

            LibraryScreen(
                vm = libraryVm,
                onOpenWork = { work: WorkSummary ->
                    libraryVm.openWork(work.id)
                    route = Route.Detail(work.id.asUuidString())
                },
                onImport = { route = Route.Import },
                // 用户主动取消筛选时，路由也要跟着清。
                // 否则进程被回收后恢复，筛选会莫名回来。
                onTagFilterCleared = {
                    if (current.tagFilter != null) route = Route.Library()
                },
            )
        }

        Route.Import -> {
            val importVm: ImportViewModel = viewModel {
                ImportViewModel(
                    browser = AppGraph.browser(),
                    importer = AppGraph.importer(context),
                )
            }
            ResumeEffect { importVm.refreshPermission() }

            ImportScreen(
                vm = importVm,
                onFinished = {
                    libraryVm.reload()
                    route = Route.Library()
                },
            )
        }

        is Route.Detail -> {
            // 详情页的 ViewModel 由 openWork 填好，这里只需要展示
            WorkDetailScreen(
                vm = libraryVm,
                onBack = { route = Route.Library() },
                onOpenPage = { index -> route = Route.Viewer(index) },
                onOpenTag = { tag -> route = Route.Library(tagFilter = tag) },
            )
        }

        is Route.Viewer -> {
            val detail by libraryVm.detail.collectAsStateWithLifecycle()
            PageViewerScreen(
                paths = detail.members.map { it.path },
                initialIndex = current.page,
                onBack = {
                    // 回详情页，保留原来的作品
                    detail.summary?.let { route = Route.Detail(it.id.asUuidString()) }
                        ?: run { route = Route.Library() }
                },
            )
        }
    }
}

/** 每次进入组合时刷新一次库列表。 */
@Composable
private fun LaunchedRefresh(vm: LibraryViewModel) {
    androidx.compose.runtime.LaunchedEffect(Unit) {
        vm.reload()
    }
}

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
