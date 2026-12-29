package io.github.universalprogressions.nexus.collect

import io.github.universalprogressions.nexus.common.LinkAnalysis
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.importer.LinkAnalyzer

/**
 * 一次浏览会话。
 *
 * ## 为什么单独建模而不是摊平进 [CollectUiState]
 *
 * 现在只允许**一个**会话（单页），但把它收成一个对象后，
 * 以后扩多标签只需要把 `session` 换成 `sessions: List<SessionState>` + `activeId`，
 * UI 层几乎不用动。摊平的话那时候要改所有字段名。
 */
data class SessionState(
    /** 当前页 URL。空串表示还没打开任何页面。 */
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    /** 0–100。 */
    val progress: Int = 0,
    /** 网页自身的历史能不能后退（不是路由栈）。 */
    val canGoBack: Boolean = false,
    /** 网页自身的历史能不能前进。后退之后才会有。 */
    val canGoForward: Boolean = false,
    /** 主框架加载失败的原因。 */
    val error: String? = null,
) {
    /** 是否还停在起始页（没有可显示的内容）。 */
    val isBlank: Boolean get() = url.isBlank() || url == "about:blank"
}

/**
 * 当前页面能做什么。
 *
 * 三态**一一对应** [LinkAnalysis] 的三态，故意不合并：
 * 「能导入」和「认得但导不了」对用户是完全不同的反馈。
 * 合并成一个 boolean 就会重蹈「看起来支持、点了没用」的坑
 * （见 [LinkAnalyzer] 的注释与 `LinkAnalyzerTest`）。
 */
sealed interface CollectOffer {

    /** 认不出这个站点，不提供任何动作。 */
    data object None : CollectOffer

    /** 整页可以交给已有的导入流程。 */
    data class Importable(
        val site: String,
        val summary: String,
        val url: String,
    ) : CollectOffer

    /** 单站点直接下载（nhentai gallery / Pixiv 单作品），不需要 Danbooru 的树范围选择。 */
    data class DirectDownload(
        val site: String,
        val summary: String,
        val url: String,
    ) : CollectOffer

    /**
     * 画集 / 标签搜索页面：可以一键导入整个集合。
     *
     * 和 [Importable] 分开，因为交互不同：集合不需要选「这一张 / 整棵树」，
     * 而是先到下载页预览数量再确认。
     */
    data class CollectionImportable(
        val site: String,
        val summary: String,
        val url: String,
        val kind: Kind,
    ) : CollectOffer {
        enum class Kind { Pool, Search }

        /** 工具栏按钮文案。 */
        val actionLabel: String
            get() = when (kind) {
                Kind.Pool -> "导入画集"
                Kind.Search -> "导入搜索"
            }
    }

    /** 认出了站点，但当前功能不足以处理——只解释，不给假按钮。 */
    data class NoticeOnly(
        val site: String,
        val reason: String,
        val hint: String?,
    ) : CollectOffer
}

data class CollectUiState(
    val session: SessionState = SessionState(),
    val offer: CollectOffer = CollectOffer.None,
)

/**
 * 页面 → 能做什么。
 *
 * 单独抽出来的理由：它是**纯函数**，不碰 WebView、不碰 Android，
 * 可以在 JVM 单测里钉死。UI 只负责展示它的结果。
 */
object CollectDecision {

    fun offer(pageUrl: String): CollectOffer =
        when (val analysis = LinkAnalyzer.analyze(pageUrl)) {
            is LinkAnalysis.Supported -> {
                if (analysis.site == "nhentai" || analysis.site == "pixiv") {
                    return CollectOffer.DirectDownload(
                        site = analysis.site,
                        summary = analysis.summary,
                        url = analysis.raw,
                    )
                }
                // 画集 / 标签搜索可能一次匹配几百上千张，不能像单帖那样
                // 在采集页一键入队（这里没有数量确认）。引导到下载页粘贴，
                // 那边会先预览数量再决定。
                val ref = if (analysis.site == "danbooru") {
                    DanbooruUrl.parseAny(analysis.raw)
                } else {
                    null
                }
                if (ref is DanbooruPoolRef) {
                    CollectOffer.CollectionImportable(
                        site = analysis.site,
                        summary = analysis.summary,
                        url = analysis.raw,
                        kind = CollectOffer.CollectionImportable.Kind.Pool,
                    )
                } else if (ref is DanbooruSearchRef) {
                    CollectOffer.CollectionImportable(
                        site = analysis.site,
                        summary = analysis.summary,
                        url = analysis.raw,
                        kind = CollectOffer.CollectionImportable.Kind.Search,
                    )
                } else {
                    CollectOffer.Importable(
                        site = analysis.site,
                        summary = analysis.summary,
                        url = analysis.raw,
                    )
                }
            }

            is LinkAnalysis.RecognizedButUnavailable -> CollectOffer.NoticeOnly(
                site = analysis.site,
                reason = analysis.reason,
                hint = analysis.hint,
            )

            is LinkAnalysis.Unrecognized -> CollectOffer.None
        }
}

