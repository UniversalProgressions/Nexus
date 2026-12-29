package io.github.universalprogressions.nexus.favorites

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.download.DownloadQueueService
import io.github.universalprogressions.nexus.importer.favorites.FavoriteMeta
import io.github.universalprogressions.nexus.importer.favorites.FavoriteRecord
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.library.CoverImage

/**
 * 收藏查询列表。每个收藏是「一条 Danbooru 查询 + 一段 Markdown 备注」。
 *
 * 从库页顶栏进入；点卡片编辑，FAB 新建。删除只删除收藏定义，
 * **不会删除已经下载的作品**。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(
    vm: FavoritesViewModel,
    onBack: () -> Unit,
    onOpenFavorite: (String) -> Unit,
    onOpenLibrary: (String) -> Unit,
    onCreate: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val syncStates by vm.syncStates.collectAsStateWithLifecycle()
    val backupResult by vm.backupResult.collectAsStateWithLifecycle()
    val auditRunningId by vm.auditRunningId.collectAsStateWithLifecycle()
    val auditReport by vm.auditReport.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<FavoriteRecord?>(null) }
    var importFiles by remember { mutableStateOf<List<java.io.File>?>(null) }
    var listFilter by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    var pendingSyncId by remember { mutableStateOf<String?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        pendingSyncId?.let { DownloadQueueService.enqueueFavorite(context, it) }
        pendingSyncId = null
    }
    val anySyncRunning = syncStates.values.any { it.running }
    val auditBusy = auditRunningId != null
    val filteredRecords = state.records.filter {
        favoriteMatchesSearch(it.meta.title, it.note, listFilter)
    }
    val thumbnailRevision = state.thumbnailRevision

    LaunchedEffect(anySyncRunning) {
        if (!anySyncRunning) vm.reload()
    }

    fun requestSync(id: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // 拒绝也不阻塞同步；只是通知栏不会显示进度。
            pendingSyncId = id
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            DownloadQueueService.enqueueFavorite(context, id)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("收藏") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = vm::exportBackup) {
                        Icon(Icons.Default.FileDownload, contentDescription = "导出收藏")
                    }
                    IconButton(onClick = {
                        val files = vm.listBackupFiles()
                        if (files.isEmpty()) {
                            vm.reportBackupError("Nexus/backups 里没有找到 favorites-*.json 备份")
                        } else {
                            importFiles = files
                        }
                    }) {
                        Icon(Icons.Default.FileUpload, contentDescription = "导入收藏")
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onCreate,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("新建收藏") },
            )
        },
    ) { innerPadding ->
        when {
            state.loading && state.records.isEmpty() && state.error == null -> {
                Box(
                    modifier = Modifier.padding(innerPadding).fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            state.error != null && state.records.isEmpty() -> {
                Column(
                    modifier = Modifier.padding(innerPadding).fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("读取收藏失败", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = state.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Button(
                        onClick = vm::reload,
                        modifier = Modifier.padding(top = 16.dp),
                    ) {
                        Text("重试")
                    }
                }
            }

            state.records.isEmpty() && state.problems.isEmpty() -> {
                Column(
                    modifier = Modifier.padding(innerPadding).fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("还没有收藏查询", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "把常用的 Danbooru 标签或 AND / OR 组合存在这里。\n" +
                            "收藏会保存成库根目录下的 favorites/<id>/。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Button(
                        onClick = onCreate,
                        modifier = Modifier.padding(top = 16.dp),
                    ) {
                        Text("新建收藏")
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.padding(innerPadding).fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.error != null) {
                        item {
                            Text(
                                text = state.error.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (state.problems.isNotEmpty()) {
                        item { FavoriteProblemsCard(vm) }
                    }
                    if (state.records.isNotEmpty()) {
                        item {
                            OutlinedTextField(
                                value = listFilter,
                                onValueChange = { listFilter = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                placeholder = { Text("按标题或描述搜索收藏") },
                                trailingIcon = if (listFilter.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { listFilter = "" }) {
                                            Icon(Icons.Default.Clear, contentDescription = "清空收藏搜索")
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                    if (filteredRecords.isEmpty() && listFilter.isNotBlank()) {
                        item {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("没有匹配的收藏", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "试试换个标题或描述关键词。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                TextButton(onClick = { listFilter = "" }) { Text("清除搜索") }
                            }
                        }
                    }
                    items(filteredRecords, key = { it.meta.id }) { record ->
                        LaunchedEffect(
                            record.meta.id,
                            record.meta.query,
                            record.meta.site,
                            thumbnailRevision,
                        ) {
                            vm.ensureThumbnail(record.meta.id)
                        }
                        val thumbnailSlot = state.thumbnailSlots[record.meta.id]
                        FavoriteCard(
                            record = record,
                            thumbnail = thumbnailSlot
                                ?.takeIf { it.key == favoriteThumbnailKey(record) }
                                ?.thumbnail,
                            syncStatus = syncStates[record.meta.id],
                            syncBusy = anySyncRunning || auditBusy,
                            auditRunning = auditRunningId == record.meta.id,
                            auditEnabled = !anySyncRunning && !auditBusy,
                            onOpen = { onOpenFavorite(record.meta.id) },
                            onOpenLibrary = { onOpenLibrary(record.meta.query) },
                            onSync = { requestSync(record.meta.id) },
                            onAudit = { vm.audit(record.meta.id) },
                            onDelete = { pendingDelete = record },
                        )
                    }
                    item {
                        Text(
                            text = "小米 / HyperOS 若锁屏后同步停住：请在系统应用信息里把省电策略设为" +
                                "「无限制」并允许自启动。前台服务与 WakeLock 仍可能被系统的 greeze 冻结。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        TextButton(
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:$context.packageName"),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            },
                        ) {
                            Text("打开应用设置")
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { record ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除收藏？") },
            text = {
                Text(
                    "会删除这条收藏的 meta.json 和 note.md；已经下载到库里的作品不会被删除。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        vm.delete(record.meta.id)
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }

    backupResult?.let { result ->
        AlertDialog(
            onDismissRequest = vm::dismissBackupResult,
            title = { Text(if (result.success) "完成" else "操作失败") },
            text = { Text(result.message) },
            confirmButton = {
                TextButton(onClick = vm::dismissBackupResult) { Text("好") }
            },
        )
    }

    auditReport?.let { report ->
        AlertDialog(
            onDismissRequest = vm::dismissAuditReport,
            title = { Text(if (report.error != null) "全量核对失败" else "全量核对完成") },
            text = { Text(formatAuditReport(report), style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                TextButton(onClick = vm::dismissAuditReport) { Text("好") }
            },
        )
    }

    importFiles?.let { files ->
        AlertDialog(
            onDismissRequest = { importFiles = null },
            title = { Text("选择收藏备份") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    files.forEach { file ->
                        TextButton(
                            onClick = {
                                importFiles = null
                                vm.restoreBackupFile(file)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("${file.name}（${file.length()} 字节）")
                        }
                    }
                    Text(
                        text = "备份位于 Nexus/backups/。只恢复缺失的收藏 id，不会覆盖已有收藏。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { importFiles = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FavoriteCard(
    record: FavoriteRecord,
    thumbnail: FavoriteThumbnail?,
    syncStatus: FavoriteSyncStatus?,
    syncBusy: Boolean,
    auditRunning: Boolean,
    auditEnabled: Boolean,
    onOpen: () -> Unit,
    onOpenLibrary: () -> Unit,
    onSync: () -> Unit,
    onAudit: () -> Unit,
    onDelete: () -> Unit,
) {
    val meta = record.meta
    val category = meta.singleTagOrNull()
        ?.let { meta.keywordCategories[it] }
        ?.let(TagCategory::fromWireName)
        ?.takeIf { it != TagCategory.Unknown }
    val libraryFilter = if (meta.site.trim() == LibraryPath.SITE_DANBOORU) {
        favoriteLibraryFilter(meta.query, LibraryPath.SITE_DANBOORU)
    } else {
        null
    }
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            FavoriteThumbnailBox(
                thumbnail = thumbnail,
                title = meta.title.ifBlank { "未命名收藏" },
                clickable = libraryFilter != null,
                onClick = onOpenLibrary,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = meta.title.ifBlank { "未命名收藏" },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (category != null) {
                            TagCategoryBadge(category)
                        }
                    }
                    Text(
                        text = meta.query,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp, end = 12.dp),
                    )
                    if (meta.singleTagOrNull() == null && meta.keywords.isNotEmpty()) {
                        FavoriteKeywords(meta)
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "删除收藏")
                }
            }

            notePreview(record.note)?.let { preview ->
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp, end = 12.dp),
                )
            }

            Text(
                text = buildString {
                    append("创建于 ")
                    append(meta.createdAt)
                    append(if (meta.sync.lastSyncedAt == null) " · 尚未同步" else " · 已同步")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, end = 12.dp),
            )

            if (syncStatus?.running == true) {
                Row(
                    modifier = Modifier.padding(top = 4.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        text = if (syncStatus.total == 0) {
                            "正在读取匹配结果…"
                        } else {
                            "正在同步 ${syncStatus.done}/${syncStatus.total}，已下载 ${syncStatus.downloaded}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                syncStatus?.error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp, end = 12.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onSync,
                        enabled = !syncBusy,
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (meta.sync.lastSyncedAt == null) "开始同步" else "检查更新",
                        )
                    }
                    TextButton(
                        onClick = onAudit,
                        enabled = auditEnabled && !auditRunning,
                    ) {
                        Text(if (auditRunning) "核对中…" else "全量核对")
                    }
                }
            }
            }
        }
    }
}

/**
 * 收藏卡片左侧的缩略图。只有查询能无损映射到库筛选时才可点。
 *
 * CoverImage 会自己处理普通图片、动图、视频首帧和缓存。
 */
