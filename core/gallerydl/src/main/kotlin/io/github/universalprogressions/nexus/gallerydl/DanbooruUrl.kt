package io.github.universalprogressions.nexus.gallerydl

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 一个已解析的 Danbooru 引用。
 *
 * 三种形态：单帖、画集（pool）、标签搜索。
 *
 * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py
 * （`DanbooruTagExtractor` / `DanbooruPoolExtractor`）。
 */
sealed interface DanbooruRef {
    /** 规范化后的主机名（小写）。 */
    val host: String

    /** 用户传入的原始 URL，原样保留。 */
    val originalUrl: String

    /** 用户传入 URL 的 scheme，`https` 或 `http`。 */
    val scheme: String

    /** 站点根，用于把 API 返回的相对 `file_url` 解析成绝对地址。 */
    val siteRoot: String get() = "$scheme://$host"
}

/**
 * 单帖引用。
 *
 * @param postId 帖子 id。
 */
data class DanbooruPostRef(
    override val host: String,
    val postId: Long,
    override val originalUrl: String,
    override val scheme: String = "https",
) : DanbooruRef {
    override val siteRoot: String get() = "$scheme://$host"

    /** 该帖的规范页面地址，写进旁车 JSON 的 `url` 字段。 */
    val canonicalUrl: String get() = "$siteRoot/posts/$postId"

    /** 元数据接口地址。 */
    val apiUrl: String get() = "$siteRoot/posts/$postId.json"
}

/**
 * 画集（pool）引用。
 *
 * pool 是站点上**有顺序的策展集合**，一张 post 可以同时属于多个 pool。
 * 用户明确贴一个 pool 链接时，才按 pool 的 `post_ids` 顺序导入 ——
 * 这与「导入一个帖子时不自动带出它所属的 pool」并不矛盾。
 */
data class DanbooruPoolRef(
    override val host: String,
    val poolId: Long,
    override val originalUrl: String,
    override val scheme: String = "https",
) : DanbooruRef {
    override val siteRoot: String get() = "$scheme://$host"

    val canonicalUrl: String get() = "$siteRoot/pools/$poolId"

    val apiUrl: String get() = "$siteRoot/pools/$poolId.json"
}

/**
 * 标签搜索引用。
 *
 * [tags] 是**已解码**的搜索串（如 `linear_71`、`linear_71 solo`、`-comic`），
 * 直接交给 `/posts.json?tags=…`。
 */
data class DanbooruSearchRef(
    override val host: String,
    val tags: String,
    override val originalUrl: String,
    override val scheme: String = "https",
) : DanbooruRef {
    override val siteRoot: String get() = "$scheme://$host"

    /** 可读标签，给 UI / 错误信息用。 */
    val label: String get() = "tags: $tags"

    val canonicalUrl: String
        get() = "$siteRoot/posts?tags=" + URLEncoder.encode(tags, "UTF-8")
}

/**
 * Danbooru URL 解析。
 *
 * 接受的形态：
 *  - `https://danbooru.donmai.us/posts/{id}`
 *  - `https://danbooru.donmai.us/post/show/{id}`
 *  - `https://danbooru.donmai.us/pools/{id}` / `/pool/show/{id}`
 *  - `https://danbooru.donmai.us/posts?tags={query}`（忽略 `page` / `limit` 等参数）
 *  - `*.donmai.us` 镜像、`donmai.moe`
 *
 * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py 的 `_match_*` 系列正则。
 */
object DanbooruUrl {

    /** 允许的主机后缀。子域名（如 `safebooru.donmai.us`）会命中。 */
    private val ALLOWED_HOST_SUFFIXES = listOf("donmai.us", "donmai.moe")

    private val POST_PATH = Regex("""^/posts/(\d+)/?$""")
    private val POST_SHOW_PATH = Regex("""^/post/show/(\d+)/?$""")
    private val POOL_PATH = Regex("""^/pools/(\d+)/?$""")
    private val POOL_SHOW_PATH = Regex("""^/pool/show/(\d+)/?$""")
    private val SEARCH_PATH = Regex("""^/posts/?$""")

    /**
     * 只解析单帖；保留给只关心帖子的老调用方。
     */
    fun parse(url: String): DanbooruPostRef? = parseAny(url) as? DanbooruPostRef

