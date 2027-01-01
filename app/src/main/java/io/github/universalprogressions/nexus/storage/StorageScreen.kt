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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.overlay.OverlayViewModel
import io.github.universalprogressions.nexus.permission.StoragePermission
import io.github.universalprogressions.nexus.phoneapi.PhoneApiService
import io.github.universalprogressions.nexus.phoneapi.PhoneApiState
import io.github.universalprogressions.nexus.phoneapi.PHONE_API_PORT
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalContext
import java.io.File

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
    /** 底部常驻导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var userBackupFiles by remember { mutableStateOf<List<File>?>(null) }

    // 从系统设置授予「所有文件访问」后回到这里时，重新检查库根。
    // 否则会继续显示进入本页时的旧状态，恢复按钮仍是禁用/旧的错误。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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

    // 回填报告
    state.backfillReport?.let { report ->
        BackfillReportDialog(report = report, onDismiss = vm::dismissBackfillReport)
    }

    state.userBackupMessage?.let { message ->
        AlertDialog(
            onDismissRequest = vm::dismissUserBackupMessage,
            title = { Text("用户数据备份") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = vm::dismissUserBackupMessage) { Text("知道了") }
            },
        )
    }
    state.userBackupError?.let { message ->
        AlertDialog(
            onDismissRequest = vm::dismissUserBackupMessage,
            title = { Text("用户数据备份失败") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = vm::dismissUserBackupMessage) { Text("知道了") }
            },
        )
    }
    userBackupFiles?.let { files ->
        AlertDialog(
            onDismissRequest = { userBackupFiles = null },
            title = { Text("从用户数据备份恢复") },
            text = {
                if (files.isEmpty()) {
                    Text("Nexus/backups 里没有找到 user-data-*.json 备份")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(files) { file ->
                            TextButton(onClick = {
                                userBackupFiles = null
                                vm.restoreUserBackup(file)
                            }) {
                                Text(file.name)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { userBackupFiles = null }) { Text("关闭") }
            },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            // 顶栏只有标题：出口在底部导航，不用在角上再放一个返回。
            TopAppBar(title = { Text("存储") })
        },
        bottomBar = bottomBar,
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

                item { LibrarySummaryCard(state) }

                item { PendingDownloadsCard(state, onRetry = vm::retryPendingDownload) }

                item { OverlayCard() }

                item { PhoneApiCard() }

                item { RecoverCard(state = state, onRecover = vm::recover) }

                item {
                    UserBackupCard(
                        state = state,
                        onExport = vm::exportUserBackup,
                        onPickRestore = { userBackupFiles = vm.listUserBackups() },
                    )
                }

                item {
                    BackfillCard(
                        state = state,
                        onBackfill = vm::backfillMetadata,
                    )
                }

                item { DoctorCard(state = state, onCheck = vm::runDoctor) }

                item {
                    StaleCard(
                        state = state,
                        onInspect = vm::inspectStale,
                        onClean = vm::cleanStale,
                    )
                }

                if (state.organizable.isNotEmpty()) {
                    item {
                        Column {
                            SectionHeader(
                                title = "可以整理的作品（${state.organizable.size}）",
                                subtitle = "这些作品还在你原来的位置。整理会把它们搬进 Nexus 布局" +
                                    "并写入 sidecar，之后即使数据库损坏也能恢复。",
                            )

                            // **只给一个入口**，不逐个列出。
                            //
                            // 逐个列出有两个问题：作品多时这一页要渲染几百行
                            // （用户根本不会一个一个点），而且它把「整理」这件事
                            // 说成了逐项决策 —— 实际用户想要的就是「能整理的都整理了」。
                            // 批量内部仍然是逐个跑、失败的留在列表里，下次再点即可。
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

                            if (state.batchRunning) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }

                if (state.works.isEmpty() && !state.loading) {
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

/**
 * 手机只读 API 的实验性开关。
 *
 * 只监听本机回环地址，供 Nexus Companion 通过 USB ADB 转发访问。
 * 这个阶段只有 /v1/health 与 /openapi.json；后续补 tags、query、asset 接口。
 */
