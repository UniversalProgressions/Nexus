package io.github.universalprogressions.nexus.nhentai

/**
 * 一个已解析的 nhentai gallery 引用。
 *
 * 行为依据：repos/nhentai/src/api.ts 的 `fetchDoujin` 与 `doujin.ts` 的 `url` 构造。
 *
 * @param galleryId gallery id（`/g/:id` 里的数字）。
 */
data class NhentaiRef(
    val galleryId: Long,
    val originalUrl: String,
) {
    /** 规范页面地址。 */
    val canonicalUrl: String get() = "https://nhentai.net/g/$galleryId"

    /** 元数据接口地址。 */
    val apiUrl: String get() = "${NhentaiUrl.API_ROOT}/gallery/$galleryId"
}

/**
 * nhentai URL 解析。
 *
 * 接受的形态（行为依据：repos/nhentai/src/constants.ts 的 `HOST_URL`，
 * 以及站点实际路由）：
 *
 * - `https://nhentai.net/g/{id}`
 * - `https://nhentai.net/g/{id}/`（末尾斜杠）
 * - `https://nhentai.net/g/{id}/{slug}/`（带标题 slug）
 * - 旧式 `https://nhentai.net/g/{id}/1/`（带页码）
 *
 * 忽略 query 与 fragment。
 */
object NhentaiUrl {

    /** 站点根。对应参考实现的 `HOST_URL`。 */
    const val HOST = "https://nhentai.net"

    /** 图片服务器。对应 `IMAGE_URL`。 */
    const val IMAGE_HOST = "https://i.nhentai.net"

    /** 缩略图服务器。对应 `THUMBS_URL`。 */
    const val THUMBS_HOST = "https://t.nhentai.net"

    /** API 根。对应 `API_URL = HOST + '/api'`。 */
    const val API_ROOT = "$HOST/api"

    /** 允许的主机。nhentai 没有官方镜像白名单，只接受自身域名。 */
    private val ALLOWED_HOSTS = setOf("nhentai.net", "www.nhentai.net")

    /** `/g/{id}` 后面可能跟 slug 或页码，都忽略。 */
    private val GALLERY_PATH = Regex("""^/g/(\d+)(?:/[^/]*)*/?$""")

    /**
     * 解析一个 URL。
     *
     * 返回 `null` 是**正常分支** —— 用户可能粘贴了不支持的链接。
     */
    fun parse(url: String): NhentaiRef? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null

        val withoutScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
            else -> return null
        }

        val slash = withoutScheme.indexOf('/')
        if (slash <= 0) return null

        val host = withoutScheme.substring(0, slash).lowercase()
        if (host.contains(':')) return null // 带端口一律不认，避免 IP 直连绕过白名单
        if (host !in ALLOWED_HOSTS) return null

        val path = stripQueryAndFragment(withoutScheme.substring(slash))
        val galleryId = GALLERY_PATH.find(path)?.groupValues?.get(1)?.toLongOrNull()
            ?: return null

        if (galleryId <= 0L) return null

        return NhentaiRef(galleryId = galleryId, originalUrl = trimmed)
    }

    private fun stripQueryAndFragment(path: String): String {
        var end = path.length
        val q = path.indexOf('?')
        if (q in 0 until end) end = q
        val h = path.indexOf('#')
        if (h in 0 until end) end = h
        return path.substring(0, end)
    }
}
