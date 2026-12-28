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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.universalprogressions.nexus.gallerydl.TreeScope

/**
 * 采集入口。
 *
 * ## 它不是浏览器
 *
 * 目标是「逛着逛着把东西收进库」，不是「替代 Chrome」。
 *
 * 它有**站点导航**（见 [CollectSites]）：一个固定的已知站点列表，
 * 主页上平铺、页面里用浮层切换。但那不是书签系统 ——
 * 不能收藏当前页、不能编辑、不排序、不同步，所以也不需要任何存储。
 *
 * **仍然故意没有**：书签管理、历史记录、多标签、下载管理器、地址补全。
 * 每加一样都会让维护成本上一个台阶，而用户在这个场景里并不期待它们。
 *
 * > 想加「收藏这一页」时先停一下：那一步之后就变成书签系统了，
 * > 需要存储、编辑 UI 和丢失策略，是另一个决定，不是这个页面顺手能加的东西。
 *
 * ## 分层的边界
 *
 * - 这个文件是**唯一**碰 `WebView` 的地方；
 * - 状态迁移在 [CollectViewModel]；
 * - 「这页能做什么」在 [CollectDecision]（纯函数，有单测）；
 * - 「从哪儿进」在 [CollectSites]（常量表，有单测钉住和识别器一致）。
 *
 * 换引擎（比如以后上 GeckoView）时，只有本文件要重写。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectScreen(
    presetUrl: String = "",
    /** 把整页交给已有的导入流程（当前只有 danbooru 会触发），带上用户选的范围。 */
    onOpenImport: (String, TreeScope) -> Unit,
    /** 画集 / 搜索页的「导入整个集合」：跳到下载页并自动预览数量。 */
    onOpenCollectionImport: (String) -> Unit = {},
    /** nhentai gallery 的「下载」：跳到 nhentai 直下载页并预填链接。 */
    onOpenDirectDownload: (String) -> Unit = {},
    /** 队列里还没跑完的条数（排队中 + 正在跑）。只用来提示，不拦操作。 */
    queuedCount: Int = 0,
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

    // 「切换站点」浮层。状态放这里而不是 VM：它是纯 UI 的开关，
    // 离开这一屏就该消失，不该跟着 ViewModel 活下去。
    var showSites by remember { mutableStateOf(false) }

    val context = LocalContext.current

    // WebView **跨组合存活**：切标签、换路由都不销毁，回来还是原来那一页。
    //
    // 设置项在 `CollectWebViewModel` 里（它活在 Activity 的 ViewModelStore 上）；
    // 这里每次进组合只重挂 client —— client 闭包了 `vm`，不能跟着 WebView 一起长寿。
    val webVm: CollectWebViewModel = viewModel {
        CollectWebViewModel(context.applicationContext)
    }
    val webView = webVm.webView

    val webClient = remember(vm) {
        object : WebViewClient() {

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
    }

    val chromeClient = remember(vm) {
        object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                vm.onProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                vm.onTitle(title)
            }
        }
    }

    DisposableEffect(webView, webClient, chromeClient) {
        webView.webViewClient = webClient
        webView.webChromeClient = chromeClient
        onDispose {
            // **不销毁**。寿命交给 CollectWebViewModel：
            // 只有 Activity 真的结束才走它的 onCleared。
            // 这里只摘掉 client，避免它继续引用已经离开的 vm。
            webView.webChromeClient = null
        }
    }

    // 只有「带新链接进来」或「还没加载过」时才 loadUrl。
    //
    // 已经加载过就别再调 —— 那会把前进后退历史和滚动位置全清掉，
    // 用户的感受就是"切个标签回来页面重开了一遍"。
    LaunchedEffect(presetUrl) {
        val target = CollectUrl.normalize(presetUrl)
            ?: CollectUrl.normalize(vm.state.value.session.url)
        if (target != null && webView.url != target) {
            webView.loadUrl(target)
        }
    }

    // 网页自己的历史优先消费；回到底了才交给路由栈。
    //
    // 浮层开着时显式让路：两个 BackHandler 同时 enabled 时谁先响应取决于
    // 组合顺序，靠顺序保证行为太脆。这里用「同一时刻只有一个 enabled」。
    BackHandler(enabled = session.canGoBack && !showSites) { webView.goBack() }
    BackHandler(enabled = showSites) { showSites = false }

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
                        queuedCount = queuedCount,
                        onOpenSites = { showSites = true },
                        onBack = { webView.goBack() },
                        onForward = { webView.goForward() },
                        onReload = { webView.reload() },
                        onOpenInBrowser = { openInBrowser(context, session.url) },
  onOpenImport = onOpenImport,
  onOpenCollectionImport = onOpenCollectionImport,
  onOpenDirectDownload = onOpenDirectDownload,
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

            // 站点浮层盖在最上面：网页还在下面活着，切换回来不用重载。
            if (showSites) {
                SitesOverlay(
                    onDismiss = { showSites = false },
                    onPick = { site ->
                        showSites = false
                        editingUrl = false
                        webView.loadUrl(site.homeUrl)
                    },
                    onEnterUrl = {
                        showSites = false
                        editingUrl = true
                    },
                )
            }
        }
    }
}

