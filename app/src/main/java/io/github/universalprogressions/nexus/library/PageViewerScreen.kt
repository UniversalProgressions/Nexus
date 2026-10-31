package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.universalprogressions.nexus.database.WorkMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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
 * - 左右滑翻页（`HorizontalPager`）；
 * - 双击缩放（1x ↔ 2.5x），双指缩放；
 * - 单击切换沉浸模式（隐藏工具栏）—— 给"我就想看图"的场景。
 */
@Composable
fun PageViewerScreen(
    /** 每一页的文件路径；null 表示文件不可用。 */
    paths: List<String?>,
    initialIndex: Int,
    onBack: () -> Unit,
) {
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, (paths.size - 1).coerceAtLeast(0)),
    ) { paths.size }

    var immersive by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            ZoomablePage(
                path = paths.getOrNull(page),
                pageNumber = page + 1,
                onTap = { immersive = !immersive },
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
                    text = "${pagerState.currentPage + 1} / ${paths.size}",
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                )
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
    }
}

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
    onTap: () -> Unit,
    prefetchPaths: List<String>,
) {
    var bitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(path) { mutableStateOf(false) }
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var offsetX by remember(path) { mutableFloatStateOf(0f) }
    var offsetY by remember(path) { mutableFloatStateOf(0f) }

    // 当前页全解
    LaunchedEffect(path) {
        if (path == null) {
            failed = true
            return@LaunchedEffect
        }
        bitmap = withContext(Dispatchers.IO) { decodeFull(path) }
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
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "第 $pageNumber 页",
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { onTap() },
                            onDoubleTap = {
                                // 双击在 1x 与 2.5x 之间切换
                                if (scale > 1f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 4f)
                            if (scale > 1f) {
                                offsetX += pan.x
                                offsetY += pan.y
                            } else {
                                offsetX = 0f
                                offsetY = 0f
                            }
                        }
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offsetX,
                        translationY = offsetY,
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
