package io.github.universalprogressions.nexus.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * Pool 搜索浮层。
 *
 * 与 Work 的 [SearchOverlay] 同样的悬浮布局：草稿在浮层里编辑，点「应用」才一次性提交。
 * Pool 搜索只有标题和标签两个维度，标签沿用“逗号分隔、多个标签 AND”的输入约定，
 * 所以这里不显示 Work 搜索里的来源筛选和标签补全。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun PoolSearchOverlay(
    initialQuery: String,
    initialTagQuery: String,
    onApply: (query: String, tagQuery: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    var query by rememberSaveable(initialQuery, initialTagQuery) {
        mutableStateOf(initialQuery)
    }
    var tagQuery by rememberSaveable(initialQuery, initialTagQuery) {
        mutableStateOf(initialTagQuery)
    }

    // 打开就是要打字：焦点和键盘一起拉起来。
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }

    BackHandler(onBack = onDismiss)

    Box(modifier = Modifier.fillMaxSize().imePadding()) {
        // 遮罩放在内容后面：点空白关掉，点内容不穿透。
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
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("搜索 Pool", style = MaterialTheme.typography.labelLarge)

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .testTag("pool-search-title"),
                placeholder = { Text("搜标题、显示标题或注释") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
            )

            OutlinedTextField(
                value = tagQuery,
                onValueChange = { tagQuery = it },
                modifier = Modifier.fillMaxWidth().testTag("pool-search-tag-input"),
                placeholder = { Text("标签（逗号分隔，多个标签为 AND）") },
                leadingIcon = { Text("#", style = MaterialTheme.typography.titleMedium) },
                singleLine = true,
            )

            Text(
                text = "标签只匹配 Pool 自身标签；多个标签为 AND。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    modifier = Modifier.testTag("pool-search-clear"),
                    onClick = {
                        query = ""
                        tagQuery = ""
                    },
                ) {
                    Text("清空")
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    modifier = Modifier.testTag("pool-search-cancel"),
                    onClick = onDismiss,
                ) {
                    Text("取消")
                }
                Button(
                    modifier = Modifier.testTag("pool-search-apply"),
                    onClick = {
                        onApply(query.trim(), tagQuery.trim())
                        onDismiss()
                    },
                ) {
                    Text("应用")
                }
            }
        }
    }
}
