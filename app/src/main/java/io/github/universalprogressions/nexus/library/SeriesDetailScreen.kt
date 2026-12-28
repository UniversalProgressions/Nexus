package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id

/**
 * Danbooru 虚拟系列详情：展示当前本地关系树的全部成员。
 *
 * 成员顺序就是查看器的 DFS 先序；筛选命中时高亮命中的 work（全部成员仍展示）。
 * 删除分两种粒度：
 * - 选成员：点顶栏「选择成员」或多选，删单张/选中的几张；
 * - 顶栏垃圾桶：删整个系列（当前树全部成员）。
 *
 * 虚拟系列本身不是 Work，这里删除的永远是真实 member work；系列随后由
 * `LibraryViewModel.reload()` 重新从 work_edge 推导。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeriesDetailScreen(
    vm: LibraryViewModel,
    /** 进入系列时的根 work id；补全 parent 后它可能变成普通成员，所以按成员包含关系查找。 */
    seriesKey: Id,
    onBack: () -> Unit,
    onOpenWork: (WorkSummary) -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()

    val card = state.allCards.firstOrNull { candidate ->
        candidate.key == seriesKey || candidate.members.any { it.id == seriesKey }
    }
    val filteredCard = card?.let { current ->
        state.cards.firstOrNull { it.key == current.key }
    }
    val filterActive = state.query.isNotBlank() || state.tagFilters.isNotEmpty()
    val matchedIds = filteredCard?.matchedWorkIds.orEmpty()

    var selecting by rememberSaveable { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<Id>()) }
    var everHadCard by rememberSaveable { mutableStateOf(card != null) }

    // 删除后重读库：系列可能拆散或根变化。旧 key 找不到卡时自动退回库页面，
    // 删除结果汇总由库页面继续展示（状态在 ViewModel 里）。
    LaunchedEffect(card) {
        if (card != null) everHadCard = true
    }
    LaunchedEffect(card, state.loading, state.deleting, everHadCard) {
        if (everHadCard && card == null && !state.loading && !state.deleting) {
            onBack()
        }
    }
    LaunchedEffect(card?.members?.map { it.id }) {
        val valid: Set<Id> = card?.members?.mapTo(hashSetOf()) { it.id } ?: emptySet()
        if (selectedIds.any { it !in valid }) selectedIds = selectedIds.intersect(valid)
        if (card == null) selecting = false
    }

    LibraryDeleteDialogs(
        vm = vm,
        onDeleteConfirmed = {
            selecting = false
            selectedIds = emptySet()
        },
    )

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when {
                            card == null -> "系列"
                            selecting -> "已选 ${selectedIds.size} / ${card.members.size}"
                            else -> "${card.root.title} · ${card.members.size} 张"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (selecting) {
                                selecting = false
                                selectedIds = emptySet()
                            } else {
                                onBack()
                            }
                        },
                    ) {
                        Icon(
                            imageVector = if (selecting) {
                                Icons.Default.Close
                            } else {
                                Icons.AutoMirrored.Filled.ArrowBack
                            },
                            contentDescription = if (selecting) "退出选择" else "返回",
                        )
                    }
                },
                actions = {
                    if (card != null) {
                        if (selecting) {
                            val allSelected = selectedIds.size == card.members.size
                            TextButton(
                                onClick = {
                                    selectedIds = if (allSelected) {
                                        emptySet()
                                    } else {
                                        card.members.mapTo(hashSetOf()) { it.id }
                                    }
                                },
                            ) {
                                Text(if (allSelected) "取消全选" else "全选")
                            }
                            IconButton(
                                onClick = { vm.requestDelete(selectedIds.toList()) },
                                enabled = selectedIds.isNotEmpty() && !state.deleting,
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "删除选中的成员")
                            }
                        } else {
                            IconButton(onClick = { selecting = true }) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = "选择成员",
                                )
                            }
                            IconButton(
                                onClick = { vm.requestDelete(card.members.map { it.id }) },
                                enabled = !state.deleting,
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "删除整个系列")
                            }
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
        ) {
            if (card == null) {
                if (state.loading) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                } else {
                    Text(
                        text = "这个系列不存在或已被删除",
                        modifier = Modifier.align(Alignment.Center),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    if (filterActive) {
                        Text(
                            text = "当前筛选命中 ${matchedIds.size} 张，已高亮；全部 ${card.members.size} 张仍在。",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 140.dp),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(
                            items = card.members,
                            key = { _, work -> work.id.asUuidString() },
                        ) { _, work ->
                            SeriesMemberCard(
                                work = work,
                                isRoot = work.id == card.root.id,
                                selected = work.id in selectedIds,
                                selecting = selecting,
                                matched = work.id in matchedIds,
                                onClick = {
                                    if (selecting) {
                                        selectedIds = if (work.id in selectedIds) {
                                            selectedIds - work.id
                                        } else {
                                            selectedIds + work.id
                                        }
                                    } else {
                                        onOpenWork(work)
                                    }
                                },
                                onLongClick = {
                                    if (!selecting) {
                                        selecting = true
                                        selectedIds = setOf(work.id)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SeriesMemberCard(
    work: WorkSummary,
    isRoot: Boolean,
    selected: Boolean,
    selecting: Boolean,
    matched: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val clickable = Modifier.combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick,
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(clickable),
        shape = RoundedCornerShape(10.dp),
        colors = when {
            selected -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            )
            matched -> CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            )
            else -> CardDefaults.cardColors()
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

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isRoot) {
                        BadgeText("根")
                    }
                    if (matched) {
                        BadgeText("匹配")
                    }
                }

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
                val sourceBadges = librarySourceBadges(work)
                Text(
                    text = sourceBadges.joinToString(" · ").ifBlank { "${work.memberCount} 页" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BadgeText(text: String) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .background(
                color = Color.Black.copy(alpha = 0.6f),
                shape = RoundedCornerShape(4.dp),
            )
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}
