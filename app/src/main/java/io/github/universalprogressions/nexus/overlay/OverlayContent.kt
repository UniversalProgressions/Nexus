package io.github.universalprogressions.nexus.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 悬浮球。
 *
 * ## 只有一个球，没有展开面板
 *
 * 原本设计是「点开 → 展开面板 → 粘贴并检查」。但**读剪贴板必须在前台**，
 * 而悬浮窗不算前台，所以面板里的按钮读不到剪贴板。
 *
 * 现在点球直接启动 [ClipboardCheckActivity]（透明 Activity），
 * 由它读剪贴板并显示结果卡片。球本身就只是入口。
 */
@Composable
fun OverlayBubble(
    onClick: () -> Unit,
    onDrag: (dx: Int, dy: Int) -> Unit,
) {
    Box(
        modifier = Modifier
            .size(BUBBLE_SIZE)
            .clip(CircleShape)
            .background(BRAND)
            // 拖动：只在实际移动时消费事件
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x.toInt(), dragAmount.y.toInt())
                }
            }
            // 点击：拖动时 detectDragGestures 已消费事件，不会走到这里
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onClick() })
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "链",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
        )
    }
}

private val BUBBLE_SIZE = 48.dp
private val BRAND = Color(0xFF4A6FE3)
