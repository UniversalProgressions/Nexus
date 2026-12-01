package io.github.universalprogressions.nexus.collect

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * 采集入口。
 *
 * ## 它不是浏览器
 *
 * 目标是「逛着逛着把东西收进库」，不是「替代 Chrome」。所以**故意没有**：
 * 书签、历史记录、多标签、下载管理器、地址补全。
 * 每加一样都会让维护成本上一个台阶，而用户在这个场景里并不期待它们。
 *
 * ## 分层的边界
 *
 * - 这个文件是**唯一**碰 `WebView` 的地方；
 * - 状态迁移在 [CollectViewModel]；
 * - 「这页能做什么」在 [CollectDecision]（纯函数，有单测）。
 *
 * 换引擎（比如以后上 GeckoView）时，只有本文件要重写。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectScreen(
    presetUrl: String = "",
    /** 把整页交给已有的导入流程（当前只有 danbooru 会触发）。 */
    onOpenImport: (String) -> Unit,
    /** 全局底部导航，由 `NexusAppRoot` 提供。 */
    bottomBar: @Composable () -> Unit = {},
) {
    val vm: CollectViewModel = viewModel { CollectViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    val session = state.session

    /**
     * 是否正在手输地址。
     *
     * 页面加载后地址栏只是展示，不能再输入；而离开这一屏再回来会**恢复上次的页面**，
     * 于是「想去一个新网址」就没有入口了。点标题栏可以临时把起始页调出来。
     */
    var editingUrl by remember { mutableStateOf(false) }

    val context = LocalContext.current

    // WebView 只创建一次，配置全部在这里定死（见 ADR-AND-019 补记的边界）。
    val webView = remember {
        WebView(context).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                // 只允许网络资源：不读本地文件、不访问 content:// 提供者。
                // 第三方页面拿到这两种能力会放大攻击面。
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
            }

            webViewClient = object : WebViewClient() {

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    url?.let(vm::onPageStarted)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (view == null) return
                    vm.onPageFinished(url ?: "", view.canGoBack(), view.canGoForward())
                }

                /**
                 * 重定向与 `pushState` 之后真正生效的地址。
                 *
                 * `onPageStarted` 拿到的可能是跳转前那个，所以页面识别
                 * 以这里为准 —— 否则会出现「地址栏是对的，但识别结果还是上一页」。
                 */
                override fun doUpdateVisitedHistory(
                    view: WebView?,
                    url: String?,
                    isReload: Boolean,
                ) {
                    if (view == null || url == null) return
                    vm.onVisited(url, view.canGoBack(), view.canGoForward())
                }

                /**
                 * 只处理**主框架**错误。
                 *
                 * 子资源（图片、字体、统计脚本）失败是网页常态，
                 * 拿它们弹错会让正常页面看起来像坏了。
                 */
                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame != true) return
                    vm.onMainFrameError(error?.description?.toString() ?: "页面加载失败")
                }

                /**
                 * 只放行 http(s)。
                 *
                 * `intent://`、`market://`、`tel:` 这些会让 WebView 试图
                 * 拉起别的应用；在这个场景里既没用又不可控，直接挡掉。
                 */
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val target = request?.url?.toString() ?: return true
                    val allowed = target.startsWith("http://") || target.startsWith("https://")
                    // 拦下之后那次加载不会再有结束回调，必须主动复位加载态，
                    // 否则进度条会一直挂着。
                    if (!allowed) vm.onNavigationBlocked()
                    return !allowed
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    vm.onProgress(newProgress)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    vm.onTitle(title)
                }
            }
        }
    }

    // 加载目标：优先用预填链接，否则**恢复上次的地址**。
    //
    // ## 为什么需要恢复
    //
    // `viewModel` 在离开这个分支后仍然存活（它挂在 Activity 的
    // ViewModelStore 上，不随组合销毁），所以回到这一屏时 `session.url`
    // 还在；但 `remember` 出来的 WebView 已经随组合被销毁了。
    //
    // 只认 `presetUrl` 的话，从上一条路径（库 → 浏览，presetUrl 为空）
    // 回来会是一片白茫茫的 WebView —— 既不是页面也不是起始页。
    // 真机上踩到过一次。
    //
    // 代价是回来要重新加载（滚动位置丢失）。会话级保留留给多标签那一期。
    LaunchedEffect(Unit) {
        val target = presetUrl.ifBlank { vm.state.value.session.url }
        CollectUrl.normalize(target)?.let { webView.loadUrl(it) }
    }

    DisposableEffect(webView) {
        onDispose {
            // 先摘掉 client 再 destroy：直接销毁仍挂在窗口上的 WebView
            // 在部分机型上会炸在 native 层。
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            webView.webChromeClient = null
            webView.destroy()
        }
    }

    // 网页自己的历史优先消费；回到底了才交给路由栈。
    BackHandler(enabled = session.canGoBack) { webView.goBack() }

    Scaffold(
        topBar = {
            // 顶栏**只放信息，不放控制**：标题 + 地址。
            // 控制按钮全部在底部（见 bottomBar），单手更好够。
            TopAppBar(
                title = {
                    // 有标题时两行：标题在上、地址在下。只有地址时单行。
                    // 用户靠标题认页面，靠地址确认自己在哪 —— 两个都需要。
                    //
                    // 整块可点：点开就是地址输入框（浏览器的「点地址栏」习惯）。
                    Column(
                        modifier = Modifier.clickable(enabled = !session.isBlank) {
                            editingUrl = true
                        },
                    ) {
                        Text(
                            text = session.title.ifBlank {
                                CollectUrl.displayable(session.url).ifBlank { "采集" }
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        if (session.title.isNotBlank()) {
                            Text(
                                text = CollectUrl.displayable(session.url),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            // 自下而上：全局导航（库/采集/本地/Danbooru/存储）+ 本页工具条。
            //
            // 工具条与「导入」提示合并成**一行**：分开两行的话底部会吃掉近 150dp，
            // 而这一屏的主体是网页内容，不该被控件挤占。
            Column {
                // 还没有页面时不显示工具条：后退和刷新都是灰的，
                // 白占一行高度，而这时的唯一动作在起始页的输入框里。
                if (!session.isBlank) {
                    PageToolbar(
                        canGoBack = session.canGoBack,
                        canGoForward = session.canGoForward,
                        canReload = true,
                        offer = state.offer,
                        onBack = { webView.goBack() },
                        onForward = { webView.goForward() },
                        onReload = { webView.reload() },
                        onOpenInBrowser = { openInBrowser(context, session.url) },
                        onOpenImport = onOpenImport,
                    )
                }
                bottomBar()
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
        ) {
            AndroidView(
                factory = { webView },
                modifier = Modifier.fillMaxSize(),
            )

            // 加载进度条：只在加载中显示，不占位。
            if (session.loading && !session.isBlank) {
                LinearProgressIndicator(
                    progress = { session.progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 起始页：没打开过页面，或用户点了地址栏要换网址。
            if (session.isBlank || editingUrl) {
                StartPage(
                    initial = if (session.isBlank) "" else session.url,
                    onOpen = { input ->
                        CollectUrl.normalize(input)?.let { url ->
                            editingUrl = false
                            webView.loadUrl(url)
                        }
                    },
                    // 已经在页面上时才给「取消」；起始页本来就无处可取消。
                    onCancel = if (session.isBlank) null else ({ editingUrl = false }),
                )
            }

            session.error?.let { message ->
                ErrorPane(
                    message = message,
                    onRetry = {
                        vm.clearError()
                        webView.reload()
                    },
                )
            }
        }
    }
}

/**
 * 本页工具条：后退 / 前进 / 刷新 / 用浏览器打开 / 导入。
 *
 * ## 为什么操作全部靠右
 *
 * 右手单手握大屏时，拇指的舒适区是**右下角**；把按钮放左边等于让人横着伸手。
 * 左边只留「这一页能做什么」的说明文字，它不需要点。
 *
 * ## 为什么和「导入」提示挤在同一行
 *
 * 底部已经有一个全局导航（约 80dp）。工具条再单独占一行，加到一起
 * 会吃掉近 150dp 的阅读高度 —— 而这一屏的主体是网页内容。
 *
 * ## 为什么这里没有「回库」
 *
 * 那个职责现在归全局导航的第一个标签，这里只留**页面级**动作。
 */
@Composable
private fun PageToolbar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    canReload: Boolean,
    offer: CollectOffer,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onOpenImport: (String) -> Unit,
) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左边只放说明，且可以被挤扁 —— 按钮才是要点的东西。
            when (offer) {
                is CollectOffer.None -> Spacer(Modifier.weight(1f))

                is CollectOffer.Importable -> {
                    Text(
                        text = offer.summary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                }

                is CollectOffer.NoticeOnly -> {
                    // 认得出但导不了：只说原因，不给按钮（同 LinkAnalyzer 的立场）。
                    Text(
                        text = offer.reason,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                }
            }

            IconButton(onClick = onBack, enabled = canGoBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "后退")
            }
            IconButton(onClick = onForward, enabled = canGoForward) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "前进")
            }
            IconButton(onClick = onReload, enabled = canReload) {
                Icon(Icons.Default.Refresh, contentDescription = "刷新")
            }
            IconButton(onClick = onOpenInBrowser, enabled = canReload) {
                Icon(Icons.Default.OpenInBrowser, contentDescription = "用浏览器打开")
            }

            // 目前只有 danbooru 会走到这里（LinkAnalyzer 的唯一 Supported）。
            if (offer is CollectOffer.Importable) {
                Button(onClick = { onOpenImport(offer.url) }) { Text("导入") }
            }
        }
    }
}

/** 把当前页交给系统浏览器 —— WebView 里有些页面（视频、登录）体验不如原生浏览器。 */
private fun openInBrowser(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

/**
 * 起始页：像一个浏览器的「新标签页」。
 *
 * ## 为什么不是一个空输入框
 *
 * 第一次打开时只有一个空框，人看不出这是干什么的、能往里粘什么。
 * 现在给：图标 + 一句话说明 + 圆角地址栏 + 「粘贴 / 前往」+ 一个常用站点入口 ——
 * 第一眼就知道「这里能打开网址」。
 *
 * ## 为什么保留 [onCancel]
 *
 * 它同时充当「换网址」的编辑框（点顶栏地址进来），那种情况下要能退回去。
 */
@Composable
private fun StartPage(
    initial: String = "",
    onOpen: (String) -> Unit,
    onCancel: (() -> Unit)? = null,
) {
    var input by remember(initial) { mutableStateOf(initial) }
    val context = LocalContext.current

    fun submit() {
        if (CollectUrl.normalize(input) != null) onOpen(input)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Default.TravelExplore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp),
            )
            Text("采集", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "在应用内浏览；看到想留的，点「导入」存进库。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                placeholder = { Text("输入网址，或粘贴链接") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (input.isNotEmpty()) {
                        IconButton(onClick = { input = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "清空")
                        }
                    }
                },
                shape = RoundedCornerShape(28.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        clipboardText(context)?.let { text ->
                            // 分享/复制的文本常带说明，先试着把里面的链接挖出来
                            input = CollectUrl.extractUrl(text) ?: text.trim()
                        }
                    },
                ) {
                    Text("粘贴")
                }

                if (onCancel != null) {
                    TextButton(onClick = onCancel) { Text("取消") }
                }
                Button(
                    onClick = { submit() },
                    enabled = CollectUrl.normalize(input) != null,
                ) {
                    Text("前往")
                }
            }

            // 常用入口只在「新标签页」形态给；从页面里点地址栏进来时不打扰编辑。
            if (onCancel == null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    AssistChip(
                        onClick = { onOpen("https://danbooru.donmai.us") },
                        label = { Text("Danbooru") },
                    )
                }
            }
        }
    }
}

/**
 * 读剪贴板原文；读不到返回 null。
 *
 * Android 10+ 只允许**有焦点**的应用读剪贴板 —— 这一屏在前台，所以能读。
 * 读失败（权限/空剪贴板）不该崩，返回 null 由调用方决定怎么办。
 */
private fun clipboardText(context: Context): String? =
    runCatching {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.text
            ?.toString()
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

/** 主框架加载失败。 */
@Composable
private fun ErrorPane(message: String, onRetry: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onRetry) { Text("重试") }
        }
    }
}
