package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.common.LinkAnalysis
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.nhentai.NhentaiUrl
import io.github.universalprogressions.nexus.pixiv.PixivUrl

/**
 * 判断一个链接能否用 Nexus 处理。
 *
 * ## 为什么要单独一层
 *
 * 「能不能处理」**不在解析器里**。解析器只回答「这是哪个站点的哪个作品」，
 * 而「当前版本能不能真的下载」是产品层面的状态，会随功能演进变化。
 *
 * 把两者分开：解析器保持稳定，这里只需要跟着功能进度改一处。
 *
 * ## 当前能力（2026-12-28）
 *
 * | 站点 | 状态 |
 * |---|---|
 * | **danbooru** | ✅ 完整可用：拉整棵关系树 + 下载 + 入库 |
 * | **nhentai** | ✅ 可直接下载 gallery 并入库（也可本地文件夹 + 元数据导入） |
 * | **pixiv** | ✅ 单 artwork 可入统一队列（Collected 来自 WebView Cookie） |
 *
 * > nhentai 已有直接下载（第 3 步），因此可以给真正的下载入口。
 */
object LinkAnalyzer {

    /** 分析一个剪贴板字符串。 */
    fun analyze(text: String): LinkAnalysis {
        val raw = text.trim()
        if (raw.isEmpty()) return LinkAnalysis.empty()

        val host = hostOf(raw)
            ?: return LinkAnalysis.Unrecognized(
                raw = raw,
                host = null,
                reason = "这不是一个完整的网址（缺少 https:// 开头）",
            )

        return when {
            isDanbooruHost(host) -> analyzeDanbooru(raw, host)
            isNhentaiHost(host) -> analyzeNhentai(raw, host)
            isPixivHost(host) -> analyzePixiv(raw, host)
            else -> LinkAnalysis.Unrecognized(
                raw = raw,
                host = host,
                reason = "不认识的网站：$host",
            )
        }
    }

    // ------------------------------------------------------------ 各站点

    private fun analyzeDanbooru(raw: String, host: String): LinkAnalysis {
        val ref = DanbooruUrl.parseAny(raw)
            ?: return LinkAnalysis.Unrecognized(
                raw = raw,
                host = host,
                reason = "这是 Danbooru 的链接，但不是一个可导入的地址。" +
                    "支持帖子 /posts/123、画集 /pools/123、标签搜索 /posts?tags=…。",
            )

        return when (ref) {
            is DanbooruPostRef -> LinkAnalysis.Supported(
                raw = raw,
                host = host,
                site = "danbooru",
                targetId = ref.postId.toString(),
                summary = "Danbooru 帖子 ${ref.postId}",
            )

            is DanbooruPoolRef -> LinkAnalysis.Supported(
                raw = raw,
                host = host,
                site = "danbooru",
                targetId = ref.poolId.toString(),
                summary = "Danbooru 画集 ${ref.poolId}",
            )

            is DanbooruSearchRef -> LinkAnalysis.Supported(
                raw = raw,
                host = host,
                site = "danbooru",
                targetId = ref.tags,
                summary = "Danbooru 搜索「${ref.tags}」",
            )
        }
    }

    private fun analyzeNhentai(raw: String, host: String): LinkAnalysis {
        val ref = NhentaiUrl.parse(raw)
            ?: return LinkAnalysis.Unrecognized(
                raw = raw,
                host = host,
                reason = "这是 nhentai 的链接，但不是一个画廊地址。" +
                    "需要形如 /g/123456 的页面。",
            )

        return LinkAnalysis.Supported(
            raw = raw,
            host = host,
            site = "nhentai",
            targetId = ref.galleryId.toString(),
            summary = "nhentai 画廊 ${ref.galleryId}",
        )
    }

    private fun analyzePixiv(raw: String, host: String): LinkAnalysis {
        val ref = PixivUrl.parse(raw) ?: return LinkAnalysis.RecognizedButUnavailable(
            raw = raw,
            host = host,
            site = "pixiv",
            reason = "Pixiv 这里只支持单个作品页 /artworks/{id}；作品列表、小说、用户页暂不支持。",
            hint = null,
        )
        return LinkAnalysis.Supported(
            raw = raw,
            host = host,
            site = "pixiv",
            targetId = ref.illustId.toString(),
            summary = "Pixiv 作品 ${ref.illustId}",
        )
    }

    // ------------------------------------------------------------ helper

    /**
     * 取出主机名。只接受带 scheme 的绝对 URL。
     *
     * 不引入 `java.net.URI`：它对畸形输入抛异常的时机很难预测，
     * 而这里输入完全不可控（用户剪贴板里的任何东西）。
     */
    private fun hostOf(url: String): String? {
        val withoutScheme = when {
            url.startsWith("https://", ignoreCase = true) -> url.substring(8)
            url.startsWith("http://", ignoreCase = true) -> url.substring(7)
            else -> return null
        }
        val slash = withoutScheme.indexOf('/')
        val host = if (slash < 0) withoutScheme else withoutScheme.substring(0, slash)
        if (host.isEmpty()) return null
        // 带端口的一律不认，避免 IP 直连绕过白名单
        if (host.contains(':')) return null
        return host.lowercase()
    }

    private fun isDanbooruHost(host: String): Boolean =
        DANBOORU_SUFFIXES.any { host == it || host.endsWith(".$it") }

    private fun isNhentaiHost(host: String): Boolean = host in NHENTAI_HOSTS

    private fun isPixivHost(host: String): Boolean =
        PIXIV_SUFFIXES.any { host == it || host.endsWith(".$it") }

    private val DANBOORU_SUFFIXES = listOf("donmai.us", "donmai.moe")
    private val NHENTAI_HOSTS = setOf("nhentai.net", "www.nhentai.net")
    private val PIXIV_SUFFIXES = listOf("pixiv.net")
}
