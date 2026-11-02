package io.github.universalprogressions.nexus.common

/**
 * 剪贴板里的一个链接是什么、我们能不能处理。
 *
 * ## 为什么放在 `core:common`
 *
 * 它要同时被两处用：
 * - `core:gallerydl` / `core:nhentai` 提供各自的 URL 解析；
 * - `app` 的悬浮窗做展示。
 *
 * 而 `core:common` 是最底层、谁都依赖它。**解析器本身仍在各自模块**，
 * 这里只定义「分析结果」这个契约 —— 不引入对 gallerydl / nhentai 的依赖。
 */
sealed interface LinkAnalysis {

    /** 原始输入（去掉首尾空白），用于展示。 */
    val raw: String

    /** 能从链接里认出的主机名；认不出时为 null。 */
    val host: String?

    /**
     * 能处理，并且是**完整可用**的。
     *
     * @param site 站点标识，如 `danbooru`。
     * @param targetId 站点内的作品 id。
     * @param summary 一句话说明，如「Danbooru 帖子 12177412」。
     */
    data class Supported(
        override val raw: String,
        override val host: String?,
        val site: String,
        val targetId: String,
        val summary: String,
    ) : LinkAnalysis

    /**
     * 认出了站点，但**当前功能不足以处理**。
     *
     * 这是最重要的一类 —— 用户最容易被「看起来支持」误导。
     *
     * @param reason 给用户看的原因，要说清「为什么不行」，而不是一句「不支持」。
     * @param hint 可选建议，如「请在应用里手动导入」。
     */
    data class RecognizedButUnavailable(
        override val raw: String,
        override val host: String?,
        val site: String,
        val reason: String,
        val hint: String? = null,
    ) : LinkAnalysis

    /**
     * 完全认不出（不是链接、或不是我们认识的站点）。
     *
     * @param reason 说清是哪一种。
     */
    data class Unrecognized(
        override val raw: String,
        override val host: String?,
        val reason: String,
    ) : LinkAnalysis

    companion object {
        /** 输入为空的快捷构造。 */
        fun empty(): LinkAnalysis = Unrecognized(
            raw = "",
            host = null,
            reason = "剪贴板里没有可识别的链接",
        )
    }
}
