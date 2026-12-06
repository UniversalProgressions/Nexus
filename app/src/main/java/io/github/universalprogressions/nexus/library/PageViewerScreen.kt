package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import android.net.Uri
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import kotlinx.coroutines.delay
import kotlin.math.abs
import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.universalprogressions.nexus.database.WorkMember
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image

/**
 * 大图查看器。
 *
 * ## 为什么不用缩略图
 *
 * 这里是**看漫画**的地方，用缩略图放大后会糊。所以走全尺寸解码，
 * 但只解**当前页 ± 1** —— 不解整本，否则内存爆。
 *
 * ## 交互
 *
 * - **单击左/右边缘翻页**，单击中间切换沉浸模式（隐藏工具栏）；
 * - 左右滑翻页（`HorizontalPager`）；
 * - 双击缩放（1x ↔ 2.5x），双指缩放。
 *
 * ### 翻页区域的划分
 *
 * 按**宽度三等分**：
 *
 * ```
 * ┌─────────┬─────────┬─────────┐
 * │ 上一页 │ 工具栏 │ 下一页 │
 * └─────────┴─────────┴─────────┘
 * ```
 *
 * 左到右，不做 RTL —— 漫画本身的阅读方向由图片内容决定，
 * 而翻页方向用“从左到右”最符合通用直觉。
 *
 * ### 缩放时不翻页
 *
 * 放大后单击**不**触发翻页 —— 那时用户多半是想平移看图，
 * 手一抖翻页了会很恼人。只在 1x 时启用边缘翻页。
 */
