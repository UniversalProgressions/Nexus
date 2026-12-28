package io.github.universalprogressions.nexus.favorites

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mikepenz.markdown.m3.Markdown
import io.github.universalprogressions.nexus.ui.NexusMarkdownLink
import io.github.universalprogressions.nexus.ui.resolveNexusMarkdownLink

/**
 * 新建/编辑一条收藏查询。备注始终是 Markdown 源文本；预览用库渲染。
 *
 * `note.md` 不参与机器状态；保存/校验失败不会改写已存在的文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoriteEditScreen(
    vm: FavoritesViewModel,
    recordId: String?,
    /** 从标签筛选 / Danbooru 搜索链接预填的新收藏查询；编辑已有收藏时忽略。 */
    presetQuery: String = "",
    /** 点开 `nexus://collect/danbooru?tags=...` 时进入采集页。 */
    onOpenCollect: (String) -> Unit = {},
    onBack: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val saveState by vm.saveState.collectAsStateWithLifecycle()
    val record = if (recordId == null) null else state.records.firstOrNull { it.meta.id == recordId }
    val context = LocalContext.current
    val platformUriHandler = LocalUriHandler.current
    val markdownUriHandler = remember(context, platformUriHandler, onOpenCollect) {
        object : UriHandler {
            override fun openUri(uri: String) {
                when (val target = resolveNexusMarkdownLink(uri)) {
                    is NexusMarkdownLink.CollectSearch -> onOpenCollect(target.url)
                    is NexusMarkdownLink.External ->
                        runCatching { platformUriHandler.openUri(target.url) }.onFailure {
                            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
                        }
                    is NexusMarkdownLink.Blocked ->
                        Toast.makeText(context, target.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    var title by rememberSaveable(recordId, presetQuery) {
        mutableStateOf(if (recordId == null) suggestedFavoriteTitle(presetQuery) else "")
    }
    var query by rememberSaveable(recordId, presetQuery) {
        mutableStateOf(if (recordId == null) presetQuery.trim() else "")
    }
    var note by rememberSaveable(recordId, presetQuery) { mutableStateOf("") }
    var initialized by rememberSaveable(recordId, presetQuery) { mutableStateOf(recordId == null) }
    var preview by rememberSaveable(recordId, presetQuery) { mutableStateOf(false) }

    LaunchedEffect(recordId, presetQuery) { vm.clearSaveState() }

    LaunchedEffect(recordId, state.loading, record) {
        if (!initialized && record != null) {
            title = record.meta.title
            query = record.meta.query
            note = record.note
            initialized = true
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(if (recordId == null) "新建收藏" else "编辑收藏") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !saveState.saving) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            vm.save(recordId, title, query, note) { onBack() }
                        },
                        enabled = initialized && query.isNotBlank() && !saveState.saving,
                    ) {
                        Text(if (saveState.saving) "保存中…" else "保存")
                    }
                },
            )
        },
    ) { innerPadding ->
        when {
            recordId != null && !initialized && state.loading -> {
                Box(
                    modifier = Modifier.padding(innerPadding).fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            recordId != null && !initialized -> {
                Column(
                    modifier = Modifier.padding(innerPadding).fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("找不到这条收藏", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = state.error ?: "它可能已被删除，或者 meta.json 无法读取。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            else -> {
                Column(
                    modifier = Modifier
                        .padding(innerPadding)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("标题（可选）") },
                        singleLine = true,
                        enabled = !saveState.saving,
                    )

                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Danbooru 查询") },
                        minLines = 2,
                        maxLines = 5,
                        enabled = !saveState.saving,
                        supportingText = {
                            Text("空格 = AND，or = OR，-tag = 排除，可用括号分组")
                        },
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !preview,
                            onClick = { preview = false },
                            label = { Text("编辑") },
                        )
                        FilterChip(
                            selected = preview,
                            onClick = { preview = true },
                            label = { Text("预览") },
                        )
                    }

                    if (preview) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            if (note.isBlank()) {
                                Box(
                                    modifier = Modifier.padding(16.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Text(
                                        text = "还没有备注。切换到「编辑」写一些 Markdown。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                CompositionLocalProvider(LocalUriHandler provides markdownUriHandler) {
                                    Markdown(
                                        content = note,
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = note,
                            onValueChange = { note = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Markdown 备注") },
                            minLines = 8,
                            maxLines = 20,
                            enabled = !saveState.saving,
                        )
                    }

                    saveState.error?.let {
                        Text(
                            text = "保存失败：$it",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Text(
                        text = "收藏保存在库根的 favorites/<id>/；查询是权威，关键词从查询派生。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
