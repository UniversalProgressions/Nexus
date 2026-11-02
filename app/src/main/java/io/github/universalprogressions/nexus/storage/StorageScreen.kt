package io.github.universalprogressions.nexus.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.overlay.OverlayViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalContext

/**
 * 存储管理：库根、整理、恢复。
 *
 * 这里放的都是**不可逆或重操作**，所以每个动作都有明确的确认/说明，
 * 不做事后惊喜。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(
    vm: StorageViewModel,
    onBack: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()

    // 整理结果
    state.organizeMessage?.let { message ->
        AlertDialog(
            onDismissRequest = vm::dismissOrganizeMessage,
            confirmButton = {
                TextButton(onClick = vm::dismissOrganizeMessage) { Text("知道了") }
            },
            title = { Text("整理") },
            text = { Text(message) },
        )
    }

    // 恢复报告
    state.recoveryReport?.let { report ->
        RecoveryReportDialog(report = report, onDismiss = vm::dismissRecoveryReport)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("存储") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            if (state.loading && state.works.isEmpty()) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                return@Box
            }

            val onOrganizeAll = { vm.organizeAll() }

            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { RootCard(state) }

                item { OverlayCard() }

                item { RecoverCard(state = state, onRecover = vm::recover) }

                item { DoctorCard(state = state, onCheck = vm::runDoctor) }

                if (state.organizable.isNotEmpty()) {
                    item {
                        Column {
                            SectionHeader(
                                title = "可以整理的作品（${state.organizable.size}）",
                                subtitle = "这些作品还在你原来的位置。整理会把它们搬进 Nexus 布局" +
                                    "并写入 sidecar，之后即使数据库损坏也能恢复。",
                            )

                            // 批量入口放在标题下面，而不是工具栏：
                            // 它只对这一段列表有意义，放工具栏会让“整理”看起来是个全局动作。
                            if (state.organizable.size > 1) {
                                OutlinedButton(
                                    onClick = onOrganizeAll,
                                    enabled = !state.batchRunning && state.organizing == null,
                                    modifier = Modifier.padding(top = 8.dp),
                                ) {
                                    Text(
                                        if (state.batchRunning) {
                                            val p = state.batchProgress
                                            if (p != null) "整理中 ${p.first} / ${p.second}" else "整理中…"
                                        } else {
                                            "全部整理（${state.organizable.size}）"
                                        },
                                    )
                                }
                            }

                            if (state.batchRunning) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    items(state.organizable, key = { it.id.asUuidString() }) { work ->
                        OrganizableRow(
                            work = work,
                            busy = state.organizing == work.id.asUuidString(),
                            // 批量时不显示单个文件进度（那是上一个/下一个作品的数据）
                            progress = if (state.organizing != null) state.organizeProgress else null,
                            enabled = !state.batchRunning && state.organizing == null,
                            onOrganize = { vm.organize(work) },
                        )
                    }
                }

                if (state.managed.isNotEmpty()) {
                    item {
                        SectionHeader(
                            title = "已托管",
                            subtitle = "${state.managed.size} 个作品已在 Nexus 布局下，可以从 sidecar 恢复。",
                        )
                    }
                    items(state.managed, key = { it.id.asUuidString() }) { work ->
                        ManagedRow(work)
                    }
                }

                if (state.organizable.isEmpty() && state.managed.isEmpty() && !state.loading) {
                    item {
                        Text(
                            "库里还没有作品。先去「导入」添加一些。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 悬浮窗开关。
 *
 * 悬浮窗让用户在其他应用里快速检查剪贴板链接能不能用 Nexus 处理。
 * 权限是 `SYSTEM_ALERT_WINDOW`（特殊权限，要跳系统设置）。
 */
