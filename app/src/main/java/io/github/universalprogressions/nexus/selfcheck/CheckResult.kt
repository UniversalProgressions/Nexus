package io.github.universalprogressions.nexus.selfcheck

/**
 * 自检的一项结果。
 *
 * @param name 检查项名称（显示给用户）。
 * @param detail 实测值 / 详情。用户截图或复制诊断时会带上它。
 * @param passed null 表示还在跑；true/false 为结论。
 * @param blocking 这一项失败是否**阻止应用进入主界面**。
 *
 * ## 为什么区分 blocking
 *
 * 自检项分两类：
 *
 * - **阻断性**：预编译库拷不过去、schema 建不起来 —— 没有它 App 根本不能用，
 *   必须停下来让用户报告问题；
 * - **信息性**：哈希速度、拷贝耗时 —— 慢不是错误，不该阻止用户使用。
 */
data class CheckResult(
    val name: String,
    val detail: String,
    val passed: Boolean?,
    val blocking: Boolean = true,
)
