package io.github.universalprogressions.nexus.importflow

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 导入首页：先选走哪条路。
 *
 * ## 为什么需要这一层
 *
 * 「本地文件夹登记」和「Danbooru 链接导入」的流程差别太大，
 * 合进一个界面会让所有字段可选、所有分支都要判空（见 `ImportViewModel`
 * 与 `DanbooruImportViewModel` 各自的注释）。
 *
 * 但在**导航**上它们是一件事——用户想的是「我要导入」。所以中间加一层
 * 只做分流，两个界面各自保持干净。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportHomeScreen(
    onLocalImport: () -> Unit,
    onDanbooruImport: () -> Unit,
    /** 底部常驻导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { TopAppBar(title = { Text("导入") }) },
        bottomBar = bottomBar,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ImportOptionCard(
                title = "本地文件夹登记",
                detail = "已经在手机上的文件夹，选目录 + 贴来源链接，就地登记。",
                // 说明代价：这不是「下载」，别让人以为点了就会去网上拉。
                footnote = "不会移动或复制你的文件。",
                onClick = onLocalImport,
            )

            ImportOptionCard(
                title = "Danbooru 链接导入",
                detail = "贴一个帖子链接，拉取整棵关系树（父帖、子帖、同系列版本）并下载。",
                footnote = "默认只导入这一张；大系列会先问你。",
                onClick = onDanbooruImport,
            )
        }
    }
}

@Composable
private fun ImportOptionCard(
    title: String,
    detail: String,
    footnote: String,
    onClick: () -> Unit,
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = footnote,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}
