package io.github.universalprogressions.nexus.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * 「显示在其他应用上层」权限。
 *
 * `SYSTEM_ALERT_WINDOW` 是**特殊权限**，不能用 `requestPermissions`：
 *
 * | 常规运行时权限 | SYSTEM_ALERT_WINDOW |
 * |---|---|
 * | `ActivityResultContracts.RequestPermission` | 跳系统设置页 |
 * | 弹系统对话框 | **用户自己找开关** |
 * | 授予后回调 | **没有回调**，要自己轮询 / 在 onResume 里重查 |
 *
 * 所以调用方要在 `onResume` 里重新调 [isGranted] 来感知结果。
 */
object OverlayPermission {

    /** 是否已授予悬浮窗权限。 */
    fun isGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    /**
     * 打开系统的「显示在其他应用上层」设置页。
     *
     * 尽量跳到本应用的那一条；跳不过去时退回应用列表。
     */
    fun openSettings(context: Context) {
        val direct = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val opened = runCatching { context.startActivity(direct) }.isSuccess
        if (opened) return

        // 部分机型不支持带 package 的直达链接
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
