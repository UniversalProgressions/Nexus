package io.github.universalprogressions.nexus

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

    var stack by rememberSaveable(stateSaver = RouteStackSaver) {
        mutableStateOf(RouteStack.ROOT)
    }

    val libraryVm: LibraryViewModel = viewModel {
        LibraryViewModel(
            database = AppGraph.database(context),
            refresher = AppGraph.workRefresher(context),
        )
    }

    // 统一的返回处理：先看栈能不能退，退不了才交还给系统。
    BackHandler(enabled = stack.canGoBack) {
        stack.pop()?.let { stack = it }
    }

    when (val current = stack.current) {
        is Route.Library -> LibraryRoute(
            route = current,
            libraryVm = libraryVm,
            onOpenWork = { work ->
                libraryVm.openWork(work.id)
                stack = stack.push(Route.Detail(work.id.asUuidString()))
            },
            onImport = { stack = stack.push(Route.Import) },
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
                    // 导入完成回库列表，清掉中间层级
                    stack = stack.resetToRoot()
                },
            )
        }

        is Route.Detail -> WorkDetailScreen(
            vm = libraryVm,
            onBack = { stack.pop()?.let { stack = it } },
            onOpenPage = { index -> stack = stack.push(Route.Viewer(index)) },
            onFilterByTags = { tags ->
                // 入栈：返回时回到这个作品，而不是退出
                stack = stack.push(Route.Library(tagFilters = tags))
            },
        )

        is Route.Viewer -> {
            val detail by libraryVm.detail.collectAsStateWithLifecycle()
            PageViewerScreen(
                paths = detail.members.map { it.path },
                initialIndex = current.page,
                onBack = { stack.pop()?.let { stack = it } },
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