    /**
     * 解析任意受支持的 Danbooru 引用。
     *
     * @return 解析成功返回 [DanbooruRef]，不匹配任何受支持形态时返回 `null`。
     * 注意：**返回 `null` 是正常的分支**（用户可能分享了一个不支持的站点），
     * 调用方不应把它当成错误处理。
     */
    fun parseAny(url: String): DanbooruRef? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null

        val (scheme, hostAndPath) = stripScheme(trimmed) ?: return null
        if (hostAndPath.isEmpty()) return null
        val slash = hostAndPath.indexOf('/')
        if (slash <= 0) return null

        val host = hostAndPath.substring(0, slash).lowercase()
        if (host.contains(':')) return null // 带端口的一律不认，避免 IP 直连绕过白名单

        if (!isAllowedHost(host)) return null

        val pathAndQuery = hostAndPath.substring(slash)
        val path = pathBeforeQuery(pathAndQuery)

        POST_PATH.find(path)?.groupValues?.get(1)?.toLongOrNull()?.let { postId ->
            if (postId > 0L) {
                return DanbooruPostRef(
                    host = host,
                    postId = postId,
                    originalUrl = trimmed,
                    scheme = scheme,
                )
            }
        }
        POST_SHOW_PATH.find(path)?.groupValues?.get(1)?.toLongOrNull()?.let { postId ->
            if (postId > 0L) {
                return DanbooruPostRef(
                    host = host,
                    postId = postId,
                    originalUrl = trimmed,
                    scheme = scheme,
                )
            }
        }

        val poolId = POOL_PATH.find(path)?.groupValues?.get(1)?.toLongOrNull()
            ?: POOL_SHOW_PATH.find(path)?.groupValues?.get(1)?.toLongOrNull()
        if (poolId != null && poolId > 0L) {
            return DanbooruPoolRef(
                host = host,
                poolId = poolId,
                originalUrl = trimmed,
                scheme = scheme,
            )
        }

        if (SEARCH_PATH.matches(path)) {
            val tags = tagsOf(queryAfter(pathAndQuery)) ?: return null
            if (tags.isBlank()) return null
            return DanbooruSearchRef(
                host = host,
                tags = tags,
                originalUrl = trimmed,
                scheme = scheme,
            )
        }

        return null
    }

    /** 给 UI / 任务卡片用的短标签。 */
    fun labelOf(ref: DanbooruRef): String = when (ref) {
        is DanbooruPostRef -> "post ${ref.postId}"
        is DanbooruPoolRef -> "pool ${ref.poolId}"
        is DanbooruSearchRef -> ref.label
    }

    /**
     * 从 query 里取 `tags` 参数并解码。
     *
     * 支持 `?tags=a+b`、`?tags=a%20b`、`?tags=a%2Cb`，以及多个 `tags=`（按空格拼接）。
     */
    private fun tagsOf(query: String?): String? {
        if (query.isNullOrBlank()) return null
        val values = query.split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val key = decode(part.substring(0, eq)) ?: return@mapNotNull null
            if (key != "tags") return@mapNotNull null
            decode(part.substring(eq + 1))
        }
        if (values.isEmpty()) return null
        return values.joinToString(" ").trim()
    }

    private fun decode(raw: String): String? =
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()

    /** 剥掉 scheme，返回 (scheme, 剩余部分)。 */
    private fun stripScheme(url: String): Pair<String, String>? = when {
        url.startsWith("https://", ignoreCase = true) -> "https" to url.substring(8)
        url.startsWith("http://", ignoreCase = true) -> "http" to url.substring(7)
        else -> null // 只接受带 scheme 的绝对 URL
    }

    private fun pathBeforeQuery(pathAndQuery: String): String {
        var end = pathAndQuery.length
        val q = pathAndQuery.indexOf('?')
        if (q in 0 until end) end = q
        val h = pathAndQuery.indexOf('#')
        if (h in 0 until end) end = h
        return pathAndQuery.substring(0, end)
    }

    private fun queryAfter(pathAndQuery: String): String? {
        val q = pathAndQuery.indexOf('?')
        if (q < 0 || q == pathAndQuery.length - 1) return null
        val h = pathAndQuery.indexOf('#', q)
        return pathAndQuery.substring(q + 1, if (h >= 0) h else pathAndQuery.length)
    }

    private fun isAllowedHost(host: String): Boolean =
        ALLOWED_HOST_SUFFIXES.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
}
