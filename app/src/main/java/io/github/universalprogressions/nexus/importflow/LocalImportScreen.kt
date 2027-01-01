package io.github.universalprogressions.nexus.importflow

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.permission.StoragePermission
import java.io.File

/**
 * 本地媒体导入页面：选择文件夹 → 确认 → 执行 → 结果。
 *
 * 不涉及来源 URL 和来源 metadata；现有 nhentai 文件夹登记仍走 [ImportScreen]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalImportScreen(
    vm: LocalImportViewModel,
    onFinished: () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    BackHandler(enabled = true) {
        if (!vm.onBack()) onFinished()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(localImportTitle(state.step)) },
                navigationIcon = {
                    if (state.step == LocalImportStep.ChooseFolder) {
                        IconButton(onClick = vm::goUp) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上级目录")
                        }
                    }
                },
            )
        },
        bottomBar = bottomBar,
    ) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding).fillMaxSize(),
        ) {
            state.error?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            when (state.step) {
                LocalImportStep.NeedsPermission -> LocalPermissionStep(
                    onOpenSettings = { StoragePermission.openSettings(context) },
                    onRecheck = vm::refreshPermission,
                )

                LocalImportStep.ChooseFolder -> LocalChooseFolderStep(
                    state = state,
                    onOpen = vm::openDirectory,
                    onSelect = vm::selectCurrentFolder,
                )

                LocalImportStep.Confirm -> LocalConfirmStep(
                    state = state,
                    onCreatePoolChange = vm::setCreatePool,
                    onPoolTitleChange = vm::onPoolTitleChange,
                    onImport = vm::importSelected,
                    onReselect = vm::reselectFolder,
                )

                LocalImportStep.Importing -> LocalImportingStep(state.progressLabel)

                LocalImportStep.Done -> LocalDoneStep(
                    state = state,
                    onStartOver = vm::startOver,
                    onBackToLibrary = onFinished,
                )
            }
        }
    }
}

private fun localImportTitle(step: LocalImportStep): String = when (step) {
    LocalImportStep.NeedsPermission -> "需要文件访问权限"
    LocalImportStep.ChooseFolder -> "选择本地文件夹"
    LocalImportStep.Confirm -> "确认本地导入"
    LocalImportStep.Importing -> "正在导入"
    LocalImportStep.Done -> "导入完成"
}

@Composable
private fun LocalPermissionStep(
    onOpenSettings: () -> Unit,
    onRecheck: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            "Nexus 需要「所有文件访问」权限才能读取并移动你选择的本地媒体文件。",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "这个权限只能在系统设置里手动开启。开好后回到这里点「重新检查」。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
            Text("打开系统设置")
        }
        OutlinedButton(onClick = onRecheck, modifier = Modifier.fillMaxWidth()) {
            Text("重新检查")
        }
    }
}

@Composable
private fun LocalChooseFolderStep(
    state: LocalImportUiState,
    onOpen: (File) -> Unit,
    onSelect: () -> Unit,
) {
    val browse = state.browse ?: return
    Column(Modifier.fillMaxSize()) {
        Text(
            text = browse.currentDir.path,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        HorizontalDivider()
        if (browse.directories.isEmpty()) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("这个文件夹里没有子文件夹", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "要导入的媒体就在这一层时，直接点下面的按钮。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(browse.directories) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(entry.dir) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
                            if (entry.mediaCount > 0) {
                                Text(
                                    "${entry.mediaCount} 个媒体文件",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text("›", style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "当前目录有 ${browse.currentMediaCount} 个媒体文件",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onSelect, modifier = Modifier.fillMaxWidth()) {
                Text("就用这个文件夹")
            }
        }
    }
}

@Composable
private fun LocalConfirmStep(
    state: LocalImportUiState,
    onCreatePoolChange: (Boolean) -> Unit,
    onPoolTitleChange: (String) -> Unit,
    onImport: () -> Unit,
    onReselect: () -> Unit,
) {
    val folder = state.selectedFolder ?: return
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("已选文件夹", style = MaterialTheme.typography.labelMedium)
        Text(folder.path, style = MaterialTheme.typography.bodyMedium)
        Text(
            "这个文件夹里有 ${state.selectedMediaCount} 个图片、视频或音频文件。",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            if (state.selectedMediaCount == 1) {
                "单文件导入会写入 Nexus/local，并自动创建 Work 与 Work v4 sidecar。"
            } else {
                "多文件导入默认只写入 Nexus/local 并创建 Asset，不会自动创建 Work 或 Pool。"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "本地导入只在 Nexus/local 内按 SHA-256 去重；不会复用 Danbooru、Pixiv 或其他来源域的 Asset。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.selectedMediaCount > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "导入后创建本地用户 Pool（只存数据库）",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(checked = state.createPool, onCheckedChange = onCreatePoolChange)
            }
            if (state.createPool) {
                OutlinedTextField(
                    value = state.poolTitle,
                    onValueChange = onPoolTitleChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("本地 Pool 标题") },
                    singleLine = true,
                )
            }
        }
        Button(
            onClick = onImport,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.selectedMediaCount > 0,
        ) {
            Text("开始导入")
        }
        OutlinedButton(onClick = onReselect, modifier = Modifier.fillMaxWidth()) {
            Text("重新选文件夹")
        }
    }
}

@Composable
private fun LocalImportingStep(label: String?) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(
            text = label ?: "正在导入…",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

@Composable
private fun LocalDoneStep(
    state: LocalImportUiState,
    onStartOver: () -> Unit,
    onBackToLibrary: () -> Unit,
) {
    val result = state.result ?: return
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("✓ 导入完成", style = MaterialTheme.typography.titleLarge)
        Text("文件：${result.items.size} 个 Asset")
        if (result.workIds.isNotEmpty()) {
            Text("自动创建 Work：${result.workIds.size} 个")
        }
        if (result.poolId != null) {
            Text("已创建本地用户 Pool（DB-only，无 sidecar）")
        }
        if (result.skipped.isNotEmpty()) {
            Text(
                "跳过 ${result.skipped.size} 个文件",
                color = MaterialTheme.colorScheme.error,
            )
            result.skipped.take(8).forEach { skipped ->
                Text(
                    "• ${skipped.file.name}：${skipped.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (result.skipped.size > 8) {
                Text(
                    "…还有 ${result.skipped.size - 8} 个",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Button(onClick = onBackToLibrary, modifier = Modifier.fillMaxWidth()) {
            Text("去看库")
        }
        TextButton(onClick = onStartOver, modifier = Modifier.fillMaxWidth()) {
            Text("再导入")
        }
    }
}
