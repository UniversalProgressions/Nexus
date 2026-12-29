package io.github.universalprogressions.nexus.authors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.library.CoverImage
import io.github.universalprogressions.nexus.model.Id

/** 作者页：资料、平台账号与 Danbooru/Pixiv 分类作品列表。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthorDetailScreen(
    vm: AuthorDetailViewModel,
    artistId: Long,
    onBack: () -> Unit,
    onOpenWork: (Id) -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        state.artist?.name ?: "作者 #$artistId",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        bottomBar = bottomBar,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.padding(innerPadding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Danbooru artist #$artistId",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val artist = state.artist
                    if (artist != null) {
                        if (artist.otherNames.isNotEmpty()) {
                            Text("别名：${artist.otherNames.joinToString("、")}")
                        }
                        artist.groupName?.takeIf { it.isNotBlank() }?.let {
                            Text("组合：$it")
                        }
                        if (artist.isDeleted || artist.isBanned) {
                            Text(
                                buildString {
                                    if (artist.isDeleted) append("作者资料已删除 ")
                                    if (artist.isBanned) append("作者已被封禁")
                                },
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    } else {
                        Text("还没有同步作者资料；可点下方“刷新资料”。")
                    }
                    if (state.urls.isNotEmpty()) {
                        Text("平台账号", style = MaterialTheme.typography.titleSmall)
                        state.urls.sortedByDescending { it.isActive }.forEach { url ->
                            Text(
                                "${url.platform}: ${url.url}${if (url.isActive) "" else "（inactive）"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = vm::toggleFollow,
                            enabled = !state.loading,
                        ) { Text(if (state.followed) "取消关注" else "关注作者") }
                        OutlinedButton(
                            onClick = vm::refreshProfile,
                            enabled = !state.refreshing,
                        ) { Text(if (state.refreshing) "刷新中…" else "刷新资料") }
                    }
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    state.error?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.loading) CircularProgressIndicator()
                }
            }

            item {
                SectionTitle("Danbooru 作品（${state.danbooruWorks.size}）")
            }
            if (state.danbooruWorks.isEmpty()) {
                item { EmptySection("暂无 Danbooru 作品。可用上方“回填 Danbooru 作品作者”或等待回填完成。") }
            } else {
                items(state.danbooruWorks, key = { it.id.asUuidString() }) { work ->
                    AuthorWorkCard(work = work, onClick = { onOpenWork(work.id) })
                }
            }

            item {
                SectionTitle("Pixiv 本地补充（${state.pixivWorks.size}）")
            }
            if (state.pixivWorks.isEmpty()) {
                item { EmptySection("暂无 Pixiv 补充。在 Pixiv 作品详情里“重新匹配作者”，确认后才会出现在这里。") }
            } else {
                items(state.pixivWorks, key = { it.id.asUuidString() }) { work ->
                    AuthorWorkCard(work = work, onClick = { onOpenWork(work.id) })
                }
            }

            if (state.otherWorks.isNotEmpty()) {
                item { SectionTitle("其他关联作品（${state.otherWorks.size}）") }
                items(state.otherWorks, key = { it.id.asUuidString() }) { work ->
                    AuthorWorkCard(work = work, onClick = { onOpenWork(work.id) })
                }
            }

            if (!state.loading && state.works.isEmpty()) {
                item {
                    Text(
                        "这个作者还没有关联作品。没有作者关联的作品仍会正常出现在库列表里。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun EmptySection(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AuthorWorkCard(work: AuthorWorkItem, onClick: () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(
                path = work.coverPath,
                contentDescription = work.title,
                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)),
                targetSize = 128,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    work.title.ifBlank { "（无标题）" },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${work.site.label} · ${work.memberCount} 页",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