@Composable
fun PageViewerScreen(
    /** 每一页的文件路径；null 表示文件不可用。 */
    paths: List<String?>,
    /** 与 [paths] 一一对应的 assetId —— 删「本页」时按它定位。 */
    pageAssetIds: List<Id> = emptyList(),
    initialIndex: Int,
    onBack: () -> Unit,
    /**
     * 翻到末页继续向后 → 跳到库里的下一个 work。null 表示已经是最后一个。
     *
     * 顺序是**库列表顺序**（用户在屏幕上看到的那个），
     * 到边界**停住不循环**（循环会让人永远出不去）。
     */
    onNextWork: (() -> Unit)? = null,
    /** 在第 1 页继续向前 → 跳到上一个 work。null 表示已经是第一个。 */
    onPreviousWork: (() -> Unit)? = null,
    /**
     * 当前 work 在库里的位置（第几个 / 共几个），显示在工具栏上。
     *
     * 有了它，用户能看出「翻到头了是因为到头了」而不是没反应。
     */
    workPosition: Pair<Int, Int>? = null,
    /**
     * 当前 work 的元数据，供底部菜单里的「元数据」按钮展示。
     *
     * null 表示还在加载 —— 浮层里会显示「还在加载…」，而不是空白。
     */
    metadata: WorkMetadataUi? = null,
    /** 删掉某一页（广告页、多余封面）。null 表示不支持。 */
    onDeletePage: ((Id) -> Unit)? = null,
) {
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, (paths.size - 1).coerceAtLeast(0)),
    ) { paths.size }

    var immersive by remember { mutableStateOf(false) }

    // 元数据浮层。入口在「点中间唤出的底部菜单」里；
    // 沉浸模式下工具栏整体隐藏，所以那时候也进不来 —— 符合预期。
    var showMetadata by remember { mutableStateOf(false) }

    // 待确认删除的那一页（assetId）。非 null 时弹确认框。
    var pendingDelete by remember { mutableStateOf<Id?>(null) }

    // 正在播放的视频路径。非 null 时最上层是播放层。
    var playingPath by remember { mutableStateOf<String?>(null) }

    // 用协程翻页：`animateScrollToPage` 是 suspend 的，而 onTap 不是。
    val scope = rememberCoroutineScope()

    /**
     * 加载完成后跳到 `initialIndex` 指定的页。
     *
     * ## 为什么不能只靠 `rememberPagerState(initialPage = ...)`
     *
     * `initialPage` **只在第一次组合时生效**。而进入查看器时
     * `detail` 通常还没加载完，`paths` 是空的：
     *
     * ```
     * 1. 首次组合：paths = [] → initialPage = 0.coerceIn(0, 0) = 0
     * 2. detail 加载完，paths = [60 项]
     * 3. pagerState 已经记住 0，不会重新读 initialPage
     * ```
     *
     * 结果就是「不管点第几页都打开第 1 页」。
     * 所以在页列表真正就绪后显式跳一次。
     */
    LaunchedEffect(initialIndex, paths.size) {
        val target = initialPageFor(initialIndex, paths.size) ?: return@LaunchedEffect
        if (pagerState.currentPage != target) {
            // 不用 animateScrollToPage：
            // 首帧就位不要动画，否则会看到从第 1 页滑过去的错觉。
            pagerState.scrollToPage(target)
        }
    }

    /**
     * 翻页。到边界时**跳到相邻的 work**（而不是停住不动）。
     *
     * 边界**不循环**：到头了就什么都不做，而不是绕回另一端。
     *
     * ## 空列表的陷阱
     *
     * `paths` 为空时（detail 还没加载完），`page >= paths.size` 恒为 true
     * （`0 >= 0`），于是**任何翻页动作都会跳到下一个 work**。
     * 用户刚进来时手一抖就跳到别的作品了。
     *
     * 所以在源头直接返回：没有页就没有「翻页」这回事。
     * 这比靠调用方传 null 回调更可靠 —— 那需要调用方每次都记得判。
     */
    fun goTo(page: Int) {
        if (paths.isEmpty()) return

        when {
            page < 0 -> onPreviousWork?.invoke()
            page >= paths.size -> onNextWork?.invoke()
            page == pagerState.currentPage -> Unit
            else -> scope.launch { pagerState.animateScrollToPage(page) }
        }
    }

    // ── 越界滑动跳转到相邻 work ──────────────────────────────────
    //
    // 痛点：`HorizontalPager` 到末页就滞不动了，滑动因此到不了下一个 work，
    // 只能靠不停地点击边缘 —— 效率很低。
    //
    // 这里在 pager 外层挂一个 `nestedScroll` 拦截：
    // 当 pager 已到边界、用户还在往同一方向滑时，累积位移超过阈值就触发跳转。
    //
    // 三个细节：
    // 1. **方向必须对应边界**：末页只能往左滑（负位移），首页只能往右滑。
    //    否则在末页往右滑（回看前面的页）会被误判成“去上一个 work”。
    // 2. **阈值不能太小**：否则轻扫一下就跳走，用户没法“停在末页看看”。
    // 3. **惯性不算**：只认 `UserInput`，否则到末页后的回弹会把我们带过去。
    val density = LocalDensity.current
    val jumpThresholdPx = remember(density) { with(density) { JUMP_THRESHOLD_DP.dp.toPx() } }

    var overscroll by remember(paths.size) { mutableFloatStateOf(0f) }
    var jumped by remember(paths.size) { mutableStateOf(false) }

    val boundaryScroll = remember(pagerState, paths.size, onNextWork, onPreviousWork, jumpThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (paths.isEmpty()) return Offset.Zero

                val atFirst = pagerState.currentPage == 0
                val atLast = pagerState.currentPage == paths.size - 1
                val goingBackwards = available.x > 0f

                val target = when {
                    atFirst && goingBackwards && onPreviousWork != null -> onPreviousWork
                    atLast && !goingBackwards && onNextWork != null -> onNextWork
                    else -> null
                }

                if (target == null) {
                    overscroll = 0f
                    return Offset.Zero
                }

                overscroll += available.x
                if (!jumped && kotlin.math.abs(overscroll) >= jumpThresholdPx) {
                    jumped = true
                    target.invoke()
                }
                // 不消费：让 pager 自己处理（它会停在边界）
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                // 手指抬起：重置累积，下一次滑动重新计
                overscroll = 0f
                jumped = false
                return Velocity.Zero
            }
        }
    }

    // ── 换 work 的入场动效 ──────────────────────────────────────
    //
    // 切换相邻 work 走的是 `replaceTop`（换路由），内容被**瞬间替换**：
    // 图片一点位移都没有，用户不知道刚才那一下到底翻过去了没有。
    //
    // 这里在新 work 出现时给一个短促的横向滑入，方向按库里的顺序判断
    // （`workPosition` 的第一位就是当前 work 在筛选列表里的下标）。
    val slide = remember { Animatable(0f) }
    val screenWidthPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx()
    }
    var previousWorkIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(workPosition?.first, paths) {
        val current = workPosition?.first
        val previous = previousWorkIndex
        if (current != null && previous != null && current != previous) {
            val forward = current > previous
            slide.snapTo(if (forward) screenWidthPx else -screenWidthPx)
            slide.animateTo(0f, animationSpec = tween(durationMillis = 220))
        }
        previousWorkIndex = current
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .graphicsLayer { translationX = slide.value }
            .nestedScroll(boundaryScroll),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            ZoomablePage(
                path = paths.getOrNull(page),
                pageNumber = page + 1,
                isVideo = VideoFrames.isVideoPath(paths.getOrNull(page)),
                isCurrent = pagerState.currentPage == page,
                onPlay = { playingPath = it },
                onTap = { fraction, zoomed ->
                    when {
                        // 放大时单击一律只切工具栏，不翻页（见类注释）
                        zoomed -> immersive = !immersive
                        fraction < TAP_PREVIOUS_ZONE -> goTo(page - 1)
                        fraction > TAP_NEXT_ZONE -> goTo(page + 1)
                        else -> immersive = !immersive
                    }
                },
                prefetchPaths = listOfNotNull(
                    paths.getOrNull(page - 1),
                    paths.getOrNull(page + 1),
                ),
            )
        }

        // 工具栏：沉浸时隐藏
        if (!immersive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp),
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.TopStart),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = Color.White,
                    )
                }

                Text(
                    text = buildString {
                        append("${pagerState.currentPage + 1} / ${paths.size}")
                        // 附加作品位置，让用户知道「翻到头」是到头了而不是没反应
                        workPosition?.let { (index, total) ->
                            append("　·　")
                            append("$index / $total")
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                )

                // 底部菜单：点屏幕中间唤出。
                //
                // 现在只有「元数据」一项，但整排位置留给页面级动作 ——
                // 以后加收藏、分享都往这里放，不用再动布局。
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = metadata?.title.orEmpty(),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                    )

                    // 删本页。只有多页作品才给 —— 单页删了就空了，
                    // 那种情况应该去库里删整个作品（那里能看到"会删什么"）。
                    val currentAssetId = pageAssetIds.getOrNull(pagerState.currentPage)
                    if (onDeletePage != null && paths.size > 1 && currentAssetId != null) {
                        TextButton(onClick = { pendingDelete = currentAssetId }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                text = "删除本页",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }

                    TextButton(onClick = { showMetadata = true }) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = Color.White,
                        )
                        Text(
                            text = "元数据",
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        }

        // 文件缺失时给个明确提示，而不是一片黑
        if (paths.getOrNull(pagerState.currentPage) == null) {
            Text(
                text = "这一页的文件不在了",
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        // 元数据浮层盖在最上面：图片、工具栏都还在下面。
        if (showMetadata) {
            WorkMetadataSheet(
                metadata = metadata,
                onDismiss = { showMetadata = false },
            )
        }

        // 播放层：用户点了抽帧才进到这里，关掉回到静态帧。
        playingPath?.let { videoPath ->
            VideoPlayerOverlay(path = videoPath, onClose = { playingPath = null })
        }

        // 删「本页」的确认。和删整个作品的规矩一致：先说清后果，再动手。
        pendingDelete?.let { assetId ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                title = { Text("删除这一页？") },
                text = { Text("文件会从磁盘上删掉，无法恢复。想删整个作品请回库里操作。") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingDelete = null
                            onDeletePage?.invoke(assetId)
                        },
                    ) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }) { Text("取消") }
                },
            )
        }
    }
}

