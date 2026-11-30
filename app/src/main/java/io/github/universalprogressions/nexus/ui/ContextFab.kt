package io.github.universalprogressions.nexus.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** 悬浮按钮里的一个动作。 */
data class FabAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

/**
 * 页面级操作气泡。
 *
 * ## 为什么不放在顶栏
 *
 * 顶栏在单手设备的顶部，够到要伸开手掌；而且顶栏应该留给**只读信息**
 * （标题、地址、计数）。操作下沉到拇指区之后，屏幕上方的空间就还给内容。
 *
 * ## 一个动作就不展开
 *
 * 只有一个动作时，点一下直接执行 —— 让人再点一次「展开」纯属多余。
 * 有多个动作时才展开成一列，每个带文字标签（纯图标认不出来）。
 *
 * 每个页面自己决定放哪些动作，这个组件不预设业务。
 */
@Composable
fun ContextFab(
    actions: List<FabAction>,
    modifier: Modifier = Modifier,
) {
    if (actions.isEmpty()) return

    if (actions.size == 1) {
        val only = actions.first()
        FloatingActionButton(onClick = only.onClick, modifier = modifier) {
            Icon(only.icon, contentDescription = only.label)
        }
        return
    }

    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (expanded) {
            actions.forEach { action ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 标签放在按钮左边，压在页面上 —— 给它一层底色才读得清。
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        tonalElevation = 3.dp,
                    ) {
                        Text(
                            text = action.label,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    SmallFloatingActionButton(
                        onClick = {
                            expanded = false
                            action.onClick()
                        },
                    ) {
                        Icon(action.icon, contentDescription = action.label)
                    }
                }
            }
        }

        FloatingActionButton(onClick = { expanded = !expanded }) {
            Icon(
                imageVector = if (expanded) Icons.Default.Close else Icons.Default.Add,
                contentDescription = if (expanded) "收起操作" else "更多操作",
            )
        }
    }
}
