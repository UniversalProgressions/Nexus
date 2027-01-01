package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.download.DownloadQueueBus
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.queue.TaskStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PoolDetailScreen(
    vm: PoolDetailViewModel,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    /** 点开第 index 个成员进入大图查看器，按 Pool 成员顺序左右翻看。 */
    onOpenMember: (Int) -> Unit = {},
    /** 把 Danbooru pool 的更新同步任务加入统一队列。参数是远端 pool URL。 */
    onSyncDanbooruPool: (String) -> Unit = {},
    /** 重试上一次失败的 pool 同步任务；失败任务会挡住同 dedupeKey 的新入队。 */
    onRetryDanbooruPoolSync: (String) -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val queue by DownloadQueueBus.queue.collectAsStateWithLifecycle()
    val syncTask = remember(queue, state.danbooruPoolId) {
        state.danbooruPoolId?.let { id -> findLatestDanbooruPoolSyncTask(queue.tasks, id) }
    }
    val syncActive = isActivePoolSyncTask(syncTask)
    val openedAt = remember { System.currentTimeMillis() }
    var reloadedSyncVersion by remember { mutableStateOf<Long?>(null) }
    // 同步在统一下载队列里执行；完成后刷新当前 Pool（成员/顺序/来源 metadata 可能已变）。
    LaunchedEffect(syncTask?.id, syncTask?.status, syncTask?.updatedAt) {
        val task = syncTask ?: return@LaunchedEffect
        if (isTerminalPoolSyncTask(task) &&
            task.updatedAt >= openedAt &&
            reloadedSyncVersion != task.updatedAt
        ) {
            reloadedSyncVersion = task.updatedAt
            vm.reload()
        }
    }
    var pickerOpen by remember { mutableStateOf(false) }
    var deleteConfirm by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var noteOpen by remember { mutableStateOf(false) }
    var noteText by remember { mutableStateOf("") }
    var tagsOpen by remember { mutableStateOf(false) }
    var newTagText by remember { mutableStateOf("") }
    var artistsOpen by remember { mutableStateOf(false) }
    var artistIdText by remember { mutableStateOf("") }
    LaunchedEffect(state.deleted) {
        if (state.deleted) onDeleted()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        state.displayTitle.ifBlank { "Pool" },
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
        bottomBar = {
            val pool = state.pool
            if (pool != null) {
                PoolActionToolbar(
                    isUserPool = state.isUserPool,
                    canAddAsset = state.canAddAsset,
                    onEditNote = {
                        noteText = state.note
                        noteOpen = true
                    },
                    onEditTags = { tagsOpen = true },
                    onEditArtists = { artistsOpen = true },
                    onAddAsset = { pickerOpen = true },
                    onRename = {
                        renameText = pool.title
                        renameOpen = true
                    },
                    onDelete = { deleteConfirm = true },
                    sort = state.sort,
                    onSelectSort = vm::setSort,
                    danbooruPoolId = state.danbooruPoolId,
                    syncActive = syncActive,
                    auditRunning = state.auditRunning,
                    onSyncDanbooruPool = {
                        val failed = syncTask?.takeIf { it.status == TaskStatus.Failed }
                        if (failed != null) {
                            onRetryDanbooruPoolSync(failed.id)
                        } else {
                            state.danbooruPoolUrl?.let(onSyncDanbooruPool)
                        }
                    },
                    onAuditDanbooruPool = vm::auditDanbooruPool,
                )
            }
        },
    ) { innerPadding ->
        when {
            state.loading && state.pool == null -> {
                Column(
                    modifier = Modifier.padding(innerPadding).fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator()
                }
            }
            state.error != null && state.pool == null -> {
                Column(
                    modifier = Modifier.padding(innerPadding).fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("读取 Pool 失败", style = MaterialTheme.typography.titleMedium)
                    Text(state.error ?: "", style = MaterialTheme.typography.bodySmall)
                }
            }
            else -> {
                val pool = state.pool ?: return@Scaffold
                Column(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = pool.kind.label(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = if (pool.authority == PoolAuthority.Source) "来源" else "用户",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                        Text(
                            text = "${state.members.size} 项",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.note.isNotBlank()) {
                        Text(
                            text = state.note,
                            modifier = Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.userTags.isNotEmpty()) {
                        Text(
                            text = "用户标签：" + state.userTags.joinToString("、") { it.name },
                            modifier = Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.sourceArtists.isNotEmpty()) {
                        Text(
                            text = "来源 artists：" + state.sourceArtists.joinToString("、") { it.name },
                            modifier = Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.userArtists.isNotEmpty()) {
                        Text(
                            text = "用户 artists：" + state.userArtists.joinToString("、") { it.name },
                            modifier = Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.error != null) {
                        Text(
                            text = state.error ?: "",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (state.auditRunning) {
                        Text(
                            text = "正在全量核对远端画集…",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    syncTask?.let { task ->
                        Text(
                            text = describeDanbooruPoolSyncTask(task),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = when {
                                task.status == TaskStatus.Failed -> MaterialTheme.colorScheme.error
                                isActivePoolSyncTask(task) -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    if (state.members.isEmpty()) {
                        Text(
                            "这个 Pool 还没有成员",
                            modifier = Modifier.padding(24.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        LazyVerticalGrid(
                            modifier = Modifier.fillMaxSize(),
                            columns = GridCells.Adaptive(minSize = 140.dp),
                            contentPadding = PaddingValues(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            gridItemsIndexed(
                                state.members,
                                key = { _, asset -> asset.id.asUuidString() },
                            ) { index, asset ->
                                PoolMemberCard(
                                    asset = asset,
                                    position = index,
                                    work = state.memberWorks[asset.id],
                                    canRemove = state.isUserPool,
                                    onOpen = { onOpenMember(index) },
                                    onRemove = { vm.removeAsset(asset.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (pickerOpen) {
        val memberIds = state.members.map { it.id }.toSet()
        val candidates = state.allAssets.filterNot { it.id in memberIds }
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text("添加 Asset") },
            text = {
                if (candidates.isEmpty()) {
                    Text("没有可添加的 Asset")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        items(candidates, key = { it.id.asUuidString() }) { asset ->
                            Text(
                                text = asset.path?.substringAfterLast('/') ?: asset.contentHashHex.take(12),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    vm.addAsset(asset.id)
                                    pickerOpen = false
                                }.padding(vertical = 12.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickerOpen = false }) { Text("关闭") }
            },
        )
    }
    if (deleteConfirm) {
        AlertDialog(
            onDismissRequest = { deleteConfirm = false },
            title = { Text("删除这个用户 Pool？") },
            text = { Text("只删除 Pool 及其成员引用和用户标签，不会删除 Asset、Work 或文件。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirm = false
                        vm.deletePool()
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirm = false }) { Text("取消") }
            },
        )
    }
    if (renameOpen) {
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text("Pool 改名") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("标题") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.renamePool(renameText)
                    renameOpen = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameOpen = false }) { Text("取消") }
            },
        )
    }
    if (noteOpen) {
        AlertDialog(
            onDismissRequest = { noteOpen = false },
            title = { Text("编辑用户备注") },
            text = {
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("备注") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.setNote(noteText)
                    noteOpen = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { noteOpen = false }) { Text("取消") }
            },
        )
    }
    if (tagsOpen) {
        AlertDialog(
            onDismissRequest = { tagsOpen = false },
            title = { Text("编辑用户标签") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = newTagText,
                        onValueChange = { newTagText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("新用户标签") },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            vm.addUserTag(newTagText)
                            newTagText = ""
                        },
                        enabled = newTagText.isNotBlank(),
                    ) {
                        Text("添加标签")
                    }
                    if (state.userTags.isEmpty()) {
                        Text(
                            "还没有用户标签",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.userTags.forEach { tag ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(tag.name, modifier = Modifier.weight(1f))
                            TextButton(onClick = { vm.removeUserTag(tag.tagId) }) {
                                Text("移除")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { tagsOpen = false }) { Text("关闭") }
            },
        )
    }
    if (artistsOpen) {
        AlertDialog(
            onDismissRequest = { artistsOpen = false },
            title = { Text("编辑 Pool artists") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "来源 artists（只读）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (state.sourceArtists.isEmpty()) {
                        Text(
                            "无来源 artists",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.sourceArtists.forEach { artist ->
                        Text("${artist.name} · ${artist.origin}")
                    }
                    Text(
                        "用户 artists",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (state.userArtists.isEmpty()) {
                        Text(
                            "还没有用户 artists",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.userArtists.forEach { artist ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${artist.name} (#${artist.artistId})",
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.removeUserArtist(artist.artistId) }) {
                                Text("移除")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = artistIdText,
                        onValueChange = { artistIdText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Danbooru artist id") },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            val artistId = artistIdText.trim().toLongOrNull()
                            if (artistId != null && artistId > 0) {
                                vm.addUserArtist(artistId)
                                artistIdText = ""
                            }
                        },
                        enabled = (artistIdText.trim().toLongOrNull() ?: 0L) > 0L,
                    ) {
                        Text("添加用户 artist")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { artistsOpen = false }) { Text("关闭") }
            },
        )
    }
    state.auditReport?.let { report ->
        AlertDialog(
            onDismissRequest = vm::dismissAuditReport,
            title = { Text(if (report.error != null) "全量核对失败" else "全量核对完成") },
            text = {
                Text(
                    text = formatDanbooruPoolAuditReport(report),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = vm::dismissAuditReport) { Text("好") }
            },
        )
    }
}

internal fun formatDanbooruPoolAuditReport(report: DanbooruPoolAuditReport): String {
    report.error?.let { return it }
    return buildString {
        append("画集：")
        append(report.remoteName.ifBlank { "pool ${report.remotePoolId}" })
        append("（#")
        append(report.remotePoolId)
        append("）\n核对时间：")
        append(report.auditedAt)
        append("\n远端 post ")
        append(report.remotePostCount)
        append(" 条；本地成员 ")
        append(report.localMemberCount)
        append(" 条；本地已有完整内容 ")
        append(report.remotePostCount - report.missingLocalContentIds.size)
        append(" 条。")
        append("\n成员顺序：")
        append(if (report.orderMatches) "一致" else "不一致")
        append("\n来源元数据：")
        append(if (report.sourceMetadataOutdated) "需要更新（更新同步会刷新）" else "一致")
        if (report.missingLocalContentIds.isNotEmpty()) {
            append("\n本地缺失/不完整（不自动下载）：")
            append(poolIdPreview(report.missingLocalContentIds))
        }
        if (report.missingFromPoolIds.isNotEmpty()) {
            append("\n远端有但不在当前本地 Pool 成员里：")
            append(poolIdPreview(report.missingFromPoolIds))
        }
        if (report.extraLocalMemberIds.isNotEmpty()) {
            append("\n本地成员中远端已不再包含：")
            append(poolIdPreview(report.extraLocalMemberIds))
        }
        if (report.unmappedLocalMembers > 0) {
            append("\n无法映射到 Danbooru post 的本地成员：")
            append(report.unmappedLocalMembers)
            append(" 个")
        }
        if (report.missingLocalContentIds.isEmpty() &&
            report.missingFromPoolIds.isEmpty() &&
            report.extraLocalMemberIds.isEmpty() &&
            report.unmappedLocalMembers == 0 &&
            report.orderMatches &&
            !report.sourceMetadataOutdated
        ) {
            append("\n未发现差异。")
        }
        append("\n仅报告差异，不删除、不下载、不修改本地作品。")
    }
}

private fun poolIdPreview(ids: List<Long>, max: Int = 8): String =
    ids.take(max).joinToString(", ") +
        if (ids.size > max) " … 另有 ${ids.size - max} 条" else ""

@Composable
private fun PoolActionToolbar(
    isUserPool: Boolean,
    canAddAsset: Boolean,
    danbooruPoolId: Long?,
    syncActive: Boolean,
    auditRunning: Boolean,
    onSyncDanbooruPool: () -> Unit,
    onAuditDanbooruPool: () -> Unit,
    onEditNote: () -> Unit,
    onEditTags: () -> Unit,
    onEditArtists: () -> Unit,
    onAddAsset: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    sort: PoolMemberSort,
    onSelectSort: (PoolMemberSort) -> Unit,
) {
    var sortExpanded by remember { mutableStateOf(false) }
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        // 右利手：工具栏整体靠右；Danbooru pool 操作变多时换行而不隐藏任何按钮。
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (danbooruPoolId != null) {
                val busy = syncActive || auditRunning
                ToolbarAction(
                    "更新同步",
                    onClick = onSyncDanbooruPool,
                    enabled = !busy,
                )
                ToolbarAction(
                    if (auditRunning) "核对中…" else "全量核对",
                    onClick = onAuditDanbooruPool,
                    enabled = !busy,
                )
            }
            ToolbarAction("编辑备注", onEditNote)
            ToolbarAction("编辑标签", onEditTags)
            ToolbarAction("编辑 artists", onEditArtists)
            if (canAddAsset) ToolbarAction("添加 Asset", onAddAsset)
            if (isUserPool) {
                ToolbarAction("改名", onRename)
                ToolbarAction("删除 Pool", onDelete, error = true)
            }
            Box {
                ToolbarAction("排序", onClick = { sortExpanded = true })
                DropdownMenu(
                    expanded = sortExpanded,
                    onDismissRequest = { sortExpanded = false },
                ) {
                    PoolMemberSort.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.label) },
                            onClick = {
                                onSelectSort(option)
                                sortExpanded = false
                            },
                            leadingIcon = {
                                if (option == sort) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = "当前排序",
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolbarAction(
    label: String,
    onClick: () -> Unit,
    error: Boolean = false,
    enabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = if (error) {
            ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
        } else {
            ButtonDefaults.textButtonColors()
        },
    ) {
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun PoolMemberCard(
    asset: AssetLibrarySummary,
    position: Int,
    work: WorkSummary?,
    canRemove: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        if (work != null) {
            // 有对应 Work 的成员（Danbooru post 等）直接复用库页作品卡片。
            WorkCard(
                card = LibraryCard(root = work, members = listOf(work)),
                selecting = false,
                selected = false,
                onClick = onOpen,
                onLongClick = {},
            )
        } else {
            PoolAssetCard(asset = asset, position = position, onClick = onOpen)
        }

        if (canRemove) {
            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "移出 Pool",
                    tint = Color.White,
                )
            }
        }
    }
}

/** 没有对应 Work 的裸 Asset 成员：显示顺序与来源，而不是文件名或哈希。 */
@Composable
private fun PoolAssetCard(
    asset: AssetLibrarySummary,
    position: Int,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
    ) {
        Column {
            CoverImage(
                path = asset.path,
                contentDescription = "第 ${position + 1} 项",
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.7f)
                    .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)),
            )
            Column(Modifier.padding(8.dp)) {
                Text(
                    text = "第 ${position + 1} 项",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (asset.fileSourceSite == "local") {
                        "本地"
                    } else {
                        librarySourceLabel(asset.fileSourceSite)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
