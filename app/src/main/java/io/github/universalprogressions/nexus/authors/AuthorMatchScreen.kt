package io.github.universalprogressions.nexus.authors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 选中 Pixiv 作品的“重新匹配作者”界面。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthorMatchScreen(
    vm: AuthorMatchViewModel,
    onBack: () -> Unit,
    onBound: () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("重新匹配作者") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        bottomBar = bottomBar,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.workTitle.isNotBlank()) {
                Text(state.workTitle, style = MaterialTheme.typography.titleLarge)
            }
            Text(
                "Pixiv userId：${state.pixivUserId ?: "（无）"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "会直接查询 Danbooru artist_urls（不依赖旧作者缓存）；只有你确认的候选才会写入 " +
                    "work_artist 与 sidecar artists[]，不会重新下载图片。已有 manual 关联会保留。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.currentAuthors.isNotEmpty()) {
                Text("当前作者关联", style = MaterialTheme.typography.titleMedium)
                state.currentAuthors.forEach { author ->
                    Text("${author.name} (#${author.artistId})", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Text("当前没有作者关联。", style = MaterialTheme.typography.bodyMedium)
            }

            state.message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            if (state.loading || state.busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator()
                    Text("处理中…")
                }
            }

            if (state.candidates.isNotEmpty()) {
                Text("候选作者", style = MaterialTheme.typography.titleMedium)
                state.candidates.forEach { candidate ->
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(candidate.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                buildString {
                                    append("#${candidate.artistId}")
                                    candidate.groupName?.takeIf { it.isNotBlank() }?.let {
                                        append(" · 组合 ").append(it)
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = { vm.bind(candidate.artistId) },
                                enabled = !state.busy,
                                modifier = Modifier.padding(top = 6.dp),
                            ) { Text("确认绑定这个作者") }
                        }
                    }
                }
            }
            TextButton(
                onClick = vm::findCandidates,
                enabled = !state.busy && state.pixivUserId != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("重新查询 Danbooru 作者 URL") }
            TextButton(
                onClick = onBound,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("返回作品详情") }
        }
    }
}
