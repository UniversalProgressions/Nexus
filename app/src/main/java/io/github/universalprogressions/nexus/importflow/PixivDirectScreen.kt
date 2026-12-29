package io.github.universalprogressions.nexus.importflow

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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.queue.TaskStatus
import io.github.universalprogressions.nexus.queue.TaskKind

/** Pixiv 单作品下载/检查更新的确认与任务状态界面。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PixivDirectScreen(
    vm: PixivDirectViewModel,
    onBack: () -> Unit,
    onFinished: () -> Unit,
    onOpenQueue: () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("从 Pixiv 下载") },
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
                "只支持单个 Pixiv 作品页。需要登录态时，先在「采集」里登录 Pixiv；" +
                    "应用只读取 WebView 的会话 Cookie 发送请求，不保存 Cookie。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = state.urlInput,
                onValueChange = vm::onUrlChanged,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Pixiv 作品 URL") },
                placeholder = { Text("https://www.pixiv.net/artworks/12345678") },
                singleLine = true,
            )
            if (state.existing) {
                Text(
                    "本地已有这个作品：入队后默认先用 metadata 锚点判断；锚点变化、缺失时" +
                        "下载当前全部页并按 SHA-256 只追加新内容，不删除旧图片。",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(
                    "将按 /pages 顺序下载全部 original 图片，成功后保存到 Nexus/gallery。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(
                onClick = { vm.enqueue(forceFullCheck = false) },
                modifier = Modifier.fillMaxWidth(),
                enabled = state.urlInput.isNotBlank(),
            ) { Text(if (state.existing) "检查更新 / 加入队列" else "下载并入库") }
            if (state.existing) {
                OutlinedButton(
                    onClick = { vm.enqueue(forceFullCheck = true) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.urlInput.isNotBlank(),
                ) { Text("强制完整核对（重新下载全部页比较）") }
            }
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            state.task?.let { task ->
                Text("当前作品队列状态：${statusLabel(task.status)}", style = MaterialTheme.typography.titleMedium)
                when (task.status) {
                    TaskStatus.Running -> {
                        if (task.progress.total > 0) {
                            LinearProgressIndicator(
                                progress = {
                                    (task.progress.done.toFloat() / task.progress.total)
                                        .coerceIn(0f, 1f)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("${task.progress.done}/${task.progress.total}  ${task.progress.message}")
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            if (task.progress.message.isNotBlank()) Text(task.progress.message)
                        }
                    }

                    TaskStatus.Queued -> {
                        Text(
                            if (state.tasksAhead > 0) {
                                "排队中：前面还有 ${state.tasksAhead} 个任务，当前任务完成后会自动开始。"
                            } else {
                                "排队中：等待当前任务完成或队列恢复后开始。"
                            },
                        )
                    }

                    else -> {
                        if (task.progress.total > 0) {
                            Text("${task.progress.done}/${task.progress.total}  ${task.progress.message}")
                        } else if (task.progress.message.isNotBlank()) {
                            Text(task.progress.message)
                        }
                    }
                }
                task.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (task.status == TaskStatus.Running || task.status == TaskStatus.Queued) {
                        TextButton(onClick = vm::pause) { Text("暂停") }
                    }
                    if (task.status == TaskStatus.Paused) {
                        TextButton(onClick = vm::resume) { Text("继续") }
                    }
                    if (task.status == TaskStatus.Failed || task.status == TaskStatus.Cancelled) {
                        TextButton(onClick = vm::retry) { Text("重试") }
                    }
                    if (task.status == TaskStatus.Running ||
                        task.status == TaskStatus.Queued ||
                        task.status == TaskStatus.Paused
                    ) {
                        TextButton(onClick = vm::cancel) { Text("取消") }
                    } else {
                        TextButton(onClick = vm::remove) { Text("移除记录") }
                    }
                }
            } ?: run {
                if (state.urlInput.isNotBlank()) {
                    Text("当前作品还没有下载/检查更新任务。", style = MaterialTheme.typography.bodyMedium)
                }
            }

            // 另一个任务正在跑时，解释通知栏为什么显示的是它；本页的排队任务
            // 要等它结束后才会开始。
            state.running?.takeIf { it.id != state.task?.id }?.let { running ->
                val progress = running.progress
                Text(
                    "后台正在运行：${kindLabel(running.kind)} " +
                        if (progress.total > 0) {
                            "${progress.done}/${progress.total} ${progress.message}"
                        } else {
                            progress.message.ifBlank { "准备中…" }
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onFinished, modifier = Modifier.fillMaxWidth()) {
                Text("回库列表")
            }
            TextButton(onClick = onOpenQueue, modifier = Modifier.fillMaxWidth()) {
                Text("查看全部下载队列")
            }
        }
    }
}

private fun kindLabel(kind: TaskKind): String = when (kind) {
    TaskKind.FavoriteSync -> "收藏同步"
    TaskKind.DanbooruImport -> "Danbooru 导入"
    TaskKind.NhentaiDirect -> "nhentai"
    TaskKind.EhentaiDirect -> "e-hentai"
    TaskKind.PixivIllust -> "Pixiv"
}

private fun statusLabel(status: TaskStatus): String = when (status) {
    TaskStatus.Queued -> "排队中"
    TaskStatus.Running -> "进行中"
    TaskStatus.Paused -> "已暂停"
    TaskStatus.Failed -> "失败"
    TaskStatus.Completed -> "已完成"
    TaskStatus.Cancelled -> "已取消"
}