/**
 * 单击分区的边界（屏幕宽度的比例）。
 *
 * 左右各 1/3 用于翻页，中间 1/3 切换工具栏。
 * 中间区域留得够宽，因为「切工具栏」是高频操作，
 * 而翻页本身也可以用滑动完成。
 */
private const val TAP_PREVIOUS_ZONE = 1f / 3f
private const val TAP_NEXT_ZONE = 2f / 3f

/**
 * 单页：解码 + 缩放。
 *
 * 缩放用 `graphicsLayer`，不重新解码 —— 放大后模糊是物理限制，
 * 重新解码原图反而会 OOM。
 */
@Composable
private fun ZoomablePage(
    path: String?,
    pageNumber: Int,
    /** 这一页是不是视频。视频在页内直接循环播放，点击进播放层。 */
    isVideo: Boolean,
    /** 是否当前页。相邻页只预解码不播放。 */
    isCurrent: Boolean,
    /** 用户点了视频的播放按钮。 */
    onPlay: (String) -> Unit,
    /**
     * 单击回调。
     *
     * @param xFraction 点击位置在屏幕宽度上的比例（0f = 最左，1f = 最右）。
     *   调用方靠它判断“左上 1/3”与“右上 1/3”。
     * @param zoomed 当前是否处于放大状态。放大时不该翻页。
     */
    onTap: (xFraction: Float, zoomed: Boolean) -> Unit,
    prefetchPaths: List<String>,
) {
    var bitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(path) { mutableStateOf(false) }

    /**
     * 缩放与平移**合成一块状态**。
     *
     * 以前是三个独立的 `mutableFloatStateOf`，一次手势回调要写三次，
     * 且 `pointerInput` 的 key 是派生出来的布尔值 —— 缩放一变就重建检测器。
     * 放大后拖动卡顿就是这么来的。
     *
     * 合成一块后，一帧只失效一次；而 `graphicsLayer` 的属性在**绘制阶段**应用，
     * 不会因为状态变化触发重组与重新布局。
     */
    var transform by remember(path) { mutableStateOf(Transform()) }
    // 视频页自己的缩放/平移（图片页用上面那套 transform）。
    var videoScale by remember(path) { mutableFloatStateOf(1f) }
    var videoPan by remember(path) { mutableStateOf(Offset.Zero) }

    // 当前页全解
    LaunchedEffect(path) {
        if (path == null) {
            failed = true
            return@LaunchedEffect
        }
        bitmap = withContext(Dispatchers.IO) {
            // 视频解不出静帧（BitmapFactory 对 mp4 只会返回 null），
            // 走 MediaMetadataRetriever 抽第一帧当画面。
            if (isVideo) VideoFrames.firstFrame(File(path), VIDEO_FRAME_MAX) else decodeFull(path)
        }
        failed = bitmap == null
    }

    // 相邻页预解码到缩略图缓存，翻页时不会一片空白
    LaunchedEffect(prefetchPaths) {
        withContext(Dispatchers.IO) {
            prefetchPaths.forEach { p -> runCatching { decodeFull(p) } }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val bmp = bitmap
        when {
            /**
             * 视频页：**直接循环播放**。
             *
             * 纯静态帧太单调 —— 用户翻到这里就是想看动的东西。
             * 相邻页也会被 pager 组合出来，所以只在 [isCurrent] 时播放，
             * 否则两边会同时出声。
             *
             * 点一下进播放层（有控制条、可拖进度）。
             */
            isVideo && path != null -> {
                val playerContext = LocalContext.current
                val inlinePlayer = remember(path) {
                    ExoPlayer.Builder(playerContext).build().apply {
                        setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
                        repeatMode = Player.REPEAT_MODE_ONE
                        prepare()
                    }
                }

                LaunchedEffect(inlinePlayer, isCurrent) {
                    inlinePlayer.playWhenReady = isCurrent
                }

                DisposableEffect(inlinePlayer) {
                    onDispose { inlinePlayer.release() }
                }

                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = videoScale
                            scaleY = videoScale
                            translationX = videoPan.x
                            translationY = videoPan.y
                        },
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = inlinePlayer
                            useController = false
                        }
                    },
                )

                // 视频页的手势：**一个处理器**处理缩放、平移和单击。
                //
                // 为什么不能拆成两层：上面再盖一个 `detectTapGestures` 的点击层，
                // 它会先消费 down，下面的缩放手势永远收不到 ——
                // 真机上表现就是「视频页双指缩放完全没反应」。
                //
                // 单指**不消费**（除非已放大），左右滑动仍然交给 pager 翻页。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(path) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var lastCentroid: Offset? = null
                                var lastDistance = 0f
                                var lastPointerCount = 0
                                var moved = false
                                var zoomed = false

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break

                                    if (pressed.size != lastPointerCount) {
                                        lastPointerCount = pressed.size
                                        lastCentroid = null
                                        lastDistance = 0f
                                        pressed.forEach { it.consume() }
                                        continue
                                    }

                                    if (pressed.size >= 2) {
                                        zoomed = true
                                        val centroid = pressed.fold(Offset.Zero) { acc, c ->
                                            acc + c.position
                                        } / pressed.size.toFloat()
                                        val distance =
                                            (pressed[0].position - pressed[1].position).getDistance()

                                        if (lastDistance > 0f) {
                                            videoScale = (videoScale * (distance / lastDistance))
                                                .coerceIn(1f, 4f)
                                        }
                                        lastCentroid?.let { previous ->
                                            videoPan = clampPan(
                                                videoPan + (centroid - previous),
                                                videoScale,
                                                size,
                                            )
                                        }
                                        lastCentroid = centroid
                                        lastDistance = distance
                                        if (videoScale <= 1f) videoPan = Offset.Zero
                                        pressed.forEach { it.consume() }
                                    } else {
                                        val change = pressed.first()
                                        if ((change.position - down.position)
                                                .getDistance() > viewConfiguration.touchSlop
                                        ) {
                                            moved = true
                                        }
                                        if (videoScale > 1f) {
                                            // 放大后单指平移
                                            lastCentroid?.let { previous ->
                                                videoPan = clampPan(
                                                    videoPan + (change.position - previous),
                                                    videoScale,
                                                    size,
                                                )
                                            }
                                            lastCentroid = change.position
                                            change.consume()
                                        }
                                    }
                                }

                                // 没有移动、也没缩放 → 当成单击
                                if (!zoomed && !moved) {
                                    val fraction = if (size.width > 0) {
                                        (down.position.x / size.width).coerceIn(0f, 1f)
                                    } else {
                                        0.5f
                                    }
                                    when {
                                        fraction < TAP_PREVIOUS_ZONE ||
                                            fraction > TAP_NEXT_ZONE -> onTap(fraction, false)
                                        path != null -> onPlay(path)
                                    }
                                }
                            }
                        },
                )

                // 放大后给一个复位入口：靠手势缩回去很难精确。
                if (videoScale > 1f) {
                    TextButton(
                        onClick = {
                            videoScale = 1f
                            videoPan = Offset.Zero
                        },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                    ) {
                        Text("复位")
                    }
                }
            }
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "第 $pageNumber 页",
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { offset ->
                                // size.width 是**这个 composable 的宽度**，
                                // 而图片用 ContentScale.Fit 时两侧可能有黑边。
                                // 这里刻意用整个 composable 的宽度：用户点黑边
                                // 也应该算作“点左/右边缘”，那反而是最舒服的命中区。
                                val fraction = if (size.width > 0) {
                                    (offset.x / size.width).coerceIn(0f, 1f)
                                } else {
                                    0.5f
                                }
                                onTap(fraction, transform.scale > 1f)
                            },
                            onDoubleTap = {
                                // 双击在 1x 与 2.5x 之间切换
                                transform = if (transform.scale > 1f) {
                                    Transform()
                                } else {
                                    Transform(scale = DOUBLE_TAP_SCALE)
                                }
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        // ## 为什么手写手势而不用 `detectTransformGestures`
                        //
                        // 两个痛点在真机上都踩到了：
                        //
                        // 1. `detectTransformGestures` 一旦挂上就消费**单指拖动**，
                        //    于是 `HorizontalPager` 永远收不到横向滑动 —— 滑动不能翻页。
                        // 2. 若为了避开 1 而只在已放大时才挂它，又导致
                        //    **1x 时无法双指放大**（检测器根本没挂上）。
                        //
                        // 所以自己看事件流，按手指数量分流：
                        // - **多指** → 缩放 + 平移，消费事件；
                        // - **单指 + 已放大** → 平移，消费事件；
                        // - **单指 + 1x** → **不消费**，让给 pager 翻页。
                        awaitEachGesture {
                            val tracker = ZoomTracker()
                            // 图片在 Fit 之后的**实际显示尺寸**（屏幕像素）。
                            //
                            // 不能直接用 viewport：漫画是竖图，Fit 后上下留白很多，
                            // 用 viewport 高去算 Y 边界会让可拖范围大得离谱 ——
                            // 手感就是「拖了半天才到头」（真机反馈）。
                            val fitted = fitSize(
                                contentWidth = bmp.width,
                                contentHeight = bmp.height,
                                viewportWidth = size.width.toFloat(),
                                viewportHeight = size.height.toFloat(),
                            )

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                val multiTouch = pressed.size > 1
                                // 单指且未放大 → 交给 pager，不消费
                                if (!multiTouch && transform.scale <= 1f) continue

                                val delta = tracker.update(event.changes)
                                if (delta != null) {
                                    transform = transform.apply(
                                        scaleFactor = delta.zoom,
                                        pan = delta.pan,
                                        contentWidth = fitted.width.toInt(),
                                        contentHeight = fitted.height.toInt(),
                                    )
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                    .graphicsLayer(
                        scaleX = transform.scale,
                        scaleY = transform.scale,
                        translationX = transform.offsetX,
                        translationY = transform.offsetY,
                        // 以中心为缩放原点。配合下面的 offset 夹紧，
                        // 放大后图会以中心扩散，而不是跑到某个角上。
                        transformOrigin = TransformOrigin.Center,
                    ),
                contentScale = ContentScale.Fit,
            )

            failed -> Unit // 上层已经显示了「文件不在了」

            else -> CircularProgressIndicator(color = Color.White)
        }
    }
}