@Composable
private fun FavoriteThumbnailBox(
    thumbnail: FavoriteThumbnail?,
    title: String,
    clickable: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(88.dp)
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (clickable) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                },
            ),
    ) {
        CoverImage(
            path = thumbnail?.path,
            contentDescription = if (clickable) "按这个收藏的筛选查看库：$title" else null,
            modifier = Modifier.fillMaxSize(),
            targetSize = 256,
        )
        if (clickable) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(22.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FavoriteKeywords(meta: FavoriteMeta) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        meta.keywords.forEach { keyword ->
            val tagName = meta.tagNameOfKeyword(keyword)
            val category = when {
                tagName != null -> meta.keywordCategories[tagName]
                    ?.let(TagCategory::fromWireName)
                    ?.takeIf { it != TagCategory.Unknown }
                ':' in keyword -> TagCategory.Meta
                else -> null
            }
            FavoriteKeywordChip(keyword = keyword, category = category)
        }
    }
}

@Composable
private fun FavoriteKeywordChip(keyword: String, category: TagCategory?) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (category != null) {
                TagCategoryBadge(category)
            }
            Text(
                text = keyword,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun TagCategoryBadge(category: TagCategory) {
    val label = when (category) {
        TagCategory.Character -> "角色"
        TagCategory.Artist -> "作者"
        TagCategory.Copyright -> "作品"
        TagCategory.General -> "通用"
        TagCategory.Meta -> "元数据"
        TagCategory.Unknown -> "未知"
    }
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (category) {
        TagCategory.Character -> colors.primaryContainer to colors.onPrimaryContainer
        TagCategory.Artist -> colors.tertiaryContainer to colors.onTertiaryContainer
        TagCategory.Copyright -> colors.secondaryContainer to colors.onSecondaryContainer
        TagCategory.General, TagCategory.Meta, TagCategory.Unknown ->
            colors.surfaceVariant to colors.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = container,
        contentColor = content,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun FavoriteProblemsCard(vm: FavoritesViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "有 ${state.problems.size} 个收藏无法读取（不会自动删除目录）",
                style = MaterialTheme.typography.bodySmall,
            )
            state.problems.take(4).forEach { problem ->
                Text(
                    text = "${problem.directory}：${problem.reason}",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            if (state.problems.size > 4) {
                Text(
                    text = "……另有 ${state.problems.size - 4} 个",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

private fun notePreview(note: String): String? =
    note.lineSequence()
        .map { it.trim().trimStart('#').trim() }
        .firstOrNull { it.isNotEmpty() }
        ?.take(160)

private fun formatAuditReport(report: FavoriteAuditReport): String {
    report.error?.let { return it }
    return buildString {
        append("收藏：")
        append(report.query)
        append("\n核对时间：")
        append(report.auditedAt)
        append("\n远端匹配 ")
        append(report.remoteCount)
        append(" 条；本地存在 ")
        append(report.localPresentCount)
        append(" 条；本地缺失 ")
        append(report.missingLocalIds.size)
        append(" 条。")
        if (report.firstBaseline) {
            append("\n首次核对：已建立下一次比较的远端基准，不计算新增/变化/不再返回。")
        } else {
            append("\n相比上次核对（")
            append(report.previousAuditedAt ?: "未知时间")
            append("）：新增 ")
            append(report.newRemoteIds.size)
            append("、变化 ")
            append(report.changedRemoteIds.size)
            append("、不再返回 ")
            append(report.noLongerReturnedIds.size)
            append("。")
            if (report.newRemoteIds.isNotEmpty()) {
                append("\n新增远端 id：")
                append(idPreview(report.newRemoteIds))
            }
            if (report.changedRemoteIds.isNotEmpty()) {
                append("\n更新时间变化 id：")
                append(idPreview(report.changedRemoteIds))
            }
            if (report.noLongerReturnedIds.isNotEmpty()) {
                append("\n不再返回 id：")
                append(idPreview(report.noLongerReturnedIds))
            }
        }
        if (report.missingLocalIds.isNotEmpty()) {
            append("\n本地缺失（不自动下载）：")
            append(idPreview(report.missingLocalIds))
        }
        append("\n仅报告差异，不删除、不下载、不修改本地作品。")
    }
}

private fun idPreview(ids: List<Long>, max: Int = 8): String =
    ids.take(max).joinToString(", ") +
        if (ids.size > max) " … 另有 ${ids.size - max} 条" else ""