/**
 * 地址栏的显示与输入处理。
 *
 * 也是纯函数——地址栏的截断规则很容易在真机上出洋相
 * （中间省略、长 URL 撑破标题栏），单独测比在截图里发现便宜。
 */
object CollectUrl {

    /** 去掉 scheme 与 `www.`，中间省略超长部分。 */
    fun displayable(raw: String, max: Int = 56): String {
        if (raw.isBlank()) return ""
        val stripped = raw
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
        if (stripped.length <= max) return stripped
        // 首尾都保留：用户靠域名和尾部路径认页面，中间那段最没用。
        val head = max / 2
        val tail = max - head - 1
        return stripped.take(head) + "…" + stripped.takeLast(tail)
    }

    /**
     * 用户输入 → 可加载的 URL。
     *
     * @return null 表示不是我们接受的网址（其他 scheme 一律不收，
     *   避免 `intent://`、`file://`、`javascript:` 这类东西被当成域名补上 https）。
     *
     * ## 为什么不能只看 `://`
     *
     * `javascript:alert(1)` 没有 `//`，但它有 scheme。只判断 `://` 的话
     * 会被补成 `https://javascript:alert(1)` —— 看起来人畜无害，
     * 实际上是把一个恶意字符串当网址载入。所以这里按 RFC 3986 的
     * scheme 形状判断，同时放过 `host:port` 这种常见输入。
     */
    fun normalize(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null

        val separator = text.indexOf("://")
        if (separator >= 0) {
            val scheme = text.substring(0, separator).lowercase()
            return if (scheme == "http" || scheme == "https") text else null
        }

        // 没有 `//`，但可能仍有 scheme：`javascript:`、`mailto:`、`tel:`……
        val colon = text.indexOf(':')
        if (colon > 0) {
            val head = text.substring(0, colon)
            val rest = text.substring(colon + 1)
            val schemeShaped = head[0].isLetter() &&
                head.all { it.isLetterOrDigit() || it == '+' || it == '-' }
            // `localhost:8080` 里冒号后面全是数字 → 是端口，不是 scheme。
            val looksLikePort = rest.isNotEmpty() && rest.substringBefore('/').all { it.isDigit() }
            if (schemeShaped && !looksLikePort) return null
        }

        return "https://$text"
    }

    /** 从一段任意文本（分享内容）里挖出第一个 http(s) 链接。 */
    private val LINK_IN_TEXT = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** URL 后面常跟着的标点，属于句子而不是链接。 */
    private const val TRAILING_PUNCTUATION = ".,;:!?)]}>。，、；：！？）】》」』\"'"

    /**
     * 分享进来的文本 → 可加载的 URL。
     *
     * 分享面板给的东西五花八门：`"标题\nhttps://…"`、`"看看这个 https://…"`、
     * 或者干脆只有链接。这里只负责把链接挖出来，不做站点判断
     * （那由 [LinkAnalyzer] 在页面加载后做）。
     *
     * @return null 表示这段文本里没有像链接的东西。
     */
    fun extractUrl(text: String): String? {
        val direct = LINK_IN_TEXT.find(text)?.value
            ?.trimEnd { it in TRAILING_PUNCTUATION }
            ?.takeIf { it.length > "https://".length }
        if (direct != null) return normalize(direct)

        // 兜底：有些分享只给出没有 scheme 的域名。
        // 要求「没有空白 + 带点」，否则一句普通的话也会被当成网址。
        val single = text.trim()
        if (single.isEmpty() || single.any { it.isWhitespace() } || '.' !in single) return null
        return normalize(single)
    }
}
