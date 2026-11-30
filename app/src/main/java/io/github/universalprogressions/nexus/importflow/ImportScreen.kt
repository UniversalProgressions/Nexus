package io.github.universalprogressions.nexus.importflow

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import io.github.universalprogressions.nexus.permission.StoragePermission

/**
 * 手动导入的主界面。
 *
 * 一个 [ImportStep] 一屏，用 `when` 分发。这样每个阶段只需关心自己的 UI，
 * 不用在一个大 Composable 里堆条件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
    vm: ImportViewModel,
    /** 导入完成后回库列表。 */
    onFinished: () -> Unit = {},
    /** 底部常驻导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // 拦截返回键：不拦的话在 URL 页按返回会直接弹回目录页，
    // 已选文件夹和链接全丢。
    androidx.activity.compose.BackHandler(enabled = true) {
        if (!vm.onBack()) {
            onFinished()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stepTitle(state.step)) },
                navigationIcon = {
                    if (state.step == ImportStep.ChooseFolder) {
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
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
        ) {
            state.error?.let { ErrorBanner(it) }

            when (state.step) {
                ImportStep.NeedsPermission -> PermissionStep(
                    onOpenSettings = { StoragePermission.openSettings(context) },
                    onRecheck = vm::refreshPermission,
                )

                ImportStep.ChooseFolder -> ChooseFolderStep(
                    state = state,
                    onOpen = vm::openDirectory,
                    onSelect = vm::selectCurrentFolder,
                )

                ImportStep.EnterUrl -> EnterUrlStep(
                    state = state,
                    onUrlChange = vm::onUrlChanged,
                    onFetch = vm::fetchGallery,
                    onReselect = vm::reselectFolder,
                )

                ImportStep.Fetching -> FetchingStep()

                ImportStep.Confirm -> ConfirmStep(
                    state = state,
                    onConfirm = vm::confirmAndImport,
                    onCancel = vm::reselectFolder,
                )

                ImportStep.Importing -> ImportingStep(state.progressLabel)

                ImportStep.Done -> DoneStep(
                    state = state,
                    onStartOver = vm::startOver,
                    onBackToLibrary = onFinished,
                )
            }
        }
    }
}

private fun stepTitle(step: ImportStep): String = when (step) {
    ImportStep.NeedsPermission -> "需要文件访问权限"
    ImportStep.ChooseFolder -> "选择漫画文件夹"
    ImportStep.EnterUrl -> "粘贴 nhentai 链接"
    ImportStep.Fetching -> "获取元数据"
    ImportStep.Confirm -> "确认"
    ImportStep.Importing -> "正在导入"
    ImportStep.Done -> "完成"
}

// ------------------------------------------------------------------ 各阶段

@Composable
private fun PermissionStep(onOpenSettings: () -> Unit, onRecheck: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            "Nexus 需要「所有文件访问」权限才能读取你放漫画的文件夹。",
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
private fun ChooseFolderStep(
    state: ImportUiState,
    onOpen: (java.io.File) -> Unit,
    onSelect: () -> Unit,
) {
    val browse = state.browse ?: return

    Column(Modifier.fillMaxSize()) {
        PathBar(browse.currentDir.path)
        HorizontalDivider()

        if (browse.isEmpty) {
            // 用 weight 占满剩余空间，而不是 fillMaxSize ——
            // fillMaxSize 会把下面的按钮挤出屏幕。
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("这个文件夹里没有子文件夹", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "如果你要选的漫画就在这一层，直接点下面的按钮。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(browse.directories) { entry ->
                    DirectoryRow(entry, onClick = { onOpen(entry.dir) })
                }
            }
        }

        HorizontalDivider()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "当前目录有 ${browse.currentImageCount} 张图片",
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
private fun DirectoryRow(entry: DirectoryBrowserEntry, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
            if (entry.imageCount > 0) {
                Text(
                    "${entry.imageCount} 张图片",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text("›", style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun EnterUrlStep(
    state: ImportUiState,
    onUrlChange: (String) -> Unit,
    onFetch: () -> Unit,
    onReselect: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FolderSummary(state)

        Text(
            "在浏览器里打开这本漫画的 nhentai 页面，复制地址栏链接粘到下面。",
            style = MaterialTheme.typography.bodyMedium,
        )

        OutlinedTextField(
            value = state.urlInput,
            onValueChange = onUrlChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("nhentai 链接") },
            placeholder = { Text("https://nhentai.net/g/123456") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
        )

        Button(
            onClick = onFetch,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.urlInput.isNotBlank(),
        ) {
            Text("获取元数据")
        }

        TextButton(onClick = onReselect, modifier = Modifier.fillMaxWidth()) {
            Text("重新选文件夹")
        }
    }
}

@Composable
private fun FetchingStep() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(
            "正在从 nhentai 获取元数据…",
            modifier = Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun ConfirmStep(
    state: ImportUiState,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val gallery = state.gallery ?: return

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { FolderSummary(state) }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(gallery.displayTitle, style = MaterialTheme.typography.titleMedium)
                        Text(
                            gallery.canonicalUrl,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            "${gallery.tags.size} 个标签",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Text("标签", style = MaterialTheme.typography.titleSmall)
            }

            items(gallery.tags) { tag ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tag.category.wireName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(width = 72.dp, height = 20.dp),
                    )
                    Text(tag.name, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        HorizontalDivider()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth()) {
                Text("写入元数据并导入")
            }
            Text(
                "会先写 ${NhentaiSidecar.FILE_NAME}，再把图片登记进库。图片不会被移动。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                Text("取消")
            }
        }
    }
}

@Composable
private fun ImportingStep(label: String?) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(
            label ?: "正在导入…",
            modifier = Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "导入会把每张图片算一遍 hash，首次可能要花一点时间。",
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DoneStep(
    state: ImportUiState,
    onStartOver: () -> Unit,
    onBackToLibrary: () -> Unit,
) {
    val result = state.importResult

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("✓ 导入完成", style = MaterialTheme.typography.titleLarge)

        // 导入统计：这几项能直接看出「是不是真的进去了」
        if (result != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatRow("入库图片", "${result.importedCount} 张")
                    StatRow("其中新增", "${result.assets.count { !it.reused }} 张")
                    StatRow("复用已有", "${result.assets.count { it.reused }} 张")
                    StatRow("写入标签", "${result.tagsApplied} 个")
                    if (result.skippedCount > 0) {
                        StatRow("跳过文件", "${result.skippedCount} 个")
                    }
                    StatRow("耗时", "${result.elapsedMillis} ms")
                }
            }
        }

        state.writtenSidecar?.let { file ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("元数据位置", style = MaterialTheme.typography.labelMedium)
                    Text(
                        file.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        // 跳过的文件要能看到原因，不能静默丢弃
        if (result != null && result.skipped.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "有文件被跳过",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    result.skipped.take(5).forEach { s ->
                        Text(
                            "${s.file.name}：${s.reason}${if (s.message.isBlank()) "" else " (${s.message})"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }

        Text(
            "图片没有被移动或修改，只是登记进了库。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Button(onClick = onBackToLibrary, modifier = Modifier.fillMaxWidth()) {
            Text("去看库")
        }
        TextButton(onClick = onStartOver, modifier = Modifier.fillMaxWidth()) {
            Text("再导入一本")
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

// ------------------------------------------------------------------ 小组件

@Composable
private fun PathBar(path: String) {
    Text(
        text = path,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun FolderSummary(state: ImportUiState) {
    val folder = state.selectedFolder ?: return
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("已选文件夹", style = MaterialTheme.typography.labelMedium)
            Text(
                folder.absolutePath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                "含 ${state.selectedImageCount} 张图片",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ErrorBanner(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}
