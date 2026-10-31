package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 标签区，支持多选。
 *
 * ## 交互
 *
 * - **单击** = 选中/取消选中（多选，AND 语义）；
 * - 选了一个或更多时，右侧出现「筛选」按钮；
 * - 没选任何标签时点「筛选」不会出现。
 *
 * ## 为什么不做「单击直接跳转」
 *
 * 单击直接跳走的话，用户想选第二个标签就必须回到详情页再点一次 ——
 * 多选根本没法用。所以改成先选后确认。
 *
 * 代价是多一步点击。但「按标签筛选」本来就是有意图的操作，
 * 多一步反而避免误触 —— 在手机上滑动列表时误点标签很常见。
 */
@Composable
fun TagSection(
    tags: List<Pair<String, String>>,
    onFilter: (List<String>) -> Unit,
) {
    var selected by remember(tags) { mutableStateOf(emptySet<String>()) }

    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (selected.isEmpty()) {
                    "标签 · ${tags.size}"
                } else {
                    "已选 ${selected.size} / ${tags.size}"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (selected.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { selected = emptySet() }) {
                        Text("清除", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(
                        onClick = { onFilter(selected.toList()) },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 12.dp,
                            vertical = 4.dp,
                        ),
                    ) {
                        Text("筛选", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tags.forEach { (name, category) ->
                val isSelected = name in selected

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = when {
                        // 选中态一律用主色，保证「已选」比分类更显眼
                        isSelected -> MaterialTheme.colorScheme.primaryContainer
                        category == "artist" -> MaterialTheme.colorScheme.secondaryContainer
                        category == "copyright" -> MaterialTheme.colorScheme.tertiaryContainer
                        category == "character" -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    modifier = Modifier.clickable {
                        selected = if (isSelected) selected - name else selected + name
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (isSelected) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        Text(
                            text = name,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
            }
        }
    }
}
