package io.github.universalprogressions.nexus.phoneapi

import android.app.Activity
import android.os.Bundle

/**
 * 仅用于 PC 通过 ADB 显式启动/停止手机只读 API 服务的透明入口。
 *
 * 手动开关仍是主入口；这个 Activity 不显示界面，操作后立即 finish。
 * 例：adb shell am start -n <pkg>/.phoneapi.PhoneApiControlActivity --es action start
 */
class PhoneApiControlActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.getStringExtra(EXTRA_ACTION)) {
            "start" -> PhoneApiService.start(this)
            "stop" -> PhoneApiService.stop(this)
        }
        finish()
    }

    companion object {
        const val EXTRA_ACTION = "action"
    }
}
