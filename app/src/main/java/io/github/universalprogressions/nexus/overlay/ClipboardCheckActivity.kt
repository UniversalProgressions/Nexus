package io.github.universalprogressions.nexus.overlay

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.universalprogressions.nexus.MainActivity
import io.github.universalprogressions.nexus.common.LinkAnalysis
import io.github.universalprogressions.nexus.importer.LinkAnalyzer

/**
 * 读剪贴板并分析链接的**透明 Activity**。
 *
 * ## 为什么不能用悬浮窗直接读
 *
 * Android 10+ 只允许「有焦点的应用」读剪贴板。`TYPE_APPLICATION_OVERLAY`
 * 窗口**不算有焦点** —— 即使它可见、即使刚被点击。
 *
 * 所以点悬浮球时启动这个 Activity：
 *
 * ```
 * 点悬浮球
 *   ↓
 * 启动透明 Activity（此时本应用在前台，能读剪贴板）
 *   ↓
 * 读剪贴板 → LinkAnalyzer
 *   ↓
 * 显示结果卡片
 *   ↓
 * 用户关闭 / 点空白 → finish（回到原来的应用）
 * ```
 *
 * ## 为什么它看起来不像「切了应用」
 *
 * - `Theme.Nexus.Transparent`：背景透明，能看见底下的浏览器
 * - `excludeFromRecents` + `noHistory`：不进最近任务，不留痕
 * - 半透明遮罩 + 居中卡片：视觉上就是个浮层
 *
 * 代价是**确实短暂切换了前台**（约 0.2–0.5 秒）。这是读剪贴板唯一可靠的办法。
 */
class ClipboardCheckActivity : ComponentActivity() {

    private var state by mutableStateOf(CheckUiState())

    /** 是否已读过一次 —— 避免焦点变化时反复读、覆盖用户正在看的结果。 */
    private var hasRead = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            ClipboardCheckCard(
                state = state,
                onRetry = {
                    hasRead = true
                    state = readAndAnalyze()
                },
                onClose = { finish() },
                onOpenApp = { openApp() },
            )
        }
    }

    /**
     * 等窗口真正获得焦点后再读剪贴板。
     *
     * ## 为什么不能在 `onCreate` 里读
     *
     * `onCreate` 时窗口还没 attach 完，系统尚未把本应用当作「有焦点」。
     * 此时 `getPrimaryClip()` 返回 null —— 表现就是「第一次打开读不到，
     * 退出再进就正常了」（真机反馈）。
     *
     * 本应用是从**后台**被悬浮窗拉起来的，这个时序问题更明显：
     * 系统要额外走一遍「后台 → 前台」的焦点切换。
     *
     * `onWindowFocusChanged` 是第一个能保证「已经拿到焦点」的回调。
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || hasRead) return

        hasRead = true

        val next = readAndAnalyze()

        // ── 关键的分流 ──────────────────────────────────────
        //
        // 能处理 → **直接跳导入页**，不弹卡片。
        //
        // 理由：这个 Activity 本身已经在前台了（为了能读剪贴板），
        // 再让用户点一次「打开应用」就是多一跳。
        // 而 Danbooru 导入页本身有确认步骤（拉树后要再点一次），
        // 所以直接跳过去不会造成误下载。
        //
        // 不能处理 → 留在卡片上说明原因。这种情况下没什么可跳的。
        val supported = next.result as? LinkAnalysis.Supported
        if (supported != null) {
            if (supported.site == "nhentai") {
                openNhentaiDownload(next.rawText.orEmpty())
            } else {
                openDanbooruImport(next.rawText.orEmpty())
            }
            return
        }

        state = next
    }

    /**
     * 直接跳到 Danbooru 导入页，并把剪贴板里的链接预填进去。
     *
     * 用 `CLEAR_TOP`：如果应用已经在栈里，不要堆第二个 MainActivity。
     */
    private fun openDanbooruImport(url: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_DANBOORU_URL, url),
        )
        finish()
    }

    private fun openNhentaiDownload(url: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_NHENTAI_URL, url),
        )
        finish()
    }

    private fun readAndAnalyze(): CheckUiState {
        val text = readClipboard()
            ?: return CheckUiState(
                error = "剪贴板是空的。请先在浏览器里复制链接，再点悬浮球。",
            )

        val analysis = runCatching { LinkAnalyzer.analyze(text) }.getOrElse { e ->
            return CheckUiState(
                error = "分析失败：${e.message ?: e.javaClass.simpleName}",
            )
        }

        return CheckUiState(result = analysis, rawText = text)
    }

    /**
     * 读剪贴板第一条文本。
     *
     * 这个方法**必须在 Activity 里调**，不能在 Service 里 ——
     * 只有 Activity 在前台时系统才允许读。
     */
    private fun readClipboard(): String? {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return null
        val clip = runCatching { manager.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount == 0) return null
        val text = runCatching { clip.getItemAt(0).coerceToText(this)?.toString() }.getOrNull()
        return text?.takeIf { it.isNotBlank() }
    }

    /** 打开主界面（关闭这个透明页）。 */
    private fun openApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
        finish()
    }
}

/** 透明 Activity 的界面状态。 */
data class CheckUiState(
    val result: LinkAnalysis? = null,
    val error: String? = null,
    /** 原始剪贴板文本，供调试与「这是复制错了」的判断。 */
    val rawText: String? = null,
)
