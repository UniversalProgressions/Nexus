package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import io.github.universalprogressions.nexus.ui.ContextFab
import io.github.universalprogressions.nexus.ui.FabAction
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.favorites.favoriteQueryFromTagFilters
import io.github.universalprogressions.nexus.model.Id

/**
 * 库列表。
 *
 * ## 空状态很重要
 *
 * 用户第一次打开时库是空的。这里必须明确告诉他「去导入」，
 * 而不是显示一片空白让人以为坏了。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    vm: LibraryViewModel,
    onOpenWork: (WorkSummary) -> Unit,
    /** 点开多 work 的 Danbooru 关系树卡片：进入系列详情页。 */
    onOpenSeries: (Id) -> Unit = {},
    onImport: () -> Unit,
    /** 底部常驻导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
    /** 列表滚动状态由路由层持有，返回同一过滤库页面时原样恢复。 */
    gridState: LazyGridState = rememberLazyGridState(),
    /** 标题/标签/来源筛选通过浮层一次应用或清空后，同步到路由状态。 */
    onFiltersChanged: (tags: List<String>, sources: Set<String>) -> Unit = { _, _ -> },
    /** 点击一个筛选 chip：切换它在筛选里的存在。 */
    onOpenTag: (String) -> Unit = {},
    /** 点击一个来源 chip：切换它在来源筛选里的存在。 */
    onOpenSource: (String) -> Unit = {},
    /** 打开收藏查询列表。 */
    onOpenFavorites: () -> Unit = {},
    /** 打开作者中心。 */
    onOpenAuthors: () -> Unit = {},
    onOpenPools: () -> Unit = {},
    onOpenAssets: () -> Unit = {},
    /** 把当前标签筛选作为一个新收藏的 Danbooru 查询预填到编辑页。 */
    onSaveFavoriteQuery: (String) -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()

    // 搜索框平时不占地方：点悬浮按钮才展开，收起后只留一枚「标题 · xxx」的 chip。
    var searching by rememberSaveable { mutableStateOf(false) }
    var sortExpanded by rememberSaveable { mutableStateOf(false) }

    LibraryDeleteDialogs(vm)

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Column {
            // 多选模式下的工具栏与普通模式完全不同：
            // 标题变成选中数，动作变成全选 / 删除 / 退出。
            if (state.selecting) {
                TopAppBar(
                    title = { Text("已选 ${state.selected.size} 个") },
                    navigationIcon = {
                        IconButton(onClick = vm::stopSelecting) {
                            Icon(Icons.Default.Close, contentDescription = "退出多选")
                        }
                    },
                    actions = {
                        val allSelected = state.selected.size == state.cards.size &&
                            state.cards.isNotEmpty()
                        TextButton(
                            onClick = { if (allSelected) vm.clearSelection() else vm.selectAll() },
                        ) {
                            Text(if (allSelected) "取消全选" else "全选")
                        }
                        if (state.deleting) {
                            CircularProgressIndicator(
                                modifier = Modifier.padding(end = 12.dp).size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            IconButton(
                                onClick = vm::deleteSelected,
                                enabled = state.selected.isNotEmpty(),
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "删除选中的作品",
                                    tint = if (state.selected.isEmpty()) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                            }
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text(libraryTitle(state.allWorks.size, state.tagCount)) },
                    actions = {
                        IconButton(onClick = onOpenAuthors) {
                            Icon(Icons.Default.Person, contentDescription = "作者")
                        }
                        IconButton(onClick = onOpenFavorites) {
                            Icon(Icons.Default.Star, contentDescription = "收藏")
                        }
                        IconButton(onClick = { sortExpanded = true }) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "排序")
                        }
                        DropdownMenu(
                            expanded = sortExpanded,
                            onDismissRequest = { sortExpanded = false },
                        ) {
                            LibrarySort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label) },
                                    onClick = {
                                        vm.setSort(option)
                                        sortExpanded = false
                                    },
                                    leadingIcon = {
                                        if (state.sort == option) {
                                            Icon(Icons.Default.Check, contentDescription = null)
                                        }
                                    },
                                )
                            }
                        }
                    },
                )
            }
            LibraryModeBar(
                selected = LibraryMode.Work,
                onSelect = { mode ->
                    when (mode) {
                        LibraryMode.Work -> Unit
                        LibraryMode.Pool -> onOpenPools()
                        LibraryMode.Assets -> onOpenAssets()
                    }
                },
            )
            }
        },
        bottomBar = bottomBar,
        floatingActionButton = {
            // 多选模式有自己的工具栏，不该同时冒出一个小气泡。
            if (!state.selecting) {
                ContextFab(
                    actions = buildList {
                        add(FabAction("搜索", Icons.Default.Search) { searching = true })
                        if (state.query.isNotEmpty() || state.tagFilters.isNotEmpty() || state.sourceFilters.isNotEmpty()) {
                            add(
                                FabAction("清除筛选", Icons.Default.Clear) {
                                    vm.applySearch("", emptyList(), emptySet())
                                    onFiltersChanged(emptyList(), emptySet())
                                    searching = false
                                },
                            )
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when {
                // 新进入带筛选的库路由时先播放加载动画；准备完再显示列表。
                // 从作品返回时 filters 已匹配，preparing=false，不会把已恢复的网格拆掉。
                state.preparing || (state.loading && state.allWorks.isEmpty()) -> {
                    LibraryLoadingPane(
                        modifier = Modifier.align(Alignment.Center),
                        label = if (state.preparing) "正在整理画廊…" else "正在载入画廊…",
                    )
                }

                state.error != null -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("读取库失败", style = MaterialTheme.typography.titleMedium)
                        Text(
                            state.error ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = vm::reload) { Text("重试") }
                    }
                }

                // 注意：这里**不能**用 `state.cards.isEmpty()` 当作空库的判据。
                // 有筛选时 works 也可能为空，那时应该显示“没有匹配”而不是“库还是空的”。
                state.allWorks.isEmpty() -> {
                    EmptyLibrary(onImport)
                }

                else -> {
                    Column(Modifier.fillMaxSize()) {
                        // 顶部只在**有筛选内容**时出现一行摘要（标题 chip + 标签 chips）。
                        // 搜索输入本身在浮层里 —— 平时这一行完全不存在，网格从第一行开始。
                        if (state.query.isNotEmpty() || state.tagFilters.isNotEmpty() || state.sourceFilters.isNotEmpty()) {
                            ActiveFilters(
                                query = state.query,
                                tagFilters = state.tagFilters,
                                sourceFilters = state.sourceFilters,
                                onResumeSearch = { searching = true },
                                onRemoveTag = { tag -> onOpenTag(tag) },
                                onRemoveSource = { key -> onOpenSource(key) },
                                onClearFilters = {
                                    vm.applySearch(state.query, emptyList(), emptySet())
                                    onFiltersChanged(emptyList(), emptySet())
                                },
                                onSaveFavorite = {
                                    onSaveFavoriteQuery(favoriteQueryFromTagFilters(state.tagFilters))
                                },
                            )
                        }

                        if (state.cards.isEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(32.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("没有匹配的作品", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "试试改关键词，或清掉标签 / 来源筛选。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Adaptive(minSize = 140.dp),
                                // 底部多留一截：悬浮按钮浮在列表上，不留白会压住最后一行。
                                contentPadding = PaddingValues(
                                    start = 12.dp,
                                    top = 12.dp,
                                    end = 12.dp,
                                    bottom = 96.dp,
                                ),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(state.cards, key = { it.key.asUuidString() }) { card ->
                                    WorkCard(
                                        card = card,
                                        selecting = state.selecting,
                                        selected = card.key in state.selected,
                                        onClick = {
                                            // 多选模式下点卡片 = 切换选中，不进详情
                                            if (state.selecting) {
                                                vm.toggleSelected(card.key)
                                            } else if (card.isSeries) {
                                                onOpenSeries(card.key)
                                            } else {
                                                onOpenWork(card.root)
                                            }
                                        },
                                        onLongClick = {
                                            // 长按进多选，并把这一张选上
                                            if (!state.selecting) vm.startSelecting(card.key)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

        // 搜索浮层压在整屏之上（连顶栏和底部导航一起盖住）：
        // 键盘弹起时如果底栏还露在下面，视觉上会很怪。
        if (searching) {
            SearchOverlay(
                initialQuery = state.query,
                initialTagFilters = state.tagFilters,
                initialSourceFilters = state.sourceFilters,
                sourceOptions = state.sourceOptions,
                onApply = { query, tags, sources ->
                    vm.applySearch(query, tags, sources)
                    onFiltersChanged(tags, sources)
                    searching = false
                },
                onDismiss = { searching = false },
                suggestTags = { prefix -> vm.suggestTags(prefix) },
            )
        }
    }
}

/**
 * 顶栏标题：`库 · 9 · 128 标签`。
 *
 * ## 为什么用 allWorks 而不是筛选后的 works
 *
 * 顶栏描述的是「这个库有多大」，不是「这一屏有多少」。用筛选结果的话，
 * 一搜索标题就会跳成「库」或「库 · 0」，看起来像库空了。
 * 筛选生效与否由下面那行 chips 表达。
 */
internal fun libraryTitle(workCount: Int, tagCount: Long): String = when {
    workCount == 0 -> "库"
    tagCount <= 0L -> "库 · $workCount"
    else -> "库 · $workCount · $tagCount 标签"
}

@Composable
private fun EmptyLibrary(onImport: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("库还是空的", style = MaterialTheme.typography.titleMedium)
        Text(
            "把你已经下载好的漫画文件夹导入进来。\n只会登记，不会移动或修改你的文件。",
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onImport, modifier = Modifier.padding(top = 16.dp)) {
            Text("导入第一本")
        }
    }
}

/**
 * 收起后的筛选摘要。
 *
 * 只在**确实有筛选**时出现，空的时候完全不占高度 —— 这是把搜索挪进悬浮按钮
 * 换来的：网格从第一行开始，上面没有常驻的输入框。
 */
@Composable
private fun ActiveFilters(
    query: String,
    tagFilters: List<String>,
    sourceFilters: Set<String>,
    onResumeSearch: () -> Unit,
    onRemoveTag: (String) -> Unit,
    onRemoveSource: (String) -> Unit,
    onClearFilters: () -> Unit,
    onSaveFavorite: (() -> Unit)? = null,
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (query.isNotEmpty()) {
            // 点它回到输入框，而不是只能清掉重来。
            AssistChip(
                onClick = onResumeSearch,
                label = { Text("标题 · $query") },
                leadingIcon = {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
        }

        // 来源多选是 OR：显示库 API 的 site 标签，未知的新站点原样显示。
        sourceFilters.sortedBy(::librarySourceLabel).forEach { key ->
            val label = librarySourceLabel(key)
            AssistChip(
                onClick = { onRemoveSource(key) },
                label = { Text("来源 · $label") },
                trailingIcon = {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "移除来源 $label",
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
        }

        // 多个标签是 AND：作品必须**同时**带所有这些标签。
        tagFilters.forEach { tag ->
            AssistChip(
                onClick = { onRemoveTag(tag) },
                label = { Text(tag) },
                trailingIcon = {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "移除 $tag",
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
        }

        // 多于 1 个时给一个“全部清掉”，否则要一个个点
        if (tagFilters.size + sourceFilters.size > 1) {
            TextButton(onClick = onClearFilters) {
                Text("清空", style = MaterialTheme.typography.labelMedium)
            }
        }

        if (tagFilters.isNotEmpty() && onSaveFavorite != null) {
            TextButton(onClick = onSaveFavorite) {
                Text("收藏标签查询", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WorkCard(
    card: LibraryCard,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val work = card.root
    val combinedClickable = Modifier.combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick,
    )

    Card(
        modifier = Modifier.fillMaxWidth().then(combinedClickable),
        shape = RoundedCornerShape(10.dp),
        colors = if (selected) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            )
        } else {
            CardDefaults.cardColors()
        },
    ) {
        Column {
            Box {
                CoverImage(
                    path = card.coverPath,
                    contentDescription = work.title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.7f)
                        .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)),
                )

                // 系列卡：卡面显示根 post，但需要一个标记区分「一张多页图」。
                if (card.isSeries) {
                    Text(
                        text = "系列",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .background(
                                color = Color.Black.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(4.dp),
                            )
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }

                // 多选模式下右上角显示选中状态，而不是重复标记 ——
                // 两者位置冲突，而且此时用户关心的是“选没选中”。
                if (selecting) {
                    Icon(
                        imageVector = if (selected) Icons.Default.CheckCircle else Icons.Default.Circle,
                        contentDescription = if (selected) "已选中" else "未选中",
                        tint = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color.White.copy(alpha = 0.7f)
                        },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(22.dp),
                    )
                }
            }

            Column(Modifier.padding(8.dp)) {
                Text(
                    text = work.title.ifBlank { "（无标题）" },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (card.isSeries) {
                            "${card.members.size} 张"
                        } else {
                            "${work.memberCount} 页"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (card.matchedWorkIds.isNotEmpty()) {
                        Text(
                            text = "匹配 ${card.matchedWorkIds.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        // 多来源徽标；同一 Work 可有 nhentai + e-hentai 等元数据
                        val sourceBadges = librarySourceBadges(work)
                        if (sourceBadges.isNotEmpty()) {
                            Text(
                                text = sourceBadges.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
