package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
 * | Original（就地） | **默认只删 DB，文件不动** |
 *
 * 而且有 blocker 的（目录里有别人的文件）**不能删**。
 *
 * 所以用户必须在动手前看到逐条结果，而不是一句「确定删除 5 个吗？」。
 *
 * ## 默认是"只移除"
 *
 * 主按钮永远是「仅从库中移除」。想连文件一起删，得走 [onDeleteFiles]
 * 那条路 —— 它会把用户带到**第二次确认**（见 `FileDeleteConfirmDialog`）。
 * 两步分开：先说清"删什么"，再说清"删了就没有了"。
 */
@Composable
fun BatchDeleteConfirmDialog(
    preview: List<PreviewItem>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    /** 用户要求"连文件一起删"；null 时不显示该入口。 */
    onDeleteFiles: (() -> Unit)? = null,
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
                // 只有当某条计划本身就会删文件时才标红 ——
                // 「只从库中移除」不是破坏性操作，标红会吓到人。
                val deletesFiles = deletable.any { it.fileCount > 0 }
                Button(
                    onClick = onConfirm,
                    colors = if (deletesFiles) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                ) {
                    Text("移除")
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismiss) {
                    Text(if (deletable.isEmpty()) "知道了" else "取消")
                }
                // 只有"就地"的作品才需要这个入口：Managed 的默认动作已经删文件了。
                if (onDeleteFiles != null && deletable.isNotEmpty()) {
                    TextButton(onClick = onDeleteFiles) {
                        Text("同时删除文件…", color = MaterialTheme.colorScheme.error)
                    }
                }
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
