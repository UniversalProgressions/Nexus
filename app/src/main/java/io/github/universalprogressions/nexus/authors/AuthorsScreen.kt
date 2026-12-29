package io.github.universalprogressions.nexus.authors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.OutlinedTextField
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

/** 作者中心：关注名单、作者资料入口、Danbooru 作品作者回填。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthorsScreen(
    vm: AuthorsViewModel,
    onBack: () -> Unit,
    onOpenAuthor: (Long) -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("作者") },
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
            Text(
                "关注名单保存在库目录 artists/followed.json（不是数据库表），数据库重建后仍保留。" +
                    "作者身份使用 Danbooru artist id；显示名可随时重新同步。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.artistIdInput,
                    onValueChange = vm::onArtistIdChanged,
                    modifier = Modifier.weight(1f),
                    label = { Text("Danbooru artist id") },
                    singleLine = true,
                )
                Button(
                    onClick = vm::followFromInput,
                    enabled = !state.busy && state.artistIdInput.isNotBlank(),
                ) { Text("关注") }
            }

            Button(
                onClick = vm::backfillFromArtistTags,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.backfilling && !state.busy,
            ) {
                if (state.backfilling) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp).size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(if (state.backfilling) "回填中…" else "回填 Danbooru 作品作者")
            }
            Text(
                "用已审核的 Danbooru artist 标签回填 work_artist；只精确匹配唯一作者名，" +
                    "多候选或未匹配不会猜测，已有手工确认的关联不会被覆盖。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            state.message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            if (state.loading) {
                CircularProgressIndicator()
            } else if (state.authors.isEmpty()) {
                Text(
                    "还没有关注的作者，也没有带作者关联的作品。输入 artist id 或先回填 Danbooru 作品。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                state.authors.forEach { author ->
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(author.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                buildString {
                                    append("#${author.id}")
                                    author.groupName?.takeIf { it.isNotBlank() }?.let {
                                        append(" · 组合 ").append(it)
                                    }
                                    append(" · ").append(if (author.followed) "已关注" else "库中作者")
                                    append(" · ").append(author.workCount).append(" 个作品")
                                    if (!author.profileKnown) append(" · 资料未同步")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { onOpenAuthor(author.id) }) { Text("查看作品") }
                                if (author.followed) {
                                    TextButton(onClick = { vm.unfollow(author.id) }) { Text("取消关注") }
                                } else {
                                    TextButton(onClick = { vm.followExisting(author.id) }) { Text("关注") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
