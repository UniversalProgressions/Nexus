package io.github.universalprogressions.nexus.importflow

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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.account.EhentaiAccountStore

/** e-hentai / exhentai 页面直链下载界面（第 5 步）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EhentaiDirectScreen(
    vm: EhentaiDirectViewModel,
    onBack: () -> Unit,
    onFinished: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showCookies by remember { mutableStateOf(false) }
    BackHandler { if (!vm.onBack()) onBack() }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("从 e-hentai 下载") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { showCookies = true }) { Text("Cookies") }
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
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when (state.step) {
                EhentaiDirectStep.EnterUrl -> {
                    Text("粘贴 e-hentai 或 exhentai gallery 链接。")
                    OutlinedTextField(
                        value = state.urlInput,
                        onValueChange = vm::onUrlChanged,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("e-hentai / exhentai gallery URL") },
                        singleLine = true,
                    )
                    Button(
                        onClick = vm::fetchGallery,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = state.urlInput.isNotBlank(),
                    ) { Text("获取元数据") }
                    Text(
                        "使用页面 #img 直链；exhentai 需要先在右上角 Cookies 设置登录串。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                EhentaiDirectStep.Fetching -> {
                    CircularProgressIndicator()
                    Text("正在从 e-hentai 获取元数据与页列表…")
                }

                EhentaiDirectStep.Confirm -> {
                    val gallery = state.gallery
                    if (gallery != null) {
                        Text(gallery.title, style = MaterialTheme.typography.titleLarge)
                        gallery.titleJapanese?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("将下载 ${gallery.pageCount} 页，标签 ${gallery.tags.size} 个。")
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

                EhentaiDirectStep.Downloading -> {
                    CircularProgressIndicator()
                    Text(state.progressLabel ?: "正在下载…")
                }

                EhentaiDirectStep.Done -> {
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
    if (showCookies) EhentaiCookieDialog(onDismiss = { showCookies = false })
}

@Composable
private fun EhentaiCookieDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(EhentaiAccountStore.cookieHeader().orEmpty()) }
    var hint by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("e-hentai / exhentai Cookies") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "从已登录的浏览器复制 Cookie 请求头粘贴到这里。只保存在应用私有加密存储，仅用于 e-hentai/exhentai 元数据请求。",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        hint = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Cookie header") },
                    minLines = 3,
                    maxLines = 6,
                )
                hint?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching {
                    require(text.isNotBlank()) { "Cookie 不能为空" }
                    EhentaiAccountStore.save(context, text)
                    onDismiss()
                }.onFailure { hint = it.message }
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    EhentaiAccountStore.clear(context)
                    text = ""
                    hint = "已清除 Cookies"
                }) { Text("清除") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}
