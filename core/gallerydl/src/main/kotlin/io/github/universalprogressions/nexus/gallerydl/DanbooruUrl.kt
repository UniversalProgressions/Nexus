package io.github.universalprogressions.nexus.gallerydl

/**
 * 一个已解析的 Danbooru 单帖引用。
 *
 * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py
 *
 * @param host 规范化后的主机名（小写），用于拼 API 地址。
 * @param postId 帖子 id。
 * @param originalUrl 用户传入的原始 URL，原样保留用于旁车 JSON。
 */
data class DanbooruPostRef(
    val host: String,
    val postId: Long,
    val originalUrl: String,
) {
    /** 该帖的规范页面地址，写进旁车 JSON 的 `url` 字段。 */
    val canonicalUrl: String get() = "https://$host/posts/$postId"

    /** 元数据接口地址。 */
    val apiUrl: String get() = "https://$host/posts/$postId.json"
}

/**
 * Danbooru URL 解析。
 *
 * 只支持**单帖**，不支持 tag 搜索、列表分页（见 docs/spec/gallerydl.md §1）。
 *
 * 接受的形态：
 *  - `https://danbooru.donmai.us/posts/{id}`
 *  - `https://danbooru.donmai.us/posts/{id}?...`（忽略 query/fragment）
 *  - `https://danbooru.donmai.us/post/show/{id}`
 *  - `*.donmai.us` 镜像、`donmai.moe`
 *
 * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py 的 `_match_*` 系列正则。
 */
object DanbooruUrl {

    /** 允许的主机后缀。子域名（如 `safebooru.donmai.us`）会命中。 */
    private val ALLOWED_HOST_SUFFIXES = listOf("donmai.us", "donmai.moe")

    private val POST_PATH = Regex("""^/posts/(\d+)/?$""")
    private val POST_SHOW_PATH = Regex("""^/post/show/(\d+)/?$""")

    /**
     * 解析一个 URL 字符串。
     *
     * @return 解析成功返回 [DanbooruPostRef]，不匹配任何受支持形态时返回 `null`。
     * 注意：**返回 `null` 是正常的分支**（用户可能分享了一个不支持的站点），
     * 调用方不应把它当成错误处理。
     */
    fun parse(url: String): DanbooruPostRef? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null

        val hostAndPath = stripScheme(trimmed) ?: return null
        val slash = hostAndPath.indexOf('/')
        if (slash <= 0) return null

        val host = hostAndPath.substring(0, slash).lowercase()
        if (host.contains(':')) return null // 带端口的一律不认，避免 IP 直连绕过白名单

        if (!isAllowedHost(host)) return null

        val path = stripQueryAndFragment(hostAndPath.substring(slash))

        val postId = POST_PATH.find(path)?.groupValues?.get(1)?.toLongOrNull()
            ?: POST_SHOW_PATH.find(path)?.groupValues?.get(1)?.toLongOrNull()
            ?: return null

        if (postId <= 0L) return null

        return DanbooruPostRef(host = host, postId = postId, originalUrl = trimmed)
    }

    private fun stripScheme(url: String): String? {
        val withoutScheme = when {
            url.startsWith("https://", ignoreCase = true) -> url.substring(8)
            url.startsWith("http://", ignoreCase = true) -> url.substring(7)
            else -> return null // 只接受带 scheme 的绝对 URL
        }
        return withoutScheme.ifEmpty { null }
    }

    private fun stripQueryAndFragment(path: String): String {
        var end = path.length
        val q = path.indexOf('?')
        if (q in 0 until end) end = q
        val h = path.indexOf('#')
        if (h in 0 until end) end = h
        return path.substring(0, end)
    }

    private fun isAllowedHost(host: String): Boolean =
        ALLOWED_HOST_SUFFIXES.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
}
