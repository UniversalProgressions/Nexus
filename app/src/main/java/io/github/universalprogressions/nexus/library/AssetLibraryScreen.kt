package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.database.AssetLibraryStats
import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.model.PoolKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssetLibraryScreen(
    vm: AssetLibraryViewModel,
    onSelectMode: (LibraryMode) -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var actionAsset by remember { mutableStateOf<AssetLibrarySummary?>(null) }
    var deleteTarget by remember { mutableStateOf<AssetLibrarySummary?>(null) }
    LaunchedEffect(Unit) { vm.reload() }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Column {
                TopAppBar(title = { Text("Asset 管理") })
                LibraryModeBar(
                    selected = LibraryMode.Assets,
                    onSelect = onSelectMode,
                )
            }
        },
        bottomBar = bottomBar,
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            StatsRow(state.stats)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssetLibraryFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = state.filter == filter,
                        onClick = { vm.setFilter(filter) },
                        label = { Text(filter.label) },
                    )
                }
            }
            if (state.error != null) {
                Text(
                    text = state.error ?: "",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            when {
                state.loading && state.assets.isEmpty() -> {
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
                        Text("读取 Asset 失败", style = MaterialTheme.typography.titleMedium)
                        Text(state.error ?: "", style = MaterialTheme.typography.bodySmall)
                    }
                }
                state.assets.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("没有匹配的 Asset", style = MaterialTheme.typography.titleMedium)
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        modifier = Modifier.fillMaxSize(),
                        columns = GridCells.Adaptive(minSize = 150.dp),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(state.assets, key = { it.id.asUuidString() }) { asset ->
                            AssetCard(asset, onClick = { actionAsset = asset })
                        }
                    }
                }
            }
        }
    }
    actionAsset?.let { asset ->
        AlertDialog(
            onDismissRequest = { actionAsset = null },
            title = {
                Text(
                    asset.path?.substringAfterLast('/') ?: "Asset",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "${asset.fileSourceSite} · Work ${asset.workCount} · Pool ${asset.poolCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!asset.hasWork) {
                        TextButton(onClick = {
                            vm.createWork(asset.id)
                            actionAsset = null
                        }) {
                            Text("创建 Work")
                        }
                    }
                    Text(
                        "用户 Pool",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (state.userPools.isEmpty()) {
                        Text(
                            "还没有用户 Pool，可在 Pool 页新建。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        state.userPools.forEach { pool ->
                            val isMember = asset.id in state.memberPoolIds[asset.id].orEmpty()
                            TextButton(onClick = {
                                if (isMember) {
                                    vm.removeAssetFromPool(asset.id, pool.id)
                                } else {
                                    vm.addAssetToPool(asset.id, pool.id)
                                }
                                actionAsset = null
                            }) {
                                Text(
                                    when {
                                        isMember -> "移出「${pool.title}」"
                                        pool.kind == PoolKind.LocalCollection &&
                                            asset.fileSourceSite != "local" ->
                                            "复制加入「${pool.title}」"
                                        else -> "加入「${pool.title}」"
                                    },
                                )
                            }
                        }
                    }
                    if (asset.isUnassigned) {
                        TextButton(onClick = {
                            actionAsset = null
                            deleteTarget = asset
                        }) {
                            Text("删除 Asset", color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        Text(
                            "仍属于 Work 或 Pool；先处理关联后再删除 Asset。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionAsset = null }) { Text("关闭") }
            },
        )
    }
    deleteTarget?.let { asset ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除这个 Asset？") },
            text = {
                Text(
                    "将删除 Asset 及其位置记录。Nexus 管理的文件会删除；Original 位置的文件会保留。此操作不可撤销。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteAsset(asset.id)
                    deleteTarget = null
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun StatsRow(stats: AssetLibraryStats) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatCard("全部", stats.total, Modifier.weight(1f))
        StatCard("无 Work", stats.withoutWork, Modifier.weight(1f))
        StatCard("未归属", stats.unassigned, Modifier.weight(1f))
    }
}

@Composable
private fun StatCard(label: String, value: Long, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value.toString(), style = MaterialTheme.typography.titleMedium)
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun AssetCard(asset: AssetLibrarySummary, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column {
            CoverImage(
                path = asset.path,
                contentDescription = asset.path,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            )
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = asset.path?.substringAfterLast('/') ?: asset.contentHashHex.take(12),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = asset.fileSourceSite,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = when {
                        asset.isUnassigned -> "未归属"
                        asset.hasWork -> "有 Work"
                        else -> "无 Work · ${asset.poolCount} Pool"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
