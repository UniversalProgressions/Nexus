package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 批量删除的**确认**对话框 —— 展示预演结果。
 *
 * ## 为什么必须预演
 *
 * 删除不可逆。对不同的 work 形态，「删除」意味着完全不同的事：
 *
 * | 形态 | 删什么 |
 * |---|---|
 * | Managed + Folder | 整个目录 |
 * | Managed + Flat | 只删文件，目录保留 |
 * | Original（就地） | 只删 DB，**文件不动** |
 *
 * 而且有 blocker 的（目录里有别人的文件）**不能删**。
 *
 * 所以用户必须在动手前看到逐条结果，而不是一句「确定删除 5 个吗？」。
 */
@Composable
fun BatchDeleteConfirmDialog(
    preview: List<PreviewItem>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val deletable = preview.filter { it.willDelete }
    val blocked = preview.filterNot { it.willDelete }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (deletable.isEmpty()) "无法删除" else "删除 ${deletable.size} 个作品？",
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (deletable.isNotEmpty()) {
                    Text(
                        text = "以下作品会被删除：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    deletable.forEach { item ->
                        PreviewLine(item = item, isBlocked = false)
                    }
                }

                if (blocked.isNotEmpty()) {
                    if (deletable.isNotEmpty()) HorizontalDivider()
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                text = "以下 ${blocked.size} 个会被跳过（不会动任何文件）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            blocked.forEach { item ->
                                PreviewLine(item = item, isBlocked = true)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (deletable.isNotEmpty()) {
                Button(
                    onClick = onConfirm,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("删除")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (deletable.isEmpty()) "知道了" else "取消")
            }
        },
    )
}

@Composable
private fun PreviewLine(item: PreviewItem, isBlocked: Boolean) {
    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(
            text = "· ${item.title}",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = if (isBlocked) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        Text(
            text = item.detail,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
            fontFamily = FontFamily.Monospace,
            color = if (isBlocked) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
