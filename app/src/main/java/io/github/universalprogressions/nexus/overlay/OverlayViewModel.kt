package io.github.universalprogressions.nexus.overlay

import android.content.Context
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 悬浮窗开关的状态。
 *
 * ## 为什么要在 `onResume` 里重新读
 *
 * `SYSTEM_ALERT_WINDOW` 是特殊权限：跳系统设置后**没有回调**，
 * 用户可能开了也可能没开。所以界面回到前台时必须重新查一次，
 * 否则开关会一直显示旧状态。
 */
class OverlayViewModel : ViewModel() {

    private val _state = MutableStateFlow(OverlayToggleState())
    val state: StateFlow<OverlayToggleState> = _state.asStateFlow()

    /** 刷新权限状态。**页面每次回到前台都要调**。 */
    fun refresh(context: Context) {
        _state.value = _state.value.copy(granted = OverlayPermission.isGranted(context))
    }

    /**
     * 用户拨动开关。
     *
     * - 没授权 → 跳系统设置（**不**直接开启，因为开不了）
     * - 已授权 → 启 / 停 Service
     */
    fun toggle(context: Context, enable: Boolean) {
        val granted = OverlayPermission.isGranted(context)
        if (!granted) {
            OverlayPermission.openSettings(context)
            _state.value = _state.value.copy(pendingSettings = true)
            return
        }

        if (enable) OverlayService.start(context) else OverlayService.stop(context)
        _state.value = _state.value.copy(enabled = enable, granted = true)
    }

    /** 用户从设置页回来了。 */
    fun onReturnedFromSettings() {
        _state.value = _state.value.copy(pendingSettings = false)
    }
}

/**
 * 悬浮窗的开关状态。
 *
 * @param granted 是否有 `SYSTEM_ALERT_WINDOW` 权限。
 * @param enabled 是否已经启动悬浮窗（开关位置）。
 * @param pendingSettings 刚跳过设置页、还没回来。
 */
data class OverlayToggleState(
    val granted: Boolean = false,
    val enabled: Boolean = false,
    val pendingSettings: Boolean = false,
)
