package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.database.WorkSummary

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
    onImport: () -> Unit,
    /** 打开存储管理（库根 / 整理 / 恢复）。 */
    onStorage: () -> Unit = {},
    /** 打开 Danbooru 导入（贴链接 → 拉整棵关系树）。 */
    onDanbooruImport: () -> Unit = {},
    /** 用户改了标签筛选（加/减/清空）。用于同步路由状态。 */
    onTagFiltersChanged: (List<String>) -> Unit = {},
    /** 点击一个筛选 chip：切换它在筛选里的存在。 */
    onOpenTag: (String) -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()

    // 批量删除：先确认（预演结果），再执行
    state.pendingBatchDelete?.let { preview ->
        BatchDeleteConfirmDialog(
            preview = preview,
            onConfirm = vm::confirmBatchDelete,
            onDismiss = vm::cancelBatchDelete,
        )
    }

    // 批量删除结果汇总
    state.deleteReport?.let { report ->
        BatchDeleteReportDialog(report = report, onDismiss = vm::dismissDeleteReport)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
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
                        val allSelected = state.selected.size == state.works.size &&
                            state.works.isNotEmpty()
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
                    title = {
                        Text(
                            if (state.works.isEmpty()) "库" else "库 · ${state.works.size}",
                        )
                    },
                    actions = {
                        // 两个导入入口：nhentai 是「选目录 + 粘链接」，
                        // Danbooru 是「粘链接 + 拉整棵树」。流程差别大，不合并。
                        TextButton(onClick = onImport) { Text("本地") }
                        TextButton(onClick = onDanbooruImport) { Text("Danbooru") }
                        TextButton(onClick = onStorage) { Text("存储") }
                    },
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when {
                state.loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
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

                // 注意：这里**不能**用 `state.works.isEmpty()` 当作空库的判据。
                // 有筛选时 works 也可能为空，那时应该显示“没有匹配”而不是“库还是空的”。
                state.allWorks.isEmpty() -> {
                    EmptyLibrary(onImport)
                }

                else -> {
                    Column(Modifier.fillMaxSize()) {
                        SearchBar(
                            query = state.query,
                            tagFilters = state.tagFilters,
                            onQueryChange = vm::onQueryChange,
                            onRemoveTag = { tag ->
                                onOpenTag(tag)
                            },
                            onClearTags = {
                                vm.setTagFilters(emptyList())
                                onTagFiltersChanged(emptyList())
                            },
                        )

                        if (state.works.isEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(32.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("没有匹配的作品", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "试试改关键词，或清掉标签筛选。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 140.dp),
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(state.works, key = { it.id.asUuidString() }) { work ->
                                    WorkCard(
                                        work = work,
                                        selecting = state.selecting,
                                        selected = work.id in state.selected,
                                        onClick = {
                                            // 多选模式下点卡片 = 切换选中，不进详情
                                            if (state.selecting) {
                                                vm.toggleSelected(work.id)
                                            } else {
                                                onOpenWork(work)
                                            }
                                        },
                                        onLongClick = {
                                            // 长按进多选，并把这一张选上
                                            if (!state.selecting) vm.startSelecting(work.id)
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

@Composable
private fun SearchBar(
    query: String,
    tagFilters: List<String>,
    onQueryChange: (String) -> Unit,
    onRemoveTag: (String) -> Unit,
    onClearTags: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜标题") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Default.Clear, contentDescription = "清空") }
                }
            },
            singleLine = true,
        )

        // 多个标签是 AND：作品必须**同时**带所有这些标签。
        if (tagFilters.isNotEmpty()) {
            androidx.compose.foundation.layout.FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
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
                if (tagFilters.size > 1) {
                    androidx.compose.material3.TextButton(onClick = onClearTags) {
                        Text("清空", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkCard(
    work: WorkSummary,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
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
                    path = work.coverPath,
                    contentDescription = work.title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.7f)
                        .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)),
                )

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

                // 重复标记：同一 gallery 已在库里有多份。
                // 不做自动去重 —— 不同文件夹确实是不同副本，交给用户判断。
                if (work.hasDuplicates && !selecting) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp),
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Text(
                            text = "已导入 ${work.sameSourceCount} 次",
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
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
                        text = "${work.memberCount} 页",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // 来源 gallery，帮用户区分同名作品
                    work.source?.let { source ->
                        Text(
                            text = source.label,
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
