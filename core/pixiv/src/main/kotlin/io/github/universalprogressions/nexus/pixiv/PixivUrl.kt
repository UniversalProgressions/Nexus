package io.github.universalprogressions.nexus.pixiv

import java.net.URI
import java.net.URLDecoder

/** 单个 Pixiv illust 的引用；不把 user / novel / search 页面当作可下载作品。 */
data class PixivIllustRef(
    val illustId: Long,
    val canonicalUrl: String = "https://www.pixiv.net/artworks/$illustId",
)

object PixivUrl {

    /**
     * 支持 `/artworks/{id}`、`/en/artworks/{id}`、`/i/{id}` 和旧式
     * `/member_illust.php?mode=medium&illust_id={id}`。小说、用户页和其它路径返回 null。
     */
    fun parse(raw: String): PixivIllustRef? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "pixiv.net" && !host.endsWith(".pixiv.net")) return null

        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        if (segments.any { it.equals("novel", ignoreCase = true) || it == "novels" }) {
            return null
        }
        val id = when {
            segments.firstOrNull() == "member_illust.php" -> {
                val query = parseQuery(uri.rawQuery)
                if (query["mode"]?.lowercase() != "medium") return null
                query["illust_id"]?.toLongOrNull()
            }
            segments.isNotEmpty() && segments.first() == "i" && segments.size == 2 ->
                segments[1].toLongOrNull()
            else -> {
                val artworkIndex = segments.indexOf("artworks")
                if (artworkIndex < 0) return null
                val idIndex = artworkIndex + 1
                if (idIndex != segments.lastIndex) return null
                segments[idIndex].toLongOrNull()
            }
        } ?: return null
        if (id <= 0L) return null
        return PixivIllustRef(id)
    }

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            val key = pair.substringBefore('=', "").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val value = pair.substringAfter('=', "")
            key to runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }.toMap()
    }
}
