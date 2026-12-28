package io.github.universalprogressions.nexus.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.universalprogressions.nexus.ui.capacityLabel
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 查看器要展示的作品元数据。
 *
 * 由 `NexusApp` 从 `WorkDetailUiState` 装配 —— 这个包不碰数据库，
 * 只负责"把已经有的东西排版出来"。
 */
data class WorkMetadataUi(
    val title: String,
    /** 来源站点；null 表示手动导入。 */
    val site: String?,
    /** 来源 id（帖子号 / gallery id）。 */
    val post: String?,
    /** 所有来源元数据（多来源用多行展示：`site · sourceId`）。 */
    val sources: List<String> = emptyList(),
    val kind: String,
    val layout: String,
    val createdAt: Long,
    val memberCount: Long,
    val totalBytes: Long,
    /** 标签：名字 → 分类。 */
    val tags: List<Pair<String, String>>,
    val folderPath: String?,
    val sidecarPath: String?,
)

/**
 * 作品元数据浮层。
 *
 * 半透明遮罩 + 居中卡片，和采集页的站点浮层、库页的搜索浮层是同一套语言。
 * 内容**只读** —— 这里是"看清楚它是什么"，不是编辑面板。
 */
@Composable
fun WorkMetadataSheet(
    metadata: WorkMetadataUi?,
    onDismiss: () -> Unit,
    /** 点标签：回到库列表并按这个标签筛选。 */
    onTagClick: (String) -> Unit = {},
    /** 给当前已有 Work 添加另一来源元数据；null 表示不支持。 */
    onAddSource: (() -> Unit)? = null,
) {
    val noRipple = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable(interactionSource = noRipple, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                // 吃掉点击，别冒泡到遮罩上把自己关掉
                .clickable(interactionSource = noRipple, indication = null) {},
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "元数据",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                }

                if (metadata == null) {
                    Text(
                        text = "还在加载…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    return@Column
                }

                Text(
                    text = metadata.title.ifBlank { "（无标题）" },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )

                HorizontalDivider()

                if (metadata.sources.isNotEmpty()) {
                    MetaRow("来源", metadata.sources.joinToString("\n"))
                } else metadata.site?.let { site ->
                    MetaRow("来源", buildString {
                        append(site)
                        metadata.post?.let { append(" · ").append(it) }
                    })
                }
                onAddSource?.let { addSource ->
                    TextButton(onClick = addSource) {
                        Text("添加来源 / 关联元数据")
                    }
                }
                MetaRow("类型", metadata.kind)
                MetaRow("形态", metadata.layout)
                MetaRow("加入时间", formatTime(metadata.createdAt))
                MetaRow(
                    "文件",
                    "${metadata.memberCount} 个 · ${capacityLabel(metadata.totalBytes)}",
                )

                metadata.folderPath?.let { MetaRow("目录", it, monospace = true) }
                metadata.sidecarPath?.let { MetaRow("sidecar", it, monospace = true) }

                if (metadata.tags.isNotEmpty()) {
                    HorizontalDivider()
                    TagSection(metadata.tags, onTagClick)
                }
            }
        }
    }
}

@Composable
private fun MetaRow(label: String, value: String, monospace: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(72.dp),
        )
        Text(
            text = value,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp)
            } else {
                MaterialTheme.typography.bodyMedium
            },
            fontFamily = if (monospace) FontFamily.Monospace else null,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 标签按分类分组。
 *
 * 顺序固定（画师 → 版权 → 角色 → 通用 → 元），这样同一个作品的
 * 元数据每次打开位置一致，用户能形成肌肉记忆。
 */
@Composable
private fun TagSection(
    tags: List<Pair<String, String>>,
    onTagClick: (String) -> Unit,
) {
    val order = listOf("artist", "copyright", "character", "general", "meta")

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "标签（${tags.size}）",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val grouped = tags.groupBy { it.second }
        val categories = grouped.keys.sortedBy { key ->
            order.indexOf(key).takeIf { it >= 0 } ?: order.size
        }

        categories.forEach { category ->
            val names = grouped.getValue(category).map { it.first }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = categoryLabel(category),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.width(48.dp),
                )
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    names.forEach { name ->
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.clickable { onTagClick(name) },
                        ) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun categoryLabel(category: String): String = when (category) {
    "artist" -> "画师"
    "copyright" -> "版权"
    "character" -> "角色"
    "general" -> "通用"
    "meta" -> "元"
    else -> category
}

private fun formatTime(millis: Long): String {
    if (millis <= 0L) return "—"
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
    }.getOrDefault("—")
}

/**
 * 从详情状态装配元数据。
 *
 * `summary` 还没加载时返回 null —— 浮层会显示「还在加载…」。
 * 这里不做任何 IO：数据在 `openWork()` 时已经取回来了。
 */
fun WorkDetailUiState.toMetadataUi(): WorkMetadataUi? {
    val summary = summary ?: return null
    val sourceLines = summary.sources.map { "${it.site} · ${it.sourceId}" }
        .ifEmpty { listOfNotNull(summary.source?.let { "${it.site} · ${it.post}" }) }

    return WorkMetadataUi(
        title = summary.title,
        site = summary.sources.firstOrNull()?.site ?: summary.source?.site,
        post = summary.sources.firstOrNull()?.sourceId ?: summary.source?.post,
        sources = sourceLines,
        kind = when (summary.kind) {
            WorkKind.Standalone -> "单张"
            WorkKind.Sequence -> "组图"
            // 其它类型（Parallel / Series …）直接用枚举名，
            // 总比漏一个分支编译不过强 —— 加新类型时这里是唯一要回来看的地方。
            else -> summary.kind.name
        },
        layout = when (summary.layout) {
            WorkLayout.Folder -> "目录"
            WorkLayout.Flat -> "平铺"
        },
        createdAt = summary.createdAt,
        memberCount = summary.memberCount,
        totalBytes = members.sumOf { it.byteSize },
        tags = tags,
        folderPath = summary.folderPath,
        sidecarPath = summary.sidecarPath,
    )
}
