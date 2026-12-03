package io.github.universalprogressions.nexus.importflow

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    /** 底部常驻导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
) {
    val queue by vm.queue.collectAsStateWithLifecycle()
    var urlInput by remember(presetUrl) { mutableStateOf(presetUrl) }
    var scope by remember { mutableStateOf(TreeScope.Single) }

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
                    "也可以直接粘贴一个链接。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Danbooru 链接") },
                placeholder = { Text("https://danbooru.donmai.us/posts/…") },
                singleLine = true,
            )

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

            Button(
                onClick = {
                    vm.enqueue(urlInput.trim(), scope)
                    urlInput = ""
                },
                enabled = urlInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("加入队列")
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
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskCard(
    task: ImportTask,
    selecting: Boolean,
    selected: Boolean,
    canSelect: Boolean,
    onRemove: () -> Unit,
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
                val label = DanbooruUrl.parse(task.url)?.postId?.let { "post $it" } ?: task.url
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
                if (task.status == TaskStatus.Queued) {
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Default.Close, contentDescription = "移出队列")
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
        if (task.failed.isNotEmpty()) append("，失败 ${task.failed.size} 张")
    }
    TaskStatus.Failed -> "失败：${task.error ?: "未知原因"}"
}
