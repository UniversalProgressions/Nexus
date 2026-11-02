package io.github.universalprogressions.nexus.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * 悬浮窗服务。
 *
 * 只做两件事：显示一个可拖动的悬浮球、在点击时启动
 * [ClipboardCheckActivity]。
 *
 * ## 为什么读剪贴板不在这个 Service 里
 *
 * Android 10+ 只允许「有焦点的应用」读剪贴板。`TYPE_APPLICATION_OVERLAY`
 * 窗口**不算有焦点** —— 应用退到后台后，即使用户刚点了悬浮球，
 * `getPrimaryClip()` 仍返回 null（真机验证过）。
 *
 * 所以点击只能做一件事：**启动一个透明 Activity**，借它的前台身份读。
 * 那看起来像多走一步，但那是系统限制下唯一可靠的方式。
 *
 * ## 为什么不是前台服务
 *
 * 悬浮窗不是「用户在感知的持续任务」——它只是一个小按钮。
 * 普通 Service 足够；被系统回收后用户重新开启即可。
 * 用前台服务反而要常驻通知，对一个小工具来说太重。
 */
class OverlayService : Service(), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private lateinit var windowManager: WindowManager
    private var view: ComposeView? = null
    private var params: WindowManager.LayoutParams? = null

    // ── ComposeView 需要的三个 owner ──────────────────────────
    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    override val viewModelStore = ViewModelStore()

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (view == null) show()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        return START_STICKY
    }

    // ------------------------------------------------------------ 窗口

    private fun show() {
        if (!OverlayPermission.isGranted(this)) {
            stopSelf()
            return
        }

        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // NOT_FOCUSABLE：不抢输入焦点，否则会打断用户正在用的应用。
            // 代价是悬浮窗里收不到键盘 —— 本来也不需要（读剪贴板走 Activity）。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 400
        }
        params = layoutParams

        val composeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@OverlayService)
            setViewTreeViewModelStoreOwner(this@OverlayService)
            setViewTreeSavedStateRegistryOwner(this@OverlayService)
            setContent {
                OverlayBubble(
                    onClick = ::openCheckActivity,
                    onDrag = ::moveWindow,
                )
            }
        }

        view = composeView
        runCatching { windowManager.addView(composeView, layoutParams) }.onFailure {
            // 权限刚被撤销、或系统拒绝 —— 不要崩，直接退出
            stopSelf()
        }
    }

    /** 拖动悬浮球。 */
    private fun moveWindow(dx: Int, dy: Int) {
        val p = params ?: return
        p.x += dx
        p.y += dy
        runCatching { windowManager.updateViewLayout(view, p) }
    }

    // ------------------------------------------------------------ 动作

    /**
     * 启动剪贴板检查 Activity。
     *
     * ## 后台启动 Activity 的限制
     *
     * Android 10+ 默认禁止后台启动 Activity，但**用户点击悬浮窗**
     * 属于用户交互，系统会授予暂时的启动豁免。
     */
    fun openCheckActivity() {
        val intent = Intent(this, ClipboardCheckActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
    }

    // ------------------------------------------------------------ 生命周期

    override fun onDestroy() {
        view?.let { runCatching { windowManager.removeView(it) } }
        view = null
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "io.github.universalprogressions.nexus.overlay.START"
        const val ACTION_STOP = "io.github.universalprogressions.nexus.overlay.STOP"

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java).setAction(ACTION_START)
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, OverlayService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }
    }
}
