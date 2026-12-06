package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 一张封面。
 *
 * ## 为什么自己解码而不是用 Coil
 *
 * 图都在**真实路径**下，不是 URI；而且已有 `Thumbnails` 的两遍解码。
 * 只为这一处引入 Coil 不值得 —— 但它确实是以后要换的方向
 * （内存缓存、请求去重、生命周期感知都现成）。
 *
 * 当前实现刻意保持最小：解码 → 显示 → 离开组合时回收。
 */
@Composable
fun CoverImage(
    path: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    targetSize: Int = 256,
) {
    val context = LocalContext.current
    var bitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    var loaded by remember(path) { mutableStateOf(false) }

    LaunchedEffect(path) {
        if (path == null) {
            loaded = true
            return@LaunchedEffect
        }

        val result = withContext(Dispatchers.IO) {
            val file = File(path)
            if (!file.exists()) {
                null
            } else {
                val cacheDir = Thumbnails.cacheDir(context.cacheDir)
                val cacheFile = Thumbnails.cacheFile(cacheDir, file, targetSize)
                val key = cacheFile.absolutePath

                // 先看内存。滚回来时这就是全部开销 —— 一次哈希表查找。
                val inMemory = CoverCache.get(key)
                if (inMemory != null) {
                    inMemory
                } else {
                    val decoded = if (cacheFile.exists()) {
                        runCatching {
                            android.graphics.BitmapFactory.decodeFile(cacheFile.absolutePath)
                        }.getOrNull()
                    } else {
                        // 视频走抽帧：BitmapFactory 对 mp4/webm 只会返回 null，
                        // 那样列表里就只剩「无法显示」。
                        val fresh = if (VideoFrames.isVideoPath(path)) {
                            VideoFrames.firstFrame(file, targetSize * 2)
                        } else {
                            Thumbnails.decode(file, targetSize)
                        }
                        fresh?.also { frame ->
                            // 写缓存失败不影响显示
                            runCatching {
                                cacheFile.outputStream().use { out ->
                                    frame.compress(Bitmap.CompressFormat.PNG, 90, out)
                                }
                            }
                        }
                    }

                    if (decoded != null) CoverCache.put(key, decoded)
                    decoded
                }
            }
        }

        bitmap = result
        loaded = true
    }

    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        when {
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )

            !loaded -> Unit // 解码中，只显示占位背景

            else -> Text(
                text = if (path == null) "无封面" else "无法显示",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(4.dp),
            )
        }
    }
}
