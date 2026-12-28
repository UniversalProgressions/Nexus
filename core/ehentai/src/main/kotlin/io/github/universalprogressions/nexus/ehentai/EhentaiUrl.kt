package io.github.universalprogressions.nexus.ehentai

enum class EhentaiHost(val baseUrl: String, private val hostNames: Set<String>) {
    E_HENTAI("https://e-hentai.org", setOf("e-hentai.org", "www.e-hentai.org")),
    EXHENTAI("https://exhentai.org", setOf("exhentai.org", "www.exhentai.org")),
    ;

    companion object {
        fun fromHost(host: String): EhentaiHost? =
            entries.firstOrNull { host.lowercase() in it.hostNames }
    }
}

/**
 * e-hentai / exhentai gallery 引用。
 *
 * 两类主机指向同一内容身份：`site = "e-hentai"`，`source_kind = "gallery"`,
 * `source_id = gid`；exhentai 只是访问路径（通常需要 cookie）。
 */
data class EhentaiRef(
    val gid: Long,
    val token: String,
    val host: EhentaiHost,
    val originalUrl: String,
) {
    val site: String get() = SITE
    val sourceKind: String get() = "gallery"
    val sourceId: String get() = gid.toString()

    val canonicalUrl: String get() = "${host.baseUrl}/g/$gid/$token/"

    /** 第 [index] 批缩略图页（0-based；`?p=1` 是第 21–40 页）。 */
    fun pageUrl(index: Int): String =
        if (index <= 0) canonicalUrl else "$canonicalUrl?p=$index"

    companion object {
        const val SITE = "e-hentai"
    }
}

object EhentaiUrl {
    private val galleryPath = Regex("""^/g/(\d+)/([A-Za-z0-9]+)/?$""")

    fun parse(input: String): EhentaiRef? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val withoutScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
            else -> return null
        }
        val slash = withoutScheme.indexOf('/')
        if (slash <= 0) return null
        val host = withoutScheme.substring(0, slash)
        if (host.contains(':')) return null
        val resolvedHost = EhentaiHost.fromHost(host) ?: return null
        val rawPath = withoutScheme.substring(slash).substringBefore('?').substringBefore('#')
        val match = galleryPath.matchEntire(rawPath) ?: return null
        val gid = match.groupValues[1].toLongOrNull() ?: return null
        val token = match.groupValues[2]
        return EhentaiRef(gid, token, resolvedHost, trimmed)
    }
}
