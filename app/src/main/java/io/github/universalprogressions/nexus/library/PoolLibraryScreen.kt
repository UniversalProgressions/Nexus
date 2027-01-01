package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PoolLibraryScreen(
    vm: PoolLibraryViewModel,
    onSelectMode: (LibraryMode) -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.reload() }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Column {
                TopAppBar(title = { Text("Pool 搜索 · ${state.allPoolCount}") })
                LibraryModeBar(
                    selected = LibraryMode.Pool,
                    onSelect = onSelectMode,
                )
            }
        },
        bottomBar = bottomBar,
    ) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding).fillMaxSize(),
        ) {
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::setQuery,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                singleLine = true,
                label = { Text("搜索标题、显示标题或注释") },
            )
            OutlinedTextField(
                value = state.tagQuery,
                onValueChange = vm::setTagQuery,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                singleLine = true,
                label = { Text("标签（逗号分隔，多个标签为 AND）") },
            )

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
                        Text("没有匹配的 Pool", style = MaterialTheme.typography.titleMedium)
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
                        items(state.cards, key = { it.summary.id.asUuidString() }) { card ->
                            PoolCard(card)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PoolCard(card: PoolCardUi) {
    val pool = card.summary
    Card(modifier = Modifier.fillMaxWidth()) {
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

private fun PoolKind.label(): String = when (this) {
    PoolKind.Gallery -> "Gallery"
    PoolKind.PixivIllust -> "Pixiv illust"
    PoolKind.DanbooruPool -> "Danbooru pool"
    PoolKind.LocalCollection -> "本地合集"
    PoolKind.CustomCollection -> "自定义"
}
