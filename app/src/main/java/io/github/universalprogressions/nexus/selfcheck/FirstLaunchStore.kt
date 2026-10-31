package io.github.universalprogressions.nexus.selfcheck

import android.content.Context

/**
 * 记录「自检已经成功完成过」。
 *
 * ## 为什么用 SharedPreferences 而不是 DataStore
 *
 * 只存一个布尔值，SharedPreferences 就够。`apply()` 是异步落盘 ——
 * 如果自检通过后立刻崩溃，下次启动会重跑一次自检。这个代价可以接受。
 *
 * ## 为什么记「成功完成」而不是「打开过」
 *
 * 如果只记「打开过」，**自检失败的用户下次启动就再也看不到自检页**，
 * 我们也就永远拿不到他机器上的诊断信息。
 *
 * 所以只在**阻断项全部通过**时才置位。
 */
class FirstLaunchStore(context: Context) {

    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** 自检是否已成功完成过。未写过视为 false。 */
    fun isSelfCheckDone(): Boolean = prefs.getBoolean(KEY_DONE, false)

    /** 自检的阻断项全部通过时调用。 */
    fun markSelfCheckDone() {
        prefs.edit().putBoolean(KEY_DONE, true).apply()
    }

    /** 调试用：强制下次启动重跑自检。 */
    fun reset() {
        prefs.edit().remove(KEY_DONE).apply()
    }

    private companion object {
        const val FILE_NAME = "nexus_first_launch"
        const val KEY_DONE = "self_check_done"
    }
}
