package io.github.universalprogressions.nexus.permission

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * 「所有文件访问」权限的状态与引导。
 *
 * `MANAGE_EXTERNAL_STORAGE` 是**硬前提**（ADR-AND-004）：没有它就没法
 * 就地索引共享存储，`core:storage` 的 `FileStorage` 也跑不起来。
 *
 * 注意它**不是运行时权限**，不能通过 `requestPermissions` 申请 ——
 * 只能在系统设置里手动开。所以这里的职责是：
 *
 * 1. 检测有没有；
 * 2. 跳转到正确的设置页；
 * 3. 用户回来后重新检测。
 */
object StoragePermission {

    /** 当前是否已获得全文件访问。 */
    fun isGranted(): Boolean = Environment.isExternalStorageManager()

    /**
     * 打开系统的「所有文件访问」设置页。
     *
     * 厂商 ROM 可能改写这个 Intent，所以调用方要能容忍
     * 「跳过去但没找到开关」的情况 —— 用户回来后重新调用 [isGranted] 即可。
     */
    fun openSettings(context: Context) {
        val appSettings = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val launched = runCatching { context.startActivity(appSettings) }.isSuccess
        if (launched) return

        // 有些 ROM 没有应用专属页面，退回全局列表页
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            // 再退一步：应用详情页，用户能自己找到权限入口
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