/**
 * 全尺寸解码。
 *
 * ## 为什么限制在 2048px
 *
 * 漫画页常见 1280–1800 宽，但也有 3000px 以上的。
 * 超过 2048 时按 2 的幂降采样 —— 在手机屏幕上肉眼几乎看不出差别，
 * 但内存从 36 MB 降到 9 MB。
 */
private fun decodeFull(path: String): Bitmap? {
    val file = File(path)
    if (!file.exists() || !file.canRead()) return null

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0) return null

    val options = BitmapFactory.Options().apply {
        inSampleSize = Thumbnails.sampleSizeFor(bounds.outWidth, bounds.outHeight, MAX_DIMENSION)
        inPreferredConfig = Bitmap.Config.RGB_565
    }

    return runCatching { BitmapFactory.decodeFile(path, options) }.getOrNull()
}

private const val MAX_DIMENSION = 2048

/** 视频抽帧的长边：够铺满 1440p 屏幕，又不至于占太多内存。 */
private const val VIDEO_FRAME_MAX = 1440

/** 双击放大到的倍数。 */
/** 双击放大到的倍数。 */
private const val DOUBLE_TAP_SCALE = 2.5f

/**
 * 算出应该停在哪一页。
 *
 * @return 目标页；页列表还没就绪（或为空）时返回 `null`。
 *
 * ## 为什么单独抽成纯函数
 *
 * 「点第 3 页却打开第 1 页」这个 bug 的根因是
 * `rememberPagerState(initialPage = ...)` **只在首次组合时生效**，
 * 而首次组合时 `paths` 通常还是空的。这个函数把
 * 「什么时候才应该跳」的判定固化下来，可以直接单测。
 */
