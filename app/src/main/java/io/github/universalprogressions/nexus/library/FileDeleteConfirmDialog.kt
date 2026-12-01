package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * **第二次确认**：真的要把文件从磁盘上删掉。
 *
 * ## 为什么还要一次
 *
 * 第一个对话框说的是「会删什么」，这个说的是「**删了就没有了**」。
 * 两件事分开确认：前者是知情，后者是对不可逆的确认。
 * 默认动作永远是「只从库中移除」，所以走到这一步的人已经主动偏离了默认。
 *
 * 列表里给**具体路径**，而不是只给一个数字 ——
 * 「删 3 个文件」和「删 /storage/.../abc.jpg」给人的分量完全不同。
 */
@Composable
internal fun FileDeleteConfirmDialog(
    preview: List<PreviewItem>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val deletable = preview.filter { it.willDelete }
    val fileCount = deletable.sumOf { it.fileCount }
    val samples = deletable.flatMap { it.sampleFiles }.take(5)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除文件？") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "这会把 $fileCount 个文件从磁盘上删掉，无法恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "${deletable.size} 个作品的记录也会一起移除。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (samples.isNotEmpty()) {
                    Text(
                        text = "包括：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    samples.forEach { path ->
                        Text(
                            text = path,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (fileCount > samples.size) {
                        Text(
                            text = "…… 还有 ${fileCount - samples.size} 个",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Text(
                    // 说明为什么 sidecar 必须一起删，否则用户会以为恢复还能救回来。
                    text = "应用写在图片旁边的 sidecar 也会一起删除，" +
                        "否则下次「从磁盘恢复」会把它们重新建回来。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text("删除文件")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
