package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import io.github.universalprogressions.nexus.importflow.SourceAttachOutcome
import kotlinx.coroutines.launch

/**
 * 给已有 Work 添加另一来源元数据（不移动/替换文件）。
 *
 * 只接受 nhentai / e-hentai / exhentai gallery URL；成功后调用方刷新详情。
 */
@Composable
internal fun AddSourceDialog(
    onDismiss: () -> Unit,
    onAttach: suspend (String) -> SourceAttachOutcome,
) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<SourceAttachOutcome?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("添加来源元数据") },
        text = {
            Column(modifier = Modifier.padding(top = 4.dp)) {
                Text(
                    "粘贴 nhentai 或 e-hentai / exhentai gallery 链接。只追加来源元数据/标签，不移动或替换已有文件。",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        outcome = null
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Gallery URL") },
                    singleLine = true,
                    enabled = !busy,
                )
                outcome?.let { result ->
                    Text(
                        text = result.message,
                        modifier = Modifier.padding(top = 8.dp),
                        color = if (result.success) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        outcome = runCatching { onAttach(input) }
                            .getOrElse { SourceAttachOutcome(false, "添加失败：${it.message ?: it.javaClass.simpleName}") }
                        busy = false
                    }
                },
                enabled = !busy && input.isNotBlank(),
            ) { Text(if (busy) "正在获取…" else "获取并添加") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("关闭") }
        },
    )
}
