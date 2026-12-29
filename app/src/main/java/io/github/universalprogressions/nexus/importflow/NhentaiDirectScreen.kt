package io.github.universalprogressions.nexus.importflow

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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

/** nhentai 直接下载（第 3 步）的界面。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NhentaiDirectScreen(
    vm: NhentaiDirectViewModel,
    onBack: () -> Unit,
    onFinished: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler { if (!vm.onBack()) onBack() }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("从 nhentai 下载") },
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
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }
            when (state.step) {
                NhentaiDirectStep.EnterUrl -> {
                    Text("粘贴一个 nhentai gallery 链接。")
                    OutlinedTextField(
                        value = state.urlInput,
                        onValueChange = vm::onUrlChanged,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("nhentai gallery URL") },
                        singleLine = true,
                    )
                    Button(
                        onClick = vm::fetchGallery,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = state.urlInput.isNotBlank(),
                    ) { Text("获取元数据") }
                    Text(
                        "页面会先下载到临时目录，全部成功后保存到 Nexus/gallery/<workId>/。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                NhentaiDirectStep.Fetching -> {
                    CircularProgressIndicator()
                    Text("正在从 nhentai 获取元数据…")
                }

                NhentaiDirectStep.Confirm -> {
                    val gallery = state.gallery
                    if (gallery != null) {
                        Text(gallery.displayTitle, style = MaterialTheme.typography.titleLarge)
                        Text("将下载 ${gallery.pages.size} 页，标签 ${gallery.tags.size} 个。")
                        Button(
                            onClick = vm::confirmDownload,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = gallery.pages.isNotEmpty(),
                        ) { Text("下载 ${gallery.pages.size} 页并入库") }
                        TextButton(onClick = vm::editUrl, modifier = Modifier.fillMaxWidth()) {
                            Text("换个链接")
                        }
                    }
                }

                NhentaiDirectStep.Downloading -> {
                    CircularProgressIndicator()
                    Text(state.progressLabel ?: "正在下载…")
                }

                NhentaiDirectStep.Done -> {
                    val result = state.result
                    if (result != null) {
                        Text("✓ 下载完成", style = MaterialTheme.typography.titleLarge)
                        Text("${result.pages} 页已保存到：")
                        Text(result.target.workDir.absolutePath)
                    } else if (state.error == null) {
                        Text(state.progressLabel ?: "已加入下载队列")
                    }
                    Button(onClick = onFinished, modifier = Modifier.fillMaxWidth()) {
                        Text("回库列表")
                    }
                    TextButton(onClick = vm::startOver, modifier = Modifier.fillMaxWidth()) {
                        Text("再下一本")
                    }
                }
            }
        }
    }
}
