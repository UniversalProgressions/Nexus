package io.github.universalprogressions.nexus.importflow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.account.DanbooruAccountStore
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import kotlinx.coroutines.launch

/**
 * Danbooru 账号：用户名 + 只读 API key。
 *
 * 先把候选凭据放进一个临时 client 请求 `/profile.json`，验证通过后才写入
 * [DanbooruAccountStore]。密码不预填、不回显；关闭对话框后内存中也不保留明文。
 */
@Composable
fun DanbooruAccountDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stored by remember { mutableStateOf(DanbooruAccountStore.current()) }
    var login by remember { mutableStateOf(stored?.login.orEmpty()) }
    var apiKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var success by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Danbooru 账号") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (stored != null) {
                        "已保存账号：${stored?.login}"
                    } else {
                        "未登录（匿名访问，受标签数量限制）"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (stored != null) {
                    OutlinedButton(
                        onClick = {
                            DanbooruAccountStore.clear(context)
                            stored = null
                            login = ""
                            apiKey = ""
                            error = null
                            success = "已退出登录"
                        },
                        enabled = !busy,
                    ) {
                        Text("退出登录")
                    }
                }
                OutlinedTextField(
                    value = login,
                    onValueChange = { login = it },
                    label = { Text("Danbooru 用户名") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API key（只读）") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "使用 HTTP Basic：用户名 + API key。只读 key 足够；" +
                        "密钥只加密保存在本机，不写入收藏、Markdown 或日志。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                success?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (busy) return@TextButton
                    busy = true
                    error = null
                    success = null
                    val candidateLogin = login.trim()
                    val candidateKey = apiKey.trim()
                    scope.launch {
                        runCatching {
                            AppGraph.danbooruClientForCredentials(candidateLogin, candidateKey)
                                .fetchProfile()
                        }.onSuccess { profile ->
                            runCatching {
                                DanbooruAccountStore.save(context, candidateLogin, candidateKey)
                            }.onSuccess {
                                stored = DanbooruAccountStore.current()
                                apiKey = ""
                                success = buildString {
                                    append("连接成功：")
                                    append(profile.name)
                                    profile.level?.takeIf { it.isNotBlank() }?.let {
                                        append("（")
                                        append(it)
                                        append("）")
                                    }
                                }
                            }.onFailure {
                                error = "验证成功，但保存凭据失败：${it.message ?: it.javaClass.simpleName}"
                            }
                        }.onFailure {
                            error = describeLoginError(it)
                        }
                        busy = false
                    }
                },
                enabled = !busy && login.isNotBlank() && apiKey.isNotBlank(),
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("测试并保存")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("关闭") }
        },
    )
}

private fun describeLoginError(error: Throwable): String = when (error) {
    is GalleryDlException.Restricted ->
        "认证失败：用户名或 API key 不正确，或者这个 key 没有读取资料/读取权限。"
    is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试。"
    is GalleryDlException.Network -> "网络错误：${error.message ?: "无法连接 Danbooru"}"
    is GalleryDlException.BadResponse -> "服务器响应异常：${error.message.orEmpty()}"
    else -> error.message ?: error.javaClass.simpleName
}