internal fun initialPageFor(initialIndex: Int, pageCount: Int): Int? {
    if (pageCount <= 0) return null
    return initialIndex.coerceIn(0, pageCount - 1)
}

/**
 * 越界滑动多少距离（dp）才跳到相邻 work。
 *
 * 太小 → 轻扫一下就跳走，用户没法“停在末页看看”；
 * 太大 → 滑半天没反应，感觉像卡住了。
 *
 * 120dp 在 60fps 下约等于一次明确的“甩到底”的滑动。
 */
private const val JUMP_THRESHOLD_DP = 120f

/** 缩放上限。再大就只剩马赛克了，而且平移会很累。 */
private const val MAX_SCALE = 4f

/**
 * 放大后的拖动增益（每 1x 缩放增加多少）。
 *
 * 公式：`gain = 1 + (scale - 1) * DRAG_GAIN_PER_SCALE`
 *
 * | 缩放 | 增益 |
 * |---|---|
 * | 1x | 1.0（完全跟手）|
 * | 2x | 1.4 |
 * | 2.5x | 1.6 |
 * | 4x | 2.2 |
 *
 * 设成 0f 就是“完全跟手”，但那样放大后要划很多下才能看完一页。
 * 4x 时 2.2 倍已经接近“手指划一大半屏幕就到底”，再高会太飘。
 */
private const val DRAG_GAIN_PER_SCALE = 0.4f

/**
 * 单帧平移的上限（屏幕像素）。
 *
 * 正常情况下两帧之间手指不会移动这么多；超过就说明事件被合并了，
 * 或上游给了异常值。限幅防止图「磋」地跳一下。
 *
 * 取值参考：60fps 下快速滑动约 30–50px/帧；取 200 给高速滑动留余量。
 */
private const val MAX_STEP = 200f

/**
 * 模拟 `ContentScale.Fit` 的结果：图片在 viewport 里的**实际显示尺寸**。
 *
 * 这只是两个 float 的乘除，但必须算对：平移的边界靠它，
 * 用 viewport 尺寸代替会让边界的计算错得离谱。
 *
 * @return 图片在屏幕上占据的宽高（保持原宽高比，不超出 viewport）。
 */
private fun fitSize(
    contentWidth: Int,
    contentHeight: Int,
    viewportWidth: Float,
    viewportHeight: Float,
): Size {
    if (contentWidth <= 0 || contentHeight <= 0 || viewportWidth <= 0f || viewportHeight <= 0f) {
        return Size(viewportWidth, viewportHeight)
    }

    // 取两个方向上更受限的那个比例
    val scale = minOf(viewportWidth / contentWidth, viewportHeight / contentHeight)
    return Size(contentWidth * scale, contentHeight * scale)
}

/** 宽高对。 */
private data class Size(val width: Float, val height: Float)

/**
 * 一页的缩放与平移。
 *
 * 三者合成一个不可变值："一次手势回调写一份状态"，
 * 避免多次状态失效带来的重组。见 [ZoomablePage] 里的注释。
 *
 * @param scale 缩放倍数，1f = 原始大小。
 * @param offsetX 水平平移，单位是**屏幕像素**（与 `graphicsLayer.translationX` 一致）。
 * @param offsetY 垂直平移。
 */
