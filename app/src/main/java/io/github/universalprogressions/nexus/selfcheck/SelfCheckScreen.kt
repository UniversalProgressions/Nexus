package io.github.universalprogressions.nexus.selfcheck

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * 首次启动的自检页。
 *
 * ## 两种结局
 *
 * - **阻断项全过** → 界面自己调 [onPassed] 进入主界面（不需要用户点）；
 * - **有阻断项失败** → 停在这里，提供「重试」和「复制诊断信息」。
 *
 * 「复制诊断信息」比截图可靠：用户不用描述问题，我们拿到的也是完整数据。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelfCheckScreen(
    vm: SelfCheckViewModel,
    onPassed: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    // 阻断项全过就自动放行，不需要用户再点一次
    if (state.finished && state.blockingPassed) {
        onPassed()
        return
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { TopAppBar(title = { Text("正在准备") }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding).fillMaxSize(),
        ) {
            // 顶部说明
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.running) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text("首次启动，正在检查环境…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else if (state.hasBlockingFailure) {
                    Text("启动检查未通过", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "请把下面的诊断信息发给我们。点「复制诊断信息」会复制全部内容，" +
                            "比截图更完整。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.results) { result -> ResultRow(result) }
            }

            // 只在阻断性失败时给操作按钮
            if (state.hasBlockingFailure) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            vm.copyDiagnostics(context)
                            copied = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (copied) "已复制到剪贴板" else "复制诊断信息")
                    }
                    OutlinedButton(
                        onClick = { vm.run() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("重试")
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultRow(result: CheckResult) {
    val container = when (result.passed) {
        false -> MaterialTheme.colorScheme.errorContainer
        true -> MaterialTheme.colorScheme.surfaceVariant
        null -> MaterialTheme.colorScheme.surfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = buildString {
                    append(
                        when (result.passed) {
                            true -> "✓ "
                            false -> "✗ "
                            null -> "… "
                        },
                    )
                    append(result.name)
                    if (!result.blocking) append("（仅信息）")
                },
                style = MaterialTheme.typography.titleSmall,
            )
            if (result.detail.isNotBlank()) {
                Text(
                    text = result.detail,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