/**
 * 本页工具条：说明文字（左）+ 后退 / 前进 / 刷新 / 用浏览器打开 / 切换站点 / 导入（右）。
 *
 * ## 为什么所有可点的东西都在右边
 *
 * 右手单手握大屏时，拇指的舒适区是**右下角**；放在左边等于让人横着伸手。
 *
 * 曾经把「切换站点」放在最左，理由是它属于「离开这一页」、和页面内操作不是一类 ——
 * 真机用下来的结论是：**语义上的分组打不过物理上的够不着**。分组再清晰，
 * 每次都要横着伸手就是不好用。所以现在左边只放**不需要点**的说明文字。
 *
 * ## 为什么不再显示「Danbooru 帖子 …」
 *
 * 页面标题和地址顶栏已经有了，这里重复一遍只会被挤成「Danbooru 帖子 1...」。
 * **唯一保留的**是「认得出但导不了」的说明 —— 那种情况下不给导入按钮，
 * 必须让人知道为什么。它和导入按钮互斥，所以宽度够用。
 *
 * ## 为什么和「导入」挤在同一行
 *
 * 底部已经有一个全局导航（约 80dp）。工具条再单独占一行，加到一起
 * 会吃掉近 150dp 的阅读高度 —— 而这一屏的主体是网页内容。
 */
@Composable
private fun PageToolbar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    canReload: Boolean,
    offer: CollectOffer,
    queuedCount: Int,
    onOpenSites: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onOpenInBrowser: () -> Unit,
  onOpenImport: (String, TreeScope) -> Unit,
  onOpenCollectionImport: (String) -> Unit,
  onOpenDirectDownload: (String) -> Unit,
) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (offer) {
                is CollectOffer.NoticeOnly -> Text(
                    text = offer.reason,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 4.dp),
                )

                is CollectOffer.CollectionImportable -> Text(
                    text = offer.summary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 4.dp),
                )

                is CollectOffer.DirectDownload -> Text(
                    text = offer.summary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 4.dp),
                )

                else -> Spacer(Modifier.weight(1f))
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
            IconButton(onClick = onOpenSites) {
                Icon(Icons.Default.GridView, contentDescription = "切换站点")
            }

            // Danbooru 用整帖/整树导入菜单；nhentai 走自己的直下载入口。
            when (offer) {
                is CollectOffer.Importable -> ImportButton(
                    queuedCount = queuedCount,
                    onPick = { scope -> onOpenImport(offer.url, scope) },
                )

                is CollectOffer.CollectionImportable -> TextButton(
                    onClick = { onOpenCollectionImport(offer.url) },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(offer.actionLabel)
                }

                is CollectOffer.DirectDownload -> TextButton(
                    onClick = { onOpenDirectDownload(offer.url) },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) { Text("下载") }

                else -> Unit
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
 * 「导入」按钮：点开**向上展开**一个菜单，先选范围；选完在后台开始，**不跳页**。
 *
 * ## 为什么不跳去导入页
 *
 * 用户在这里已经决定了要什么，再多一跳一选纯属浪费。而且从「我看到了 → 我要这张」
 * 到「开始下载」之间每多一步，中途放弃的概率就高一分。
 *
 * 跑起来之后按钮变成进度（`3/17`），不再可点 —— 同一时间只允许一个任务，
 * 菜单还挂着只会让人以为能开第二个。
 *
 * 菜单本身**向上展开**：按钮在屏幕底部，`DropdownMenu` 下方没有空间时会自动翻上去。
 */
@Composable
private fun ImportButton(
    queuedCount: Int,
    onPick: (TreeScope) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        // **永远可点**。队列在后台串行跑，用户不需要等上一条下载完。
        Button(onClick = { expanded = true }) {
            Text(if (queuedCount > 0) "导入 · $queuedCount" else "导入")
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("只导入这一张")
                            Text(
                                text = "只下载当前帖子",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onPick(TreeScope.Single)
                    },
                )
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("导入整棵树")
                            Text(
                                text = "含父帖、子帖、同系列；节点多时会先确认",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onPick(TreeScope.WholeTree)
                    },
                )
        }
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

            // 站点入口只在「新标签页」形态给；从页面里点地址栏进来时不打扰编辑。
            if (onCancel == null) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "站点",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SiteGrid(onPick = { onOpen(it.homeUrl) })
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

/**
 * 站点网格：主页和浮层共用同一份。
 *
 * 两列。站点现在还少，一行两个看起来像「入口」；将来多了也只是多几行，
 * 不用改布局。`chunked(2)` 让最后一行只剩一个时也保持等宽（补一个 Spacer）。
 */
@Composable
private fun SiteGrid(onPick: (CollectSite) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CollectSites.all.chunked(2).forEach { rowSites ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                rowSites.forEach { site ->
                    SiteCard(
                        site = site,
                        onClick = { onPick(site) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (rowSites.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SiteCard(site: CollectSite, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedCard(onClick = onClick, modifier = modifier) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = site.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = site.host,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                // 能力差要写在脸上：同一个小卡片里既有「能导」也有「只能看」。
                text = if (site.importable) "可采集" else "仅浏览",
                style = MaterialTheme.typography.labelSmall,
                color = if (site.importable) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/**
 * 「切换站点」浮层。
 *
 * 半透明遮罩 + 居中卡片，和库页的搜索浮层是同一套视觉语言。
 * 遮罩可点（关闭），卡片吃掉点击 —— 否则点卡片会冒泡到遮罩上直接关掉。
 */
@Composable
private fun SitesOverlay(
    onDismiss: () -> Unit,
    onPick: (CollectSite) -> Unit,
    onEnterUrl: () -> Unit,
) {
    val noRipple = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(interactionSource = noRipple, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .padding(24.dp)
                .fillMaxWidth()
                .clickable(interactionSource = noRipple, indication = null) {
                    // 吃掉点击，别让它冒泡到遮罩上。
                },
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "切换站点",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                }

                SiteGrid(onPick = onPick)

                // 没有第二个地址栏：点这里关掉浮层、回到顶栏那条编辑框，
                // 免得两个输入框互相打架。
                TextButton(onClick = onEnterUrl) { Text("输入其他网址 ›") }
            }
        }
    }
}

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
