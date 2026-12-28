package io.github.universalprogressions.nexus.importflow

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.gallerydl.TreeScope

/**
 * 下载页：**队列**，不是一次性的导入表单。
 *
 * 导入的主路径在采集页（点「导入」直接入队）；这一屏负责
 * 看队列、手动贴链接、清除已结束的记录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DanbooruImportScreen(
    vm: DanbooruImportViewModel,
    onBack: () -> Unit,
    /** 保留参数：调用方仍需要「完成后回库」的语义，这里不强制跳转。 */
    onFinished: () -> Unit,
    /** 预填链接（分享/悬浮窗进来时）。 */
    presetUrl: String = "",
    /** 把标签搜索 URL 的查询预填成一条新的收藏。 */
    onSaveFavoriteQuery: (String) -> Unit = {},
    /** 底部常驻导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
) {
    val queue by vm.queue.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    var urlInput by remember(presetUrl) { mutableStateOf(presetUrl) }
    var scope by remember { mutableStateOf(TreeScope.Single) }
    var showAccount by remember { mutableStateOf(false) }

    // 当前输入是什么类型：决定要不要显示「这一张 / 整棵树」。
    // pool / 搜索没有树的概念，显示两个选项只会让人误以为能选。
    val inputRef = remember(urlInput) { DanbooruUrl.parseAny(urlInput.trim()) }
    val showScopeChips = inputRef == null || inputRef is DanbooruPostRef
    val needsPreview = inputRef != null &&
        !(inputRef is DanbooruPostRef && scope == TreeScope.Single)

    // 从画集页的「导入画集」进来时，pool 链接已经预填好；
    // 自动预览数量（只拉元数据，不下载），用户确认后才入队。
    LaunchedEffect(presetUrl) {
        val ref = DanbooruUrl.parseAny(presetUrl.trim())
        if (ref is DanbooruPoolRef || ref is DanbooruSearchRef) {
            vm.preview(presetUrl.trim(), TreeScope.Single)
        }
    }

    // 多选：长按进入，点选切换，顶栏删除。
    //
    // 为什么需要：失败的任务不一定都想重试 —— 有的就是永远跑不通
    //（比如粘错了链接）。一条条删很累，得能批量清。
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun exitSelection() {
        selecting = false
        selected = emptySet()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(if (selecting) "已选 ${selected.size}" else "下载") },
                navigationIcon = {
                    IconButton(
                        onClick = { if (selecting) exitSelection() else onBack() },
                    ) {
                        Icon(
                            if (selecting) {
                                Icons.Default.Close
                            } else {
                                Icons.AutoMirrored.Filled.ArrowBack
                            },
                            contentDescription = if (selecting) "退出选择" else "返回",
                        )
                    }
                },
                actions = {
                    if (selecting) {
                        IconButton(
                            onClick = {
                                vm.remove(selected)
                                exitSelection()
                            },
                            enabled = selected.isNotEmpty(),
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "删除所选")
                        }
                    } else {
                        IconButton(onClick = { showAccount = true }) {
                            Icon(Icons.Default.AccountCircle, contentDescription = "Danbooru 账号")
                        }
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
                text = "在「采集」里看到想留的，点「导入」就会排到这里；" +
                    "也可以直接粘贴帖子、画集（pools/123）或标签搜索（posts?tags=…）链接。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Danbooru 链接") },
                placeholder = {
                    Text("https://danbooru.donmai.us/pools/32863")
                },
                singleLine = true,
            )

            if (showScopeChips) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = scope == TreeScope.Single,
                        onClick = { scope = TreeScope.Single },
                        label = { Text("这一张") },
                    )
                    FilterChip(
                        selected = scope == TreeScope.WholeTree,
                        onClick = { scope = TreeScope.WholeTree },
                        label = { Text("整棵树") },
                    )
                }
            } else {
                Text(
                    text = "画集 / 标签搜索会导入全部匹配的图片；下一步会先显示数量。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Button(
                onClick = {
                    val raw = urlInput.trim()
                    val ref = DanbooruUrl.parseAny(raw)
                    when {
                        // 不认识的链接：仍然入队并标 Failed，让用户看到原因
                        ref == null -> vm.enqueue(raw, scope)

                        // 单帖：1 张，不需要预览确认
                        ref is DanbooruPostRef && scope == TreeScope.Single -> {
                            vm.enqueue(raw, scope)
                            urlInput = ""
                        }

                        // pool / 搜索 / 整棵树：先统计数量，确认后才入队
                        else -> vm.preview(raw, scope)
                    }
                },
                enabled = urlInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (needsPreview) "预览并加入队列" else "加入队列")
            }

            // 预览浮层：只统计，不下载。确认后才真正入队。
            preview?.let { p ->
                val searchTags = (DanbooruUrl.parseAny(p.url) as? DanbooruSearchRef)?.tags
                AlertDialog(
                    onDismissRequest = vm::dismissPreview,
                    title = { Text("确认导入") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(p.label, style = MaterialTheme.typography.titleSmall)
                            when {
                                p.loading -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Text("正在统计数量…")
                                }

                                p.error != null -> Text(
                                    text = p.error,
                                    color = MaterialTheme.colorScheme.error,
                                )

                                else -> Text("共 ${p.count} 张图片。加入队列后才会开始下载。")
                            }
                            if (!searchTags.isNullOrBlank()) {
                                Text(
                                    text = "标签查询：$searchTags",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = {
                                        vm.dismissPreview()
                                        onSaveFavoriteQuery(searchTags)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("收藏此查询")
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                vm.enqueue(p.url, p.scope)
                                vm.dismissPreview()
                                urlInput = ""
                            },
                            enabled = !p.loading && p.error == null,
                        ) {
                            Text("加入下载队列")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = vm::dismissPreview) { Text("取消") }
                    },
                )
            }

            if (queue.isEmpty()) {
                Text(
                    text = "队列是空的。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "队列（${queue.count { it.isActive }} 进行中）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (queue.any { !it.isActive }) {
                        TextButton(onClick = vm::clearFinished) { Text("清除已结束") }
                    }
                }

                queue.forEach { task ->
                    val canSelect = task.status != TaskStatus.Fetching &&
                        task.status != TaskStatus.Downloading
                    TaskCard(
                        task = task,
                        selecting = selecting,
                        selected = task.id in selected,
                        canSelect = canSelect,
                        onRemove = { vm.remove(task.id) },
                        onRetry = { vm.retry(task.id) },
                        onClick = {
                            if (selecting && canSelect) {
                                selected = if (task.id in selected) {
                                    selected - task.id
                                } else {
                                    selected + task.id
                                }
                            }
                        },
                        onLongClick = {
                            if (canSelect) {
                                selecting = true
                                selected = selected + task.id
                            }
                        },
                    )
                }
            }
        }
    }

    if (showAccount) {
        DanbooruAccountDialog(onDismiss = { showAccount = false })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskCard(
    task: ImportTask,
    selecting: Boolean,
    selected: Boolean,
    canSelect: Boolean,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                enabled = canSelect || selecting,
            ),
        colors = if (selected) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            )
        } else {
            CardDefaults.cardColors()
        },
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val label = DanbooruUrl.parseAny(task.url)
                    ?.let(DanbooruUrl::labelOf) ?: task.url
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
                if (task.status == TaskStatus.Queued) {
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Default.Close, contentDescription = "移出队列")
                    }
                } else if (!selecting && canRetry(task)) {
                    // 失败 / 部分失败：留一个明确的重试入口。
                    IconButton(onClick = onRetry) {
                        Icon(Icons.Default.Refresh, contentDescription = "重试失败的任务")
                    }
                }
            }

            Text(
                text = statusText(task),
                style = MaterialTheme.typography.bodySmall,
                color = if (task.status == TaskStatus.Failed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

            if (task.status == TaskStatus.Downloading && task.total > 0) {
                LinearProgressIndicator(
                    progress = { task.done.toFloat() / task.total },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            task.failed.take(3).forEach { failure ->
                Text(
                    text = "· $failure",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun statusText(task: ImportTask): String = when (task.status) {
    TaskStatus.Queued -> "排队中"
    TaskStatus.Fetching -> "正在查找相关的图片…"
    TaskStatus.Downloading -> "下载中 ${task.done} / ${task.total}"
    TaskStatus.Done -> buildString {
        append("完成：成功 ${task.succeeded} 张")
        if (task.skipped > 0) append("，跳过 ${task.skipped} 张（已存在）")
        if (task.failed.isNotEmpty()) append("，失败 ${task.failed.size} 张")
    }
    TaskStatus.Failed -> "失败：${task.error ?: "未知原因"}"
}

/** 能重试：整条失败，或者「完成了但有失败张」。 */
private fun canRetry(task: ImportTask): Boolean =
    task.status == TaskStatus.Failed ||
        (task.status == TaskStatus.Done && task.failed.isNotEmpty())
