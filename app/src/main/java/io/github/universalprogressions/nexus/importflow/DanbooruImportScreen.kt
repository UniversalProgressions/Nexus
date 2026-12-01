package io.github.universalprogressions.nexus.importflow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.gallerydl.TreeScope

/**
 * Danbooru 导入。
 *
 * ## 为什么比 nhentai 简单
 *
 * 不需要选目录：所有图都按 hash 分桶落到 Nexus 布局里，
 * 用户只需要贴一个链接。
 *
 * ## 大系列会先确认
 *
 * 节点数超过 [DanbooruImportViewModel.CONFIRM_THRESHOLD] 时弹窗问一句。
 * 小系列直接开下，不打断。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DanbooruImportScreen(
    vm: DanbooruImportViewModel,
    onBack: () -> Unit,
    onFinished: () -> Unit,
    /** 底部常驻导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()

    // 手动入口默认收起：这一屏现在是「下载」页（进度 + 结果），
    // 导入的主路径在采集页。需要手输链接时才展开表单。
    var manualEntry by remember { mutableStateOf(false) }

    // 但**带着链接进来**（分享、悬浮窗）时要直接把表单摆出来 ——
    // 用户明显是来导这一条的，让他再点一次「粘贴链接导入」是多余的。
    LaunchedEffect(state.urlInput, state.step) {
        if (state.step == DanbooruStep.EnterUrl && state.urlInput.isNotBlank()) {
            manualEntry = true
        }
    }

    // 大系列确认
    if (state.needsConfirmation && state.step == DanbooruStep.Confirm) {
        AlertDialog(
            onDismissRequest = vm::cancel,
            title = { Text("导入整个系列？") },
            text = {
                Text(
                    "这个系列有 ${state.nodeCount} 张图片，全部下载会花一些时间。" +
                        "确定要导入吗？",
                )
            },
            confirmButton = {
                TextButton(onClick = vm::confirmAndDownload) {
                    Text("导入 ${state.nodeCount} 张")
                }
            },
            dismissButton = {
                TextButton(onClick = vm::cancel) { Text("取消") }
            },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("下载") },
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
            // 表单只在「还没开始」时出现。
            //
            // 从采集页的导入菜单进来时会带 autoStart —— 那边已经替用户选好范围，
            // 这一屏直接进入下载。再摆着链接框和范围单选，会让人以为还要再点一次。
            if (state.step == DanbooruStep.EnterUrl && manualEntry) {
                Text(
                    text = "贴一个 Danbooru 帖子的链接。默认只导入这一张；" +
                        "如果要整棵树（父帖、子帖、同系列的其他版本），在下面选一下。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = state.urlInput,
                    onValueChange = vm::setUrl,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Danbooru 链接") },
                    placeholder = { Text("https://danbooru.donmai.us/posts/…") },
                    singleLine = true,
                )

                // 范围选择。只在还没开始拉的时候可选。
                ScopeSelector(
                    scope = state.scope,
                    enabled = true,
                    onSelect = vm::setScope,
                )
            }

            state.error?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            when (state.step) {
                DanbooruStep.EnterUrl -> {
                    if (manualEntry) {
                        Button(
                            onClick = vm::fetchTree,
                            enabled = state.urlInput.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (state.scope == TreeScope.Single) "导入这一张" else "获取整个系列",
                            )
                        }
                    } else {
                        // 空态：这里是看下载的地方，不是发起导入的地方。
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "没有正在进行的下载",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "在「采集」里浏览，看到想留的点「导入」就会开始；" +
                                    "也可以在这里直接粘贴一个链接。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { manualEntry = true }) {
                                Text("粘贴链接导入")
                            }
                        }
                    }
                }

                DanbooruStep.FetchingTree -> {
                    Row2(label = state.progressLabel ?: "正在查找…")
                }

                DanbooruStep.Confirm -> {
                    // 弹窗处理，这里给个兜底
                    Row2(label = "已找到 ${state.nodeCount} 张，等待确认")
                }

                DanbooruStep.Downloading -> {
                    val p = state.progress
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = state.progressLabel ?: "正在下载…",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (p != null && p.second > 0) {
                            LinearProgressIndicator(
                                progress = { p.first.toFloat() / p.second },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "${p.first} / ${p.second}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }

                DanbooruStep.Done -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "完成：成功 ${state.succeeded.size} 张",
                            style = MaterialTheme.typography.titleSmall,
                        )

                        if (state.failed.isNotEmpty()) {
                            Text(
                                text = "失败 ${state.failed.size} 张：",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            state.failed.take(10).forEach { f ->
                                Text(
                                    text = "· post ${f.postId}：${f.reason}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (state.failed.size > 10) {
                                Text(
                                    text = "…… 还有 ${state.failed.size - 10} 张",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = "已下载的会保留，可以稍后重试失败的。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Button(
                            onClick = onFinished,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("完成")
                        }

                        // 结果留在这一屏，想接着导下一个就从这里开始。
                        TextButton(
                            onClick = {
                                vm.cancel()
                                manualEntry = true
                            },
                        ) {
                            Text("再导入一个")
                        }
                    }
                }
            }
        }
    }
}

/**
 * 拉取范围选择。
 *
 * 两个选项的文字要**说清后果**，而不是只写「单张 / 整树」：
 * 用户需要知道「整棵树」可能包含几十张。
 */
@Composable
private fun ScopeSelector(
    scope: TreeScope,
    enabled: Boolean,
    onSelect: (TreeScope) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ScopeOption(
            title = "只导入这一张",
            subtitle = "只下载链接对应的这个帖子",
            selected = scope == TreeScope.Single,
            enabled = enabled,
            onClick = { onSelect(TreeScope.Single) },
        )
        ScopeOption(
            title = "导入整个系列",
            subtitle = "把父帖、子帖、同系列的其他版本都下载下来（可能很多张）",
            selected = scope == TreeScope.WholeTree,
            enabled = enabled,
            onClick = { onSelect(TreeScope.WholeTree) },
        )
    }
}

@Composable
private fun ScopeOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = onClick,
                enabled = enabled,
            )
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Row2(label: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            Text(
                text = label,
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