private data class Transform(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    /**
     * 应用一次手势增量。
     *
     * @param scaleFactor 本次缩放倍数（1f = 不变）。
     * @param pan 本次拖动位移（**屏幕像素**，直接来自指针差值）。
     * @param contentWidth 图片**实际显示宽度**（`ContentScale.Fit` 之后，含留白前的内容宽）。
     * @param contentHeight 图片实际显示高度。
     *
     * 注意：边界用的是**图片内容尺寸**，不是 viewport 尺寸 ——
     * 漫画是竖图，Fit 之后上下留白很多；用 viewport 高去算 Y 边界会
     * 让可拖范围大得离谱，手感像「拖了半天才到头」。
     */
    fun apply(
        scaleFactor: Float,
        pan: Offset,
        contentWidth: Int = 0,
        contentHeight: Int = 0,
    ): Transform {
        val next = (scale * scaleFactor).coerceIn(1f, MAX_SCALE)
        if (next <= 1f) return Transform()

        // ## 为什么要乘上 DRAG_GAIN
        //
        // `graphicsLayer.translationX` 的单位是**屏幕像素**，与手指位移一比一，
        // 理论上已经是“跟手”。但实际用起来放大后会觉得拖得慢：
        // 放大 3x 时一屏内容只有原来的 1/3，手指划过一个屏幕宽度
        // 才看完 1/3 的内容 —— 心理上就是“慢”。
        //
        // 所以放大后给一点增益：手指划 1px，图多动一点。
        // 增益随 scale 线性增长，在 2x 时约 1.5 倍，4x 时约 2 倍，
        // 再高就控制不住了。
        val gain = 1f + (next - 1f) * DRAG_GAIN_PER_SCALE
        val rawX = offsetX + pan.x * gain
        val rawY = offsetY + pan.y * gain

        if (contentWidth <= 0 || contentHeight <= 0) {
            return copy(scale = next, offsetX = rawX, offsetY = rawY)
        }

        // 放大后，图片在 X 方向超出屏幕的总宽度是 contentWidth * (next - 1)，
        // 以中心为原点则左右各一半 —— 这就是可拖的最大位移。
        val limitX = (contentWidth * (next - 1f) / 2f).coerceAtLeast(0f)
        val limitY = (contentHeight * (next - 1f) / 2f).coerceAtLeast(0f)

        return copy(
            scale = next,
            offsetX = rawX.coerceIn(-limitX, limitX),
            offsetY = rawY.coerceIn(-limitY, limitY),
        )
    }
}

/**
 * 从指针事件算缩放与平移的增量。
 *
 * 这就是 `detectTransformGestures` 内部做的事，自己写一份是因为
 * 需要「按手指数量决定要不要消费」的控制权（见 [ZoomablePage]）。
 *
 * ## 为什么不用「质心差」算平移
 *
 * 最早用 `centroid - previousCentroid`，在**手指数量变化时会跳**：
 * 两指在 (400,800) 与 (800,800) 时质心是 (600,800)；
 * 抬起一根后只剩 (400,800)，质心突然变成 (400,800) ——
 * 跳了 200px，被当成一次拖动，图就「弹」到别的位置了（真机反馈）。
 *
 * 现在改用**逐指位移的平均**（`positionChange()`）：
 * 它算的是「每个手指自己动了多少」，与其它手指是否抬起无关。
 * 检测到手指数量变化的那一帧直接跳过，让下一个事件重建基准。
 */
private class ZoomTracker {

    /** 上一帧的平均张开距离；null 表示需要重建基准。 */
    private var lastDistance: Float? = null

    /** 上一帧的按下手指数。数量一变就不能跨帧算增量。 */
    private var lastPointerCount: Int = 0

    /** 一帧的增量。 */
    data class Delta(val zoom: Float, val pan: Offset)

    fun update(changes: List<PointerInputChange>): Delta? {
        val pressed = changes.filter { it.pressed }
        if (pressed.isEmpty()) {
            reset()
            return null
        }

        // 手指数量变了（按下第二指 / 抬起一指）：
        // 这一帧不产出任何增量，只重建基准。
        // 不这么做就会出现「松手突然弹开」。
        if (pressed.size != lastPointerCount) {
            lastPointerCount = pressed.size
            lastDistance = averageDistance(pressed)
            return null
        }

        val distance = averageDistance(pressed)
        val previousDistance = lastDistance
        lastDistance = distance

        // 平移：每个手指**自己**动了多少，取平均。
        //
        // 用 `position - previousPosition` 而不是质心差 ——
        // 前者不会因为另一个手指抬起而突变。
        val rawPan = pressed.fold(Offset.Zero) { acc, c ->
            acc + (c.position - c.previousPosition)
        } / pressed.size.toFloat()

        // 夹掉异常大的单帧位移。
        //
        // 正常情况下两帧之间手指不会移动超过一个屏幕；但若系统合并了事件
        // （卡顿、切后台）或上游给了异常事件，差值会一下变得很大，
        // 表现为图「磋」地跳一下。这里限幅，宁可丢一点位移也不让它跳。
        val pan = Offset(
            x = rawPan.x.coerceIn(-MAX_STEP, MAX_STEP),
            y = rawPan.y.coerceIn(-MAX_STEP, MAX_STEP),
        )

        // 缩放：只有多指才有意义；单指时保持 1f。
        val zoom = if (pressed.size > 1 && previousDistance != null &&
            previousDistance > 1f && distance > 1f
        ) {
            distance / previousDistance
        } else {
            1f
        }

        return Delta(zoom = zoom, pan = pan)
    }

