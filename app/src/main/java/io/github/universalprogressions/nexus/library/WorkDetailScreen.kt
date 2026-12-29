package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.universalprogressions.nexus.database.WorkMember

/**
 * 一个作品的详情：按页序展示全部图片。
 *
 * 目前**只显示缩略图网格**，点击没有反应 —— 大图查看器还没做。
 * 这样至少能确认「导入的到底是哪几张图」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkDetailScreen(
    vm: LibraryViewModel,
    onBack: () -> Unit,
    /** 点击某一页：打开大图查看器，参数是该页在列表里的 0-based 索引。 */
    onOpenPage: (Int) -> Unit = {},
    /** 按选中的标签筛选：回到库列表并按这些标签（AND）筛选。 */
    onFilterByTags: (List<String>) -> Unit = {},
    /** Pixiv 作品：打开“重新匹配作者”界面。 */
    onOpenAuthorMatch: () -> Unit = {},
) {
    val state by vm.detail.collectAsStateWithLifecycle()

    // 删除入口不在这里 —— 它移到了库列表的多选（docs/ui.md）。
    // 理由：删一个作品需要先看“会删什么”，那是库列表的批量操作更适合承担的事；
    // 在详情页里删，用户得先进去看一眼再删，反而多一步。

    // 刷新结果用对话框展示。
    //
    // 试过两个方案都不行：
    // - Box 里 align(TopCenter) 的横幅：被同级的 LazyVerticalGrid 盖住；
    // - Snackbar：showSnackbar 是挂起的，而 detail state 在刷新后还会更新，
    //   effect 被取消，Snackbar 还没显示就被收走。
    //
    // 对话框是独立的窗口层，不受这些问题影响。
    state.refreshMessage?.let { message ->
        AlertDialog(
            onDismissRequest = vm::dismissRefreshMessage,
            confirmButton = {
                TextButton(onClick = vm::dismissRefreshMessage) { Text("知道了") }
            },
            title = { Text("刷新结果") },
            text = { Text(message) },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.summary?.title ?: "作品",
                        maxLines = 1,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    // 刷新只扫**这个作品的目录**，不扫全盘 ——
                    // 全盘扫描实测 2.5 万文件、几分钟，且产出无归属。
                    if (state.refreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 8.dp).size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        IconButton(onClick = vm::refreshCurrentWork) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新这个作品")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when {
                state.loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                state.error != null -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(state.error ?: "", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                state.members.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("这个作品没有成员", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 120.dp),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // 标签占满整行，排在图片前面。
                        // 一本漫画的标签描述整本（见 docs/spec/importer.md §2.1），
                        // 所以放在顶部而不是逐页显示。
                        val hasPixivSource = state.summary?.sources?.any { it.site == "pixiv" } == true ||
                            state.summary?.source?.site == "pixiv"
                        if (state.authors.isNotEmpty() || hasPixivSource) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = if (state.authors.isEmpty()) {
                                            "作者：未关联"
                                        } else {
                                            "作者：" + state.authors.joinToString("、") {
                                                "${it.second} (#${it.first})"
                                            }
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    if (hasPixivSource) {
                                        TextButton(onClick = onOpenAuthorMatch) {
                                            Text("重新匹配作者")
                                        }
                                    }
                                }
                            }
                        }
                        if (state.tags.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                TagSection(state.tags, onFilter = onFilterByTags)
                            }
                        }

                        itemsIndexed(
                            state.members,
                            key = { _, m -> m.assetId.asUuidString() },
                        ) { index, member ->
                            PageCell(
                                pageNumber = index + 1,
                                member = member,
                                onClick = { onOpenPage(index) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 一页。
 *
 * 页码用**宫格内的位置**而不是数据库里的 role —— 因为 role 现在全是 `Page`，
 * 没有可读信息，而用户关心的是「这是第几页」。
 */
@Composable
private fun PageCell(
    pageNumber: Int,
    member: WorkMember,
    onClick: () -> Unit,
) {
    Column(
        Modifier.clickable(
            // 文件不在时点不进去 —— 开了也只是一片黑
            enabled = member.path != null,
            onClick = onClick,
        ),
    ) {
        CoverImage(
            path = member.path,
            contentDescription = "第 $pageNumber 页",
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(6.dp)),
            targetSize = 200,
        )
        Text(
            text = if (member.path == null) "$pageNumber（文件缺失）" else "$pageNumber",
            style = MaterialTheme.typography.labelSmall,
            color = if (member.path == null) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
