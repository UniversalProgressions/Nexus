package io.github.universalprogressions.nexus.download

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.queue.TaskStatus

/** 所有来源共用的下载队列页面。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadQueueScreen(
    vm: DownloadQueueViewModel,
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("下载队列") },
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (state.paused) "队列状态：已暂停" else if (state.activeCount > 0) "队列状态：运行中" else "队列状态：空闲",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "进行中 ${state.running.size} · 排队 ${state.queued.size} · 已暂停 ${state.pausedTasks.size} · " +
                    "失败/取消 ${state.failed.size} · 已完成 ${state.completed.size}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.paused) {
                    Button(onClick = vm::resumeAll) { Text("恢复全部队列") }
                } else {
                    OutlinedButton(
                        onClick = vm::pauseAll,
                        enabled = state.running.isNotEmpty() || state.queued.isNotEmpty(),
                    ) { Text("暂停全部队列") }
                }
                TextButton(onClick = vm::clearCompleted, enabled = state.completed.isNotEmpty()) {
                    Text("清除已完成")
                }
            }
            Text(
                "同一时间只执行一个任务；Pixiv、Danbooru、nhentai、e-hentai 和收藏同步都会出现在这里。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.tasks.isEmpty()) {
                Text(
                    "队列里还没有任务。在「采集」或「导入」里发起下载后，任务会出现在这里。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                QueueSection(
                    title = "正在下载",
                    items = state.running,
                    vm = vm,
                )
                QueueSection(
                    title = "排队中",
                    items = state.queued,
                    vm = vm,
                )
                QueueSection(
                    title = "已暂停",
                    items = state.pausedTasks,
                    vm = vm,
                )
                QueueSection(
                    title = "失败 / 已取消",
                    items = state.failed,
                    vm = vm,
                )
                QueueSection(
                    title = "已完成",
                    items = state.completed,
                    vm = vm,
                )
            }
        }
    }
}

@Composable
private fun QueueSection(
    title: String,
    items: List<DownloadQueueTaskUi>,
    vm: DownloadQueueViewModel,
) {
    if (items.isEmpty()) return
    Text(
        "$title（${items.size}）",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 6.dp),
    )
    items.forEach { item ->
        QueueTaskCard(
            item = item,
            onPause = { vm.pauseTask(item.id) },
            onResume = { vm.resumeTask(item.id) },
            onCancel = { vm.cancelTask(item.id) },
            onRetry = { vm.retryTask(item.id) },
            onRemove = { vm.removeTask(item.id) },
        )
    }
}

@Composable
private fun QueueTaskCard(
    item: DownloadQueueTaskUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    queueStatusLabel(item.status),
                    style = MaterialTheme.typography.labelMedium,
                    color = when (item.status) {
                        TaskStatus.Running -> MaterialTheme.colorScheme.primary
                        TaskStatus.Failed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            item.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (item.status) {
                TaskStatus.Running -> {
                    val progress = item.progress
                    if (progress.total > 0) {
                        LinearProgressIndicator(
                            progress = {
                                (progress.done.toFloat() / progress.total).coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("${progress.done}/${progress.total}  ${progress.message}")
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        if (progress.message.isNotBlank()) Text(progress.message)
                    }
                }

                TaskStatus.Queued -> Text(
                    if (item.tasksAhead > 0) "排队中 · 前面还有 ${item.tasksAhead} 个任务"
                    else "排队中 · 等待开始",
                )

                TaskStatus.Paused -> {
                    val progress = item.progress
                    Text(
                        if (progress.total > 0) {
                            "已暂停 · 已完成 ${progress.done}/${progress.total}" +
                                if (progress.message.isNotBlank()) "  ${progress.message}" else ""
                        } else {
                            "已暂停" + if (progress.message.isNotBlank()) "  ${progress.message}" else ""
                        },
                    )
                }

                TaskStatus.Failed -> Text(
                    item.error ?: "任务失败",
                    color = MaterialTheme.colorScheme.error,
                )

                TaskStatus.Cancelled -> Text(
                    item.error ?: "任务已取消",
                    color = MaterialTheme.colorScheme.error,
                )

                TaskStatus.Completed -> {
                    val progress = item.progress
                    Text(
                        when {
                            progress.total > 0 && progress.done > 0 ->
                                "已完成 ${progress.done}/${progress.total} 页"
                            progress.message.isNotBlank() -> "已完成 · ${progress.message}"
                            else -> "已完成"
                        },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (item.status) {
                    TaskStatus.Running, TaskStatus.Queued -> {
                        TextButton(onClick = onPause) { Text("暂停") }
                        TextButton(onClick = onCancel) { Text("取消") }
                    }

                    TaskStatus.Paused -> {
                        TextButton(onClick = onResume) { Text("继续") }
                        TextButton(onClick = onCancel) { Text("取消") }
                    }

                    TaskStatus.Failed, TaskStatus.Cancelled -> {
                        TextButton(onClick = onRetry) { Text("重试") }
                        TextButton(onClick = onRemove) { Text("移除记录") }
                    }

                    TaskStatus.Completed -> {
                        TextButton(onClick = onRemove) { Text("移除记录") }
                    }
                }
            }
        }
    }
}

private fun queueStatusLabel(status: TaskStatus): String = when (status) {
    TaskStatus.Running -> "进行中"
    TaskStatus.Queued -> "排队中"
    TaskStatus.Paused -> "已暂停"
    TaskStatus.Failed -> "失败"
    TaskStatus.Cancelled -> "已取消"
    TaskStatus.Completed -> "已完成"
}
