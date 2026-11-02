package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
 * 批量删除的结果汇总。
 *
 * ## 为什么不用一句话
 *
 * 批量删的结果是三档而不是两档：
 *
 * | 结果 | 含义 |
 * |---|---|
 * | **已删除** | 真的删掉了 |
 * | **已跳过** | 有 blocker（目录里有别人的文件），**没动任何东西** |
 * | **失败** | 执行时出错 |
 *
 * 用户需要知道哪些没删、为什么 —— 尤其是「跳过」这一档，
 * 那是可以手动处理后重试的。
 */
@Composable
fun BatchDeleteReportDialog(
    report: BatchDeleteReport,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除完成") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = buildString {
                        append("已删除 ${report.deleted} 个作品")
                        if (report.filesDeleted > 0) {
                            append("，共 ${report.filesDeleted} 个文件/目录")
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )

                if (report.skipped.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = "跳过 ${report.skipped.size} 个（未改动任何文件）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    report.skipped.take(10).forEach { s ->
                        ProblemLine(title = s.title, reason = s.reason)
                    }
                    if (report.skipped.size > 10) {
                        Text(
                            text = "…… 还有 ${report.skipped.size - 10} 个",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (report.failed.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = "失败 ${report.failed.size} 个",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    report.failed.take(10).forEach { f ->
                        ProblemLine(title = f.title, reason = f.reason, isError = true)
                    }
                    if (report.failed.size > 10) {
                        Text(
                            text = "…… 还有 ${report.failed.size - 10} 个",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
    )
}

@Composable
private fun ProblemLine(title: String, reason: String, isError: Boolean = false) {
    Column(modifier = Modifier.padding(bottom = 4.dp)) {
        Text(
            text = "· $title",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
