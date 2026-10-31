package io.github.universalprogressions.nexus.selfcheck

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 自检页的状态。 */
data class SelfCheckUiState(
    val results: List<CheckResult> = emptyList(),
    val running: Boolean = true,
    /** 阻断项是否全部通过（跑完了才有效）。 */
    val blockingPassed: Boolean = false,
    val finished: Boolean = false,
) {
    /** 是否有阻断性检查失败。 */
    val hasBlockingFailure: Boolean
        get() = finished && results.any { it.blocking && it.passed == false }
}

/**
 * 首次启动自检的 ViewModel。
 *
 * ## 转场
 *
 * ```
 * 运行中 ─┬─ 阻断项全过 → blockingPassed=true，界面自动进入主界面
 *         └─ 有阻断项失败 → finished=true，停在自检页
 * ```
 */
class SelfCheckViewModel(
    private val driver: Driver,
) : ViewModel() {

    interface Driver {
        suspend fun runChecks(report: (CheckResult) -> Unit)
        fun markDone()
        fun diagnosticsHeader(): String
    }

    private val _state = MutableStateFlow(SelfCheckUiState())
    val state: StateFlow<SelfCheckUiState> = _state.asStateFlow()

    init {
        run()
    }

    fun run() {
        viewModelScope.launch {
            _state.value = SelfCheckUiState(running = true, finished = false)
            val startedAt = System.currentTimeMillis()

            driver.runChecks { result ->
                _state.update { it.copy(results = it.results + result) }
            }

            // 自检跑得很快时（实测不到半秒），界面会一闪而过，
            // 用户只会看到“突然跳到权限页”。强制停留一个最短时间，
            // 让“正在准备”这件事被感知到。
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < MIN_VISIBLE_MILLIS) {
                delay(MIN_VISIBLE_MILLIS - elapsed)
            }

            val blockingOk = _state.value.results.none { it.blocking && it.passed != true }

            if (blockingOk) {
                driver.markDone()
            }

            _state.update {
                it.copy(running = false, finished = true, blockingPassed = blockingOk)
            }
        }
    }

    /**
     * 把诊断信息复制到剪贴板。
     *
     * 比让用户截图可靠：信息完整、不会漏、不会糊。
     */
    fun copyDiagnostics(context: Context): String {
        val text = buildDiagnostics()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("Nexus 诊断信息", text))
        return text
    }

    private companion object {
        /**
         * 自检页最短可见时间。
         *
         * 实测自检不到 1 秒就过了，界面一闪而过，用户只看到“突然跳到权限页”。
         * 800ms 是“能看见但不会觉得慢”的量级。
         */
        const val MIN_VISIBLE_MILLIS = 800L
    }

    private fun buildDiagnostics(): String = buildString {
        appendLine("=== Nexus 诊断信息 ===")
        appendLine(driver.diagnosticsHeader())
        appendLine("时间: ${java.time.Instant.now()}")
        appendLine()

        state.value.results.forEach { r ->
            val mark = when (r.passed) {
                true -> "[通过]"
                false -> "[失败]"
                null -> "[未完成]"
            }
            val kind = if (r.blocking) "阻断" else "信息"
            appendLine("$mark($kind) ${r.name}")
            appendLine("        ${r.detail}")
        }
    }
}

/** 生产实现：把 Android 的东西挡在 ViewModel 外面。 */
class AndroidSelfCheckDriver(
    private val context: Context,
    private val firstLaunchStore: FirstLaunchStore,
) : SelfCheckViewModel.Driver {

    override suspend fun runChecks(report: (CheckResult) -> Unit) {
        DeviceSelfCheck.run(context, report)
    }

    override fun markDone() {
        firstLaunchStore.markSelfCheckDone()
    }

    override fun diagnosticsHeader(): String = buildString {
        appendLine("应用: io.github.universalprogressions.nexus")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
    }
}