@Composable
private fun OverlayCard() {
    val context = LocalContext.current
    val vm: OverlayViewModel = viewModel { OverlayViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()

    // SYSTEM_ALERT_WINDOW 跳设置后没有回调，
    // 所以每次回到前台都重新查一次权限（否则开关一直是旧状态）。
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refresh(context)
                vm.onReturnedFromSettings()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("悬浮窗", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "在其他应用里快速检查剪贴板里的链接能不能用 Nexus 处理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!state.granted) {
                    Text(
                        text = "需要先授予「显示在其他应用上层」权限",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Spacer(Modifier.size(12.dp))
            Switch(
                checked = state.enabled && state.granted,
                onCheckedChange = { vm.toggle(context, it) },
            )
        }
    }
}

// ---------------------------------------------------------------- 库根

@Composable
private fun RootCard(state: StorageUiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text("库根", style = MaterialTheme.typography.titleSmall)
            }

            Text(
                text = state.rootPath,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.rootError != null) {
                Text(
                    text = state.rootError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (!state.rootReady) {
                Text(
                    text = "库根尚未初始化",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    text = "已初始化（含 .nomedia，相册不会收录库里的图片）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 恢复

@Composable
private fun RecoverCard(state: StorageUiState, onRecover: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("从磁盘恢复", style = MaterialTheme.typography.titleSmall)

            Text(
                text = "扫描库根下的 sidecar，重建作品、图片与标签记录。" +
                    "数据库损坏或重装应用之后用它。不会删除任何文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.recovering) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = state.recoveryPhase ?: "恢复中…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                OutlinedButton(
                    onClick = onRecover,
                    enabled = state.rootReady,
                ) {
                    Text("开始恢复")
                }
            }
        }
    }
}

@Composable
private fun DoctorCard(state: StorageUiState, onCheck: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("一致性检查", style = MaterialTheme.typography.titleSmall)

            Text(
                text = "检查库里的坏数据：孤儿图片、丢失的文件、悬空标签等。" +
                    "只检查，不会修改任何东西。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            state.doctorError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // 上一次的结果（跑完才显示）
            state.doctorReport?.let { report ->
                val problems = report.problems
                if (problems.isEmpty()) {
                    Text(
                        text = "✓ 没有发现问题（${report.assets} 张图片，${report.locations} 个位置）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        text = "发现 ${problems.size} 类问题",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (report.hasBlockingProblem) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    problems.forEach { finding ->
                        Column {
                            Text(
                                text = "· ${finding.check.title}：${finding.count}",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            )
                            finding.samples.forEach { sample ->
                                Text(
                                    text = "    $sample",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (state.checking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                OutlinedButton(onClick = onCheck, enabled = !state.recovering) {
                    Text(if (state.doctorReport == null) "开始检查" else "重新检查")
                }
            }
        }
    }
}

@Composable
private fun RecoveryReportDialog(report: RecoveryReport, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
        title = { Text("恢复完成") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("恢复了 ${report.worksRecovered} 个作品")
                Text("登记了 ${report.assetsLinked} 张图片/视频")
                Text("耗时 ${report.elapsedMillis / 1000} 秒")

                if (report.unlistedCount > 0) {
                    HorizontalDivider()
                    Text(
                        text = "${report.unlistedCount} 个文件没有 sidecar（已登记，但没有归入任何作品）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    report.unlistedSamples.forEach { name ->
                        Text(
                            text = "· $name",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (report.unlistedCount > report.unlistedSamples.size) {
                        Text(
                            text = "…… 还有 ${report.unlistedCount - report.unlistedSamples.size} 个",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (report.problems.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = "发现 ${report.problems.size} 个问题",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    report.problems.take(8).forEach { problem ->
                        Text(
                            text = "· $problem",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (report.problems.size > 8) {
                        Text(
                            text = "…… 还有 ${report.problems.size - 8} 个",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    )
}

// ---------------------------------------------------------------- 作品行

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OrganizableRow(
    work: WorkSummary,
    busy: Boolean,
    progress: Pair<Int, Int>?,
    enabled: Boolean,
    onOrganize: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = work.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append(work.source?.label ?: "无来源")
                        append(" · ")
                        append("${work.memberCount} 个文件")
                        append(" · ")
                        append(if (work.layout == WorkLayout.Folder) "目录" else "平铺")
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy && progress != null) {
                    Text(
                        text = "写入 ${progress.first} / ${progress.second}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Spacer(Modifier.size(8.dp))

            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                TextButton(onClick = onOrganize, enabled = enabled) { Text("整理") }
            }
        }
    }
}

@Composable
private fun ManagedRow(work: WorkSummary) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = work.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(work.source?.label ?: "无来源")
                    append(" · ")
                    append("${work.memberCount} 个文件")
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            work.folderPath?.let { path ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = path,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
