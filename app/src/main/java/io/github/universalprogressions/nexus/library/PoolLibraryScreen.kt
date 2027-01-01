package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.ui.ContextFab
import io.github.universalprogressions.nexus.ui.FabAction

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PoolLibraryScreen(
    vm: PoolLibraryViewModel,
    onSelectMode: (LibraryMode) -> Unit,
    onOpenPool: (Id) -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var createOpen by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    // 与 Work 页一致：搜索框平时不占地方，点右下角悬浮按钮才展开浮层。
    var searching by rememberSaveable { mutableStateOf(false) }
    val hasFilters = state.query.isNotBlank() || state.tagQuery.isNotBlank()

    LaunchedEffect(Unit) { vm.reload() }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                Column {
                    TopAppBar(
                        title = { Text("Pool 搜索 · ${state.allPoolCount}") },
                        actions = {
                            IconButton(onClick = { createOpen = true }) {
                                Icon(Icons.Default.Add, contentDescription = "新建用户 Pool")
                            }
                        },
                    )
                    LibraryModeBar(
                        selected = LibraryMode.Pool,
                        onSelect = onSelectMode,
                    )
                }
            },
            bottomBar = bottomBar,
            floatingActionButton = {
                ContextFab(
                    actions = buildList {
                        add(FabAction("搜索", Icons.Default.Search) { searching = true })
                        if (hasFilters) {
                            add(
                                FabAction("清除筛选", Icons.Default.Clear) {
                                    vm.applySearch("", "")
                                    searching = false
                                },
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier.padding(innerPadding).fillMaxSize(),
            ) {
                // 只有已应用筛选时才出现摘要行；没搜索时网格直接从第一行开始。
                if (hasFilters) {
                    PoolActiveFilters(
                        query = state.query,
                        tagQuery = state.tagQuery,
                        onResumeSearch = { searching = true },
                        onRemoveTag = { tag ->
                            vm.applySearch(
                                state.query,
                                poolTagQueryAfterRemoving(state.tagQuery, tag),
                            )
                        },
                        onClearAll = { vm.applySearch("", "") },
                    )
                }

                when {
                    state.loading && state.cards.isEmpty() -> {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    state.error != null -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("读取 Pool 失败", style = MaterialTheme.typography.titleMedium)
                            Text(state.error ?: "", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    state.cards.isEmpty() -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = if (hasFilters) "没有匹配的 Pool" else "还没有 Pool",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }
                    else -> {
                        LazyVerticalGrid(
                            modifier = Modifier.fillMaxSize(),
                            columns = GridCells.Adaptive(minSize = 150.dp),
                            // 底部留白：悬浮按钮浮在列表上，不留白会压住最后一行。
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                top = 12.dp,
                                end = 12.dp,
                                bottom = 96.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(state.cards, key = { it.summary.id.asUuidString() }) { card ->
                                PoolCard(card, onClick = { onOpenPool(card.summary.id) })
                            }
                        }
                    }
                }
            }
        }

        // 浮层压在整屏之上（连顶栏和底部导航一起盖住），与 Work 页搜索一致。
        if (searching) {
            PoolSearchOverlay(
                initialQuery = state.query,
                initialTagQuery = state.tagQuery,
                onApply = { query, tagQuery ->
                    vm.applySearch(query, tagQuery)
                    searching = false
                },
                onDismiss = { searching = false },
            )
        }
    }

    if (createOpen) {
        AlertDialog(
            onDismissRequest = { createOpen = false },
            title = { Text("新建用户 Pool") },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    singleLine = true,
                    label = { Text("Pool 标题") },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.createPool(newTitle)
                        newTitle = ""
                        createOpen = false
                    },
                    enabled = newTitle.isNotBlank(),
                ) {
                    Text("创建")
                }
            },
            dismissButton = {
                TextButton(onClick = { createOpen = false }) { Text("取消") }
            },
        )
    }
}

/**
 * 收起后的 Pool 筛选摘要。
 *
 * 与 Work 页的摘要一样，只在确实有筛选时占一行高度。标题 chip 点开浮层继续编辑；
 * 标签 chip 点一下移除单个标签；存在多个筛选条件时提供“清空”。
 */
@Composable
private fun PoolActiveFilters(
    query: String,
    tagQuery: String,
    onResumeSearch: () -> Unit,
    onRemoveTag: (String) -> Unit,
    onClearAll: () -> Unit,
) {
    val tags = poolTagFilters(tagQuery)
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (query.isNotBlank()) {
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

        tags.forEach { tag ->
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

        if (tags.size + (if (query.isNotBlank()) 1 else 0) > 1) {
            TextButton(onClick = onClearAll) {
                Text("清空", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun PoolCard(card: PoolCardUi, onClick: () -> Unit) {
    val pool = card.summary
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column {
            CoverImage(
                path = card.coverPath,
                contentDescription = pool.displayTitle,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            )
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = pool.displayTitle.ifBlank { pool.title },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = pool.kind.label(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = if (pool.authority == PoolAuthority.Source) "来源" else "用户",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Text(
                    text = "${pool.memberCount} 项",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (pool.note.isNotBlank()) {
                    Text(
                        text = pool.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

internal fun PoolKind.label(): String = when (this) {
    PoolKind.Gallery -> "Gallery"
    PoolKind.PixivIllust -> "Pixiv illust"
    PoolKind.DanbooruPool -> "Danbooru pool"
    PoolKind.LocalCollection -> "本地合集"
    PoolKind.CustomCollection -> "自定义"
}
