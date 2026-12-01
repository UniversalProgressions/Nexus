package io.github.universalprogressions.nexus.collect

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 采集视图的状态机。
 *
 * ## 它不认识 WebView
 *
 * WebView 的生命周期、配置、回调全在 [CollectScreen] 里；这里只收
 * 「发生了什么事」并算出该显示什么。这样状态迁移可以脱离设备推理，
 * 也方便以后换成别的引擎（GeckoView）而不用重写状态层。
 */
class CollectViewModel : ViewModel() {

    private val _state = MutableStateFlow(CollectUiState())
    val state: StateFlow<CollectUiState> = _state.asStateFlow()

    /** 主框架开始加载。 */
    fun onPageStarted(url: String) {
        _state.update {
            it.copy(
                session = it.session.copy(
                    url = url,
                    loading = true,
                    progress = 0,
                    error = null,
                ),
                offer = CollectDecision.offer(url),
            )
        }
    }

    /**
     * 历史条目变化（含重定向、以及 SPA 的 `pushState`）。
     *
     * `onPageStarted` 拿到的可能是跳转前的 URL，这里拿到的才是最终地址，
     * 所以**页面识别的结果以这个为准**。
     */
    fun onVisited(url: String, canGoBack: Boolean, canGoForward: Boolean) {
        _state.update {
            it.copy(
                session = it.session.copy(
                    url = url,
                    canGoBack = canGoBack,
                    canGoForward = canGoForward,
                ),
                offer = CollectDecision.offer(url),
            )
        }
    }

    /**
     * 加载进度。
     *
     * 进度到 100 就认为页面已就绪，**不完全依赖 [onPageFinished]**：
     * 第三方页面常会触发一次被我们拦下的导航（`intent://`、`market://` 之类），
     * 那次加载不会有结束回调，只认 `onPageFinished` 的话进度条会永远停着。
     * 真机上遇到过，表现是帖子页顶部一直挂着一条进度条。
     */
    fun onProgress(progress: Int) {
        _state.update {
            it.copy(
                session = it.session.copy(
                    progress = progress,
                    loading = if (progress >= 100) false else it.session.loading,
                ),
            )
        }
    }

    /** 我们主动拦下了一次导航（非 http/https），那次加载不会有结束回调。 */
    fun onNavigationBlocked() {
        _state.update { it.copy(session = it.session.copy(loading = false)) }
    }

    fun onTitle(title: String?) {
        if (title.isNullOrBlank()) return
        _state.update { it.copy(session = it.session.copy(title = title)) }
    }

    fun onPageFinished(url: String, canGoBack: Boolean, canGoForward: Boolean) {
        _state.update {
            it.copy(
                session = it.session.copy(
                    url = url.ifBlank { it.session.url },
                    loading = false,
                    progress = 100,
                    canGoBack = canGoBack,
                    canGoForward = canGoForward,
                ),
                offer = CollectDecision.offer(url.ifBlank { it.session.url }),
            )
        }
    }

    /**
     * 主框架加载失败。
     *
     * 只处理主框架：子资源（图片、字体、统计脚本）失败是常态，
     * 拿它们弹错误会让整个页面看起来像坏了。
     */
    fun onMainFrameError(message: String) {
        _state.update {
            it.copy(
                session = it.session.copy(loading = false, error = message),
            )
        }
    }

    fun clearError() {
        _state.update { it.copy(session = it.session.copy(error = null)) }
    }
}
