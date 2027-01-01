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
    onLocalMediaImport: () -> Unit,
    onDanbooruImport: () -> Unit,
    onNhentaiDirect: () -> Unit,
    onEhentaiDirect: () -> Unit,
    onPixivDirect: () -> Unit,
    onDownloadQueue: () -> Unit,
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
                title = "本地媒体导入",
                detail = "选择手机上的文件夹，把无来源本地媒体导入 Nexus/local；单文件生成 Work，多文件默认只建 Asset。",
                footnote = "不会与 Danbooru、Pixiv 等其他来源去重；可选创建只存数据库的本地用户 Pool。",
                onClick = onLocalMediaImport,
            )

            ImportOptionCard(
                title = "本地文件夹登记",
                detail = "选一个已经在手机上的文件夹，贴来源链接，导入后搬进库并写 sidecar。",
                // 现在真的会移动文件了，必须说清楚——这决定了用户还能不能找回原位置。
                footnote = "复制并校验通过后，原文件夹里的图片会被删除。",
                onClick = onLocalImport,
            )

            ImportOptionCard(
                title = "nhentai 直接下载",
                detail = "粘贴 nhentai gallery 链接，下载所有页面并自动保存到 Nexus/gallery。",
                footnote = "需要「所有文件访问」权限；下载完成前不会创建作品。",
                onClick = onNhentaiDirect,
            )

            ImportOptionCard(
                title = "e-hentai / exhentai 直接下载",
                detail = "粘贴 e-hentai 或 exhentai gallery 链接，按页下载页面图片并保存到 Nexus/gallery。",
                footnote = "exhentai 需要先在下载页的 Cookies 设置里粘贴登录 cookie。",
                onClick = onEhentaiDirect,
            )

            ImportOptionCard(
                title = "下载队列",
                detail = "查看所有来源的下载任务和进度；支持暂停、继续、取消、重试和清除已完成。",
                footnote = "同一时间只执行一个任务；Pixiv、Danbooru、nhentai、e-hentai、收藏同步都在这里。",
                onClick = onDownloadQueue,
            )

            ImportOptionCard(
                title = "Danbooru 链接导入",
                detail = "粘贴 Danbooru 帖子、画集或搜索链接，预览数量后加入下载队列。",
                footnote = "在「下载队列」里查看所有来源的进度。",
                onClick = onDanbooruImport,
            )

            ImportOptionCard(
                title = "Pixiv 单作品下载 / 检查更新",
                detail = "粘贴 /artworks/{id} 链接，下载全部 original 页面并保存到 Nexus/gallery；" +
                    "已有作品按锚点检查更新，只追加新内容。",
                footnote = "需要先验证过「所有文件访问」权限；需要登录时在采集页登录 Pixiv。",
                onClick = onPixivDirect,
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
