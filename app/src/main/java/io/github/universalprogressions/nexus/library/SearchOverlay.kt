package io.github.universalprogressions.nexus.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp

/**
 * 搜索浮层。
 *
 * ## 为什么不做成顶部常驻输入框
 *
 * 常驻输入框要么一直占着一行高度（没搜索时是浪费），要么点开才插进去
 * （会把内容顶下去一下）。浮层没有这个问题：不搜索时它根本不存在。
 *
 * ## 为什么居中对齐而不是贴顶
 *
 * 这一层的核心是**拇指**：居中的输入框，单手就能点到；贴顶的话要伸手。
 * 键盘弹出时 [imePadding] 把可用区域压到上半屏，`Alignment.Center`
 * 会让整块内容重新居中到键盘上方 —— 也就是「被键盘推上去」，
 * 不需要自己算位移。
 *
 * ## 标签在下半部
 *
 * 高级搜索的主体是标签。已选标签放在输入框下面，键盘弹起后正好落在
 * 「输入框与键盘之间」这段最顺手的区域。
 */
@Composable
fun SearchOverlay(
    query: String,
    tagFilters: List<String>,
    onQueryChange: (String) -> Unit,
    /** 切换一个标签（不在筛选里就加上，在就移除）。 */
    onToggleTag: (String) -> Unit,
    onDismiss: () -> Unit,
    /** 标签前缀补全，只返回库里确实用过的。 */
    suggestTags: suspend (String) -> List<String>,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    var tagInput by rememberSaveable { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(emptyList<String>()) }

    // 打开就是要打字：焦点和键盘一起拉起来。
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }

    LaunchedEffect(tagInput) {
        suggestions = if (tagInput.isBlank()) {
            emptyList()
        } else {
            suggestTags(tagInput.trim())
        }
    }

    BackHandler(onBack = onDismiss)

    Box(modifier = Modifier.fillMaxSize().imePadding()) {
        // 遮罩单独一层，放内容**后面**：点空白关掉，点内容不穿透。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f))
                .clickable(onClick = onDismiss),
        )

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                // 内容再多也不撑破屏幕；键盘占了半屏时这里会变成滚动。
                .heightIn(max = 460.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("搜索", style = MaterialTheme.typography.labelLarge)

            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text("搜标题") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
            )

            OutlinedTextField(
                value = tagInput,
                onValueChange = { tagInput = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("加标签筛选…") },
                leadingIcon = { Text("#", style = MaterialTheme.typography.titleMedium) },
                singleLine = true,
            )

            // 补全结果：只列库里用过的标签，点一下加进筛选。
            suggestions.forEach { name ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            onToggleTag(name)
                            tagInput = ""
                        }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "加入筛选",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 已选标签：AND 语义，所以用「已选」而不是「或」。
            if (tagFilters.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    tagFilters.forEach { tag ->
                        AssistChip(
                            onClick = { onToggleTag(tag) },
                            label = { Text(tag) },
                            trailingIcon = {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "移除 $tag",
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