@Composable
private fun PhoneApiCard() {
    val context = LocalContext.current
    val running by PhoneApiState.running.collectAsStateWithLifecycle()

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("电脑访问 API（实验）", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "仅监听本机 127.0.0.1:$PHONE_API_PORT，供 Nexus Companion 通过 USB ADB 只读查询库。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (running) "运行中" else "未启动",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.size(12.dp))
            Switch(
                checked = running,
                onCheckedChange = { enabled ->
                    if (enabled) PhoneApiService.start(context) else PhoneApiService.stop(context)
                },
            )
        }
    }
}

// ---------------------------------------------------------------- 库根

@Composable
private fun RootCard(state: StorageUiState) {
    val context = LocalContext.current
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

            if (!state.rootReady && !StoragePermission.isGranted()) {
                OutlinedButton(
                    onClick = { StoragePermission.openSettings(context) },
                ) {
                    Text("打开「所有文件访问」权限设置")
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 恢复

@Composable
private fun UserBackupCard(
    state: StorageUiState,
    onExport: () -> Unit,
    onPickRestore: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("用户数据备份", style = MaterialTheme.typography.titleSmall)
            Text(
                "导出用户标签、注释、用户 artists、用户 Pool 和用户 Work 边到 " +
                    "Nexus/backups/user-data-*.json；不包含媒体、来源元数据或账号。" +
                    "恢复前会自动备份当前用户数据。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onExport,
                    enabled = !state.userBackupBusy,
                ) {
                    Text(if (state.userBackupBusy) "处理中…" else "导出用户数据")
                }
                OutlinedButton(
                    onClick = onPickRestore,
                    enabled = !state.userBackupBusy,
                ) {
                    Text("从备份恢复")
                }
            }
        }
    }
}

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
private fun BackfillCard(state: StorageUiState, onBackfill: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("回填 Danbooru 元数据", style = MaterialTheme.typography.titleSmall)

            Text(
                text = "重新拉取每个 post 的原始 JSON，写入 sidecar 的 raw / md5，" +
                    "并补上数据库的 md5 索引。约 1000 个作品，需要保持 App 打开；" +
                    "已经回填过的会跳过，中断后可以再点继续。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            state.backfillError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (state.backfilling) {
                val p = state.backfillProgress
                if (p != null && p.second > 0) {
                    LinearProgressIndicator(
                        progress = { p.first.toFloat() / p.second },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    text = buildString {
                        if (p != null) append("${p.first} / ${p.second}")
                        state.backfillCurrent?.let { append(" · $it") }
                    }.ifBlank { "回填中…" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            } else {
                OutlinedButton(
                    onClick = onBackfill,
                    enabled = state.rootReady && !state.recovering,
                ) {
                    Text("开始回填")
                }
            }
        }
    }
}

@Composable
private fun BackfillReportDialog(report: BackfillReport, onDismiss: () -> Unit) {
    val seconds = (report.elapsedMillis / 1000).coerceAtLeast(0)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("回填完成") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("更新 ${report.updated} / ${report.total} 个作品")
                Text("跳过 ${report.skipped} 个（已是最新或没有成员）")
                if (report.failedCount > 0) {
                    Text(
                        text = "失败 ${report.failedCount} 个",
                        color = MaterialTheme.colorScheme.error,
                    )
                    report.failedSamples.forEach { line ->
                        Text(
                            text = "· $line",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = "耗时 ${seconds / 60} 分 ${seconds % 60} 秒",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
    )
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

/**
 * 无效记录：DB 里有、磁盘上没有。
 *
 * 刻意把「盘点」和「清理」分成两步：先看清楚有多少、是哪些，
 * 再决定删不删。**只删记录，不动文件** —— 文件本来就不在了，
 * 唯一的风险是卷没挂载时把整库误判成不存在。
 */
@Composable
private fun StaleCard(
    state: StorageUiState,
    onInspect: () -> Unit,
    onClean: () -> Unit,
) {
    var showAll by remember { mutableStateOf(false) }
    val report = state.staleReport

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("无效记录", style = MaterialTheme.typography.titleSmall)

            Text(
                text = "数据库里记着、磁盘上却找不到的文件；以及没有被任何作品引用的残留记录。" +
                    "清理只删记录，不会碰文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (report != null) {
                if (report.isEmpty) {
                    Text(
                        text = "✓ 没有发现无效记录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        text = "文件不存在：" + report.missingFiles.size + " 条",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (report.orphanAssets > 0) {
                        Text(
                            text = "孤儿记录：" + report.orphanAssets + " 个资产 / " + report.orphanLocations + " 条位置",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            state.staleMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (state.staleScanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onInspect) {
                        Text(if (report == null) "检查" else "重新检查")
                    }
                    if (report != null && report.missingFiles.isNotEmpty()) {
                        TextButton(onClick = { showAll = true }) {
                            Text("查看全部（" + report.missingFiles.size + "）")
                        }
                    }
                    if (report != null && !report.isEmpty) {
                        Button(
                            onClick = onClean,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            Text("清理")
                        }
                    }
                }
            }
        }
    }

    if (showAll && report != null) {
        AlertDialog(
            onDismissRequest = { showAll = false },
            title = { Text("不存在的文件（" + report.missingFiles.size + "）") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    report.missingFiles.forEach { broken ->
                        Text(
                            text = broken.path,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAll = false }) { Text("关闭") }
            },
        )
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
                if (report.poolsRecovered > 0) {
                    Text("恢复了 ${report.poolsRecovered} 个 Pool")
                }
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

/**
 * 库内容的首屏汇总。
 *
 * 不逐行渲染作品：正常作品不需要用户操作，列表变长只会占空间。
 * 需要处理的遗留外部位置在上面的「可以整理」区域/其它诊断卡里出现。
 */
@Composable
private fun LibrarySummaryCard(state: StorageUiState) {
    if (state.works.isEmpty()) return
    val totalFiles = state.works.sumOf { it.memberCount }
    val allManaged = state.managedWorkCount == state.works.size
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "库内容",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${state.works.size} 个作品 · $totalFiles 个文件",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = if (allManaged) {
                    "全部位于 Nexus 布局下，可按路径 + sidecar 重建。"
                } else {
                    buildString {
                        append("${state.managedWorkCount} 个作品在 Nexus 布局下。")
                        if (state.organizable.isNotEmpty()) {
                            append(" ${state.organizable.size} 个仍有外部位置，可在下方整理。")
                        }
                        if (state.pendingDownloads.isNotEmpty()) {
                            append(" ${state.pendingDownloads.size} 个 Danbooru 作品等待下载，可在下方重试。")
                        }
                        val otherLocationless = state.locationlessWorkCount - state.pendingDownloads.size
                        if (otherLocationless > 0) {
                            append(" $otherLocationless 个没有可用文件位置，可运行下方一致性检查。")
                        }
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 只有 Danbooru work 骨架、没有任何成员文件的下载未完成项。
 *
 * 空作品本身是持久的 pending 标记；这里只列出需要处理的异常项，
 * 不列出正常作品。重试复用幂等下载器，成功后写回原 work。
 */
@Composable
private fun PendingDownloadsCard(
    state: StorageUiState,
    onRetry: (Id) -> Unit,
) {
    if (state.pendingDownloads.isEmpty() && state.downloadRetryMessage == null) return
    val busy = state.downloadRetryingIds.isNotEmpty()
    val pending = state.pendingDownloads.isNotEmpty()
    val containerColor = if (pending) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (pending) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (state.pendingDownloads.isEmpty()) {
                    "下载已完成"
                } else {
                    "待下载的作品（${state.pendingDownloads.size}）"
                },
                style = MaterialTheme.typography.titleMedium,
                color = contentColor,
            )
            if (state.pendingDownloads.isNotEmpty()) {
                Text(
                    text = "这些 Danbooru 作品只有作品结构，成员文件还没下载。" +
                        "重试会按帖子 ID 重新获取元数据并下载；成功后自动挂回原作品。",
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
            }
            state.downloadRetryMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            state.pendingDownloads.forEach { work ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    ) {
                        Text(
                            text = work.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "danbooru · ${work.source?.post ?: "?"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = contentColor,
                        )
                        state.downloadRetryErrors[work.id]?.let { error ->
                            Text(
                                text = "重试失败：$error",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    TextButton(
                        onClick = { onRetry(work.id) },
                        enabled = !busy,
                    ) {
                        if (work.id in state.downloadRetryingIds) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Text(" 正在重试…")
                        } else {
                            Text("重试下载")
                        }
                    }
                }
            }
        }
    }
}