    private fun reset() {
        lastDistance = null
        lastPointerCount = 0
    }

    /** 所有按下手指到它们平均位置的平均距离。单指时返回 0。 */
    private fun averageDistance(pressed: List<PointerInputChange>): Float {
        if (pressed.size < 2) return 0f
        val centroid = pressed.fold(Offset.Zero) { acc, c -> acc + c.position } /
            pressed.size.toFloat()
        return pressed.fold(0f) { acc, c -> acc + (c.position - centroid).getDistance() } /
            pressed.size
    }
}

/**
 * 视频播放层。
 *
 * 设计上**独立于翻页手势**：视频页只显示一张抽帧，用户点了才进来，
 * 播放器独占整屏，翻页手势不会和进度条抢。
 *
 * 播放器实例绑在这个 composable 上，关闭即 [ExoPlayer.release] ——
 * 不然退出后音频还在后台响。
 */
@Composable
private fun VideoPlayerOverlay(path: String, onClose: () -> Unit) {
    val context = LocalContext.current

    val exoPlayer = remember(path) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose { exoPlayer.release() }
    }

    BackHandler { onClose() }

    // 拖动时预览的进度（毫秒）。null 表示没在拖。
    var seekPreview by remember(path) { mutableStateOf<Long?>(null) }
    // 控制条是否可见。单击空白处切换。
    var controlsVisible by remember(path) { mutableStateOf(true) }
    // 双指缩放倍数与平移量。
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var pan by remember(path) { mutableStateOf(Offset.Zero) }

    // 当前位置与总时长：控制条和拖动预览都要用。
    // 播放器本身不提供可观察的 time 流，只能自己轮询。
    var position by remember(path) { mutableStateOf(0L) }
    var duration by remember(path) { mutableStateOf(0L) }
    var playing by remember(path) { mutableStateOf(false) }

    LaunchedEffect(exoPlayer) {
        while (true) {
            position = exoPlayer.currentPosition.coerceAtLeast(0L)
            duration = exoPlayer.duration.coerceAtLeast(0L)
            playing = exoPlayer.isPlaying
            delay(200)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            // 浮层必须**自己吃触摸**。
            //
            // 它下面隔着几层就是查看器的 `HorizontalPager` —— 那个也在等
            // 横向拖动。不在这里拦下来，滑动会被翻页逻辑吃掉，
            // 连事件都到不了播放器（真机查了 logcat：拦截回调一次都没触发）。
            //
            // 手势合并成一个处理器，而不是两个 `pointerInput`：
            // `detectTapGestures` 会先消费 down，导致横向拖动收不到起始事件
            // （试过，拖动彻底失效）。这里自己分辨「拖动 / 单击」。
            .pointerInput(exoPlayer) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // 子控件（按钮、滑条）已经消费了这次按下 → 不归我们管。
                    // 否则点一下暂停按钮会**同时**触发「切换控制条」，控件瞬间消失。
                    if (down.isConsumed) return@awaitEachGesture
                    val startX = down.position.x
                    val base = exoPlayer.currentPosition.coerceAtLeast(0L)
                    var dragging = false
                    var zooming = false
                    var target: Long? = null
                    var lastCentroid: Offset? = null
                    var lastDistance = 0f
                    var lastPointerCount = 0

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        // 手指数变化时**重建基准**，这一帧不做任何位移计算。
                        //
                        // 抬指永远不是完全同步的：双指变单指的那一瞬间，
                        // 剩下的那根手指位置和「双指重心」差着半个指距，
                        // 直接拿来算 pan 就是一次瞬移（真机反馈的抖动）。
                        if (pressed.size != lastPointerCount) {
                            lastPointerCount = pressed.size
                            lastCentroid = null
                            lastDistance = 0f
                            pressed.forEach { it.consume() }
                            continue
                        }

                        if (pressed.size >= 2) {
                            // 双指：缩放 + 平移。
                            //
                            // 这一段必须在**同一处理器**里：以前用
                            // `transformable`，双指横向张开时每根手指的 dx
                            // 先被上面的拖动逻辑吃掉，缩放收不到 ——
                            // 真机上就是「纵向捏合能用、横向基本失效」。
                            zooming = true
                            dragging = false
                            seekPreview = null

                            val centroid = pressed.fold(Offset.Zero) { acc, c ->
                                acc + c.position
                            } / pressed.size.toFloat()
                            val distance = (pressed[0].position - pressed[1].position)
                                .getDistance()

                            if (lastDistance > 0f) {
                                scale = (scale * (distance / lastDistance)).coerceIn(1f, 4f)
                            }
                            lastCentroid?.let { previous ->
                                if (scale > 1f) {
                                    pan = clampPan(pan + (centroid - previous), scale, size)
                                }
                            }
                            lastCentroid = centroid
                            lastDistance = distance
                            pressed.forEach { it.consume() }
                        } else {
                            val change = pressed.first()
                            if (!zooming) {
                                val dx = change.position.x - startX
                                if (!dragging &&
                                    abs(dx) > viewConfiguration.touchSlop.toFloat()
                                ) {
                                    dragging = true
                                    seekPreview = base
                                }

                                if (dragging) {
                                    val total = exoPlayer.duration
                                    if (total > 0L && size.width > 0) {
                                        // 整屏宽度 ≈ min(时长, 90 秒)。
                                        val span = minOf(total, SEEK_SPAN_MS)
                                        target = (base + (dx / size.width) * span)
                                            .toLong()
                                            .coerceIn(0L, total)
                                        seekPreview = target
                                    }
                                    change.consume()
                                }
                            } else {
                                // 双指抬起一根后，单指继续平移
                                lastCentroid?.let { previous ->
                                    pan = clampPan(
                                        pan + (change.position - previous),
                                        scale,
                                        size,
                                    )
                                }
                                lastCentroid = change.position
                                change.consume()
                            }
                        }
                    }

                    when {
                        dragging -> {
                            target?.let(exoPlayer::seekTo)
                            seekPreview = null
                        }
                        !zooming && scale <= 1f -> controlsVisible = !controlsVisible
                    }
                }
            },
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = pan.x
                    translationY = pan.y
                },
            factory = { ctx ->
                // 控制条由下面的 Compose 自己画。
                // PlayerView 自带的 `PlayerControlView` 是真实子 View，
                // 会在 View 层吃掉触摸，和 Compose 的手势互相抢 —— 关掉最省事。
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                }
            },
        )

        // 控制条整体受 controlsVisible 控制：单击空白处隐藏，再点显示。
        if (controlsVisible) {
        // 拖动时给个明确的落点预览
        seekPreview?.let { target ->
            Text(
                text = formatTime(target) + "  /  " + formatTime(duration),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 24.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        // 中央播放按钮**只在暂停时出现**。
        //
        // 播放中常驻一个图标太碍事 —— 它就压在画面正中间，
        // 用户的反馈是「屏幕中间一直有个播放状态的图标」。
        if (!playing) {
            IconButton(
                onClick = { exoPlayer.play() },
                modifier = Modifier.align(Alignment.Center),
            ) {
                Icon(
                    imageVector = if (position >= duration && duration > 0L) {
                        Icons.Default.Replay
                    } else {
                        Icons.Default.PlayArrow
                    },
                    contentDescription = "播放",
                    tint = Color.White,
                    modifier = Modifier.size(64.dp),
                )
            }
        }

        // 底部进度：时间 + 可拖的滑条
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 24.dp),
        ) {
            Slider(
                value = (seekPreview ?: position).toFloat(),
                onValueChange = { seekPreview = it.toLong() },
                onValueChangeFinished = {
                    seekPreview?.let(exoPlayer::seekTo)
                    seekPreview = null
                },
                valueRange = 0f..(duration.coerceAtLeast(1L)).toFloat(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 播放/暂停放在这里，而不是画面正中。
                    // 中央那个图标只在暂停时露出来（播放中压着画面太碍事），
                    // 所以暂停/继续必须有一个常驻入口。
                    IconButton(
                        onClick = {
                            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                        },
                    ) {
                        Icon(
                            imageVector = if (playing) {
                                Icons.Default.Pause
                            } else {
                                Icons.Default.PlayArrow
                            },
                            contentDescription = if (playing) "暂停" else "播放",
                            tint = Color.White,
                        )
                    }
                    Text(formatTime(seekPreview ?: position), color = Color.White)
                }
                Text(formatTime(duration), color = Color.White)
            }
        }

        // 放大后给一个复位入口：靠手势缩回去很难精确，也不一定想得起来。
        // 放在底部中间偏上，避开滑条；不受控制条显隐影响 ——
        // 控制条隐藏时更需要它。
        if (scale > 1f) {
            TextButton(
                onClick = {
                    scale = 1f
                    pan = Offset.Zero
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 96.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
            ) {
                Text("复位")
            }
        }

        IconButton(
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.TopStart)
                // 播放层全屏铺到状态栏下面，按钮得让开，否则点不动
                .statusBarsPadding()
                .padding(8.dp),
        ) {
            Icon(Icons.Default.Close, contentDescription = "关闭播放", tint = Color.White)
        }
        }
    }
}
/** 拖动一整屏对应的时长上限。 */
private const val SEEK_SPAN_MS = 90_000L

