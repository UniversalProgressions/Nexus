package io.github.universalprogressions.nexus.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.universalprogressions.nexus.common.LinkAnalysis

/**
 * 剪贴板检查结果的卡片。
 *
 * 视觉上是一个**浮层**：半透明背景 + 居中卡片，能看见底下的应用。
 *
 * 点卡片外面（半透明区域）关闭，这是浮层的标准交互。
 */
@Composable
fun ClipboardCheckCard(
    state: CheckUiState,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onOpenApp: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            // 点空白关闭；卡片自己消费点击，不会穿透到这里
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(min = 280.dp, max = 380.dp)
                .padding(24.dp)
                // 卡片自己吃掉点击，避免点内容时关闭
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "剪贴板检查",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )

                if (state.error != null) {
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = onRetry) { Text("重试") }
                }

                state.result?.let { result ->
                    ResultBody(result = result, rawText = state.rawText, onOpenApp = onOpenApp)
                }

                Box(modifier = Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = onClose,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultBody(
    result: LinkAnalysis,
    rawText: String?,
    onOpenApp: () -> Unit,
) {
    when (result) {
        is LinkAnalysis.Supported -> {
            // 正常情况下走不到这里 —— `ClipboardCheckActivity` 在能处理时
            // 会**直接跳导入页**，不弹卡片。
            // 保留这个分支是为了「跳转失败」时至少有东西显示。
            Text(
                text = "✓ 可以处理",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = OK_COLOR,
            )
            Text(result.summary, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onOpenApp, modifier = Modifier.fillMaxWidth()) {
                Text("打开导入页")
            }
        }

        is LinkAnalysis.RecognizedButUnavailable -> {
            Text(
                text = "⚠ 认出来了，但暂时不行",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = WARN_COLOR,
            )
            Text(result.reason, style = MaterialTheme.typography.bodyMedium)

            result.hint?.let { hint ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = hint,
                        modifier = Modifier.padding(10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        is LinkAnalysis.Unrecognized -> {
            Text(
                text = "✗ 无法处理",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(result.reason, style = MaterialTheme.typography.bodyMedium)
        }
    }

    // 显示实际读到了什么 —— 用户常犯的错是「复制的不是链接」
    rawText?.let { text ->
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = text,
                modifier = Modifier.padding(8.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private val OK_COLOR = Color(0xFF2E7D32)
private val WARN_COLOR = Color(0xFFEF6C00)
