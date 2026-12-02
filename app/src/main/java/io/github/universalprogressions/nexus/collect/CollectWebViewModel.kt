package io.github.universalprogressions.nexus.collect

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.lifecycle.ViewModel

/**
 * 持有采集页的 WebView —— **跨组合存活**。
 *
 * ## 为什么 WebView 不能跟着组合走
 *
 * WebView 是重对象，而且它自己就是"页面状态"本身：当前 URL、前进后退历史、
 * 滚动位置、表单内容全在里面。以前它建在 `CollectScreen` 的 `remember` 里、
 * 在 `onDispose` 销毁 —— 于是切到别的标签页再回来：
 *
 * - 页面被重新 `loadUrl`（历史清零、滚动回顶部）
 * - `canGoBack` 变回 false，返回键因此落到路由栈，把采集页关掉
 *
 * 用户的感受就是"离开一下信息全丢""返回键直接退出"，这两件事其实是同一个根因。
 *
 * ## 为什么放在 ViewModel 里
 *
 * `viewModel {}` 在 Activity 的 ViewModelStore 上 —— 切标签、换路由都不会
 * 清掉它，只有 Activity 真的结束才走 `onCleared`。正好是我们要的寿命。
 *
 * 用 application context 构造：WebView 不该握着 Activity，否则旋转屏幕
 * 或 Activity 重建时会泄漏。代价是用不了文件选择器、JS 对话框这类
 * 需要 Activity 的能力 —— 采集页本来就不需要它们（ADR-AND-019 的边界）。
 */
class CollectWebViewModel(appContext: Context) : ViewModel() {

    val webView: WebView = WebView(appContext).apply {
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
    }

    override fun onCleared() {
        // 先摘 client 再销毁：直接销毁仍挂在窗口上的 WebView
        // 在部分机型上会炸在 native 层。
        webView.stopLoading()
        webView.webChromeClient = null
        webView.destroy()
    }
}
