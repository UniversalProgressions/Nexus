package io.github.universalprogressions.nexus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.universalprogressions.nexus.ui.theme.NexusTheme

/**
 * 唯一的 Activity。
 *
 * 所有屏幕切换都在 Compose 内部（[NexusAppRoot]），
 * 不引入多 Activity 或 Fragment —— 状态与导航都在一处，好排查。
 *
 * ## 启动意图
 *
 * 外部入口（目前是悬浮窗）可以通过 Intent 让应用**直接打开某个页面**。
 * 这里只负责**把意图读出来交给 Compose**，怎么导航由 [NexusAppRoot] 决定。
 *
 * 用 `mutableStateOf` 而不是 `rememberSaveable`：意图是一次性的，
 * 处理完就清掉，不该在进程重建后重放（否则每次旋转屏幕都会重新导入一次）。
 */
class MainActivity : ComponentActivity() {

    /**
     * 待处理的启动意图。
     *
     * `null` 表示没有待处理的意图。
     */
    private var pendingLaunch by mutableStateOf<LaunchIntent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // 冷启动时读一次
        pendingLaunch = readLaunchIntent(intent)

        setContent {
            NexusTheme {
                NexusAppRoot(
                    launchIntent = pendingLaunch,
                    onLaunchHandled = { pendingLaunch = null },
                )
            }
        }
    }

    /**
     * 应用已在运行时被再次拉起（`singleTop` 之外的情况会走这里）。
     *
     * 现在是标准 `launchMode`，所以新 Intent 会重建 Activity —— 更新状态即可。
     */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingLaunch = readLaunchIntent(intent)
    }

    private fun readLaunchIntent(intent: android.content.Intent?): LaunchIntent? {
        val url = intent?.getStringExtra(EXTRA_OPEN_DANBOORU_URL)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return LaunchIntent.OpenDanbooruImport(url)
    }

    companion object {
        /**
         * 让应用**直接打开 Danbooru 导入页**，并预填这个 URL。
         *
         * 值是这个链接本身；为空或缺失时走正常启动流程。
         */
        const val EXTRA_OPEN_DANBOORU_URL =
            "io.github.universalprogressions.nexus.extra.OPEN_DANBOORU_URL"
    }
}

/**
 * 一次性的启动意图。
 *
 * 抽成 sealed interface 而不是直接传字符串：以后要加
 * 「打开某个作品」「分享链接」这类入口时，加一个子类型就行，
 * `NexusAppRoot` 里的 `when` 会提醒你处理完整。
 */
sealed interface LaunchIntent {
    /** 带链接直接进 Danbooru 导入页。 */
    data class OpenDanbooruImport(val url: String) : LaunchIntent
}