/** 毫秒 → `m:ss`。 */
private fun formatTime(millis: Long): String {
    val totalSeconds = (millis / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:" + seconds.toString().padStart(2, '0')
}

/**
 * 一个只会「偷横向拖动」的容器。
 *
 * PlayerView 内部的 `PlayerControlView` 是真实子 View，会在 View 层
 * 吃掉触摸；Compose 的手势层叠在 `AndroidView` 上面**收不到 down**。
 * 唯一在子 View 之前看到事件的位置就是 ViewGroup 的
 * `onInterceptTouchEvent`：
 *
 * - 按下时不动手，单击/长按照常给 PlayerView；
 * - 位移超过触摸阈值、且横向明显大于纵向 → 从下一个事件开始拦截，
 *   子 View 会收到 `ACTION_CANCEL`；
 * - 之后由本容器的 `onTouchEvent` 算目标进度，抬手时上报。
 */
/**
 * 把平移限制在放大后的可视范围内，避免把画面拖出屏幕。
 *
 * 放大到 s 倍时，内容比视口多出 `(s - 1) * 宽度`，两侧各一半可以移动。
 */
private fun clampPan(pan: Offset, scale: Float, size: IntSize): Offset {
    if (scale <= 1f) return Offset.Zero
    val maxX = size.width * (scale - 1f) / 2f
    val maxY = size.height * (scale - 1f) / 2f
    return Offset(
        pan.x.coerceIn(-maxX, maxX),
        pan.y.coerceIn(-maxY, maxY),
    )
}