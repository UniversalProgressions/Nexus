package io.github.universalprogressions.nexus.ehentai

sealed class EhentaiException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    class UnsupportedUrl(val url: String) :
        EhentaiException("Not a supported e-hentai/exhentai gallery URL: $url")

    class GalleryNotFound(val gid: Long) :
        EhentaiException("e-hentai gallery $gid not found")

    /** exhentai 需要登录 cookie，或登录已失效。 */
    class LoginRequired(message: String = "exhentai requires valid login cookies") :
        EhentaiException(message)

    class Blocked(message: String) : EhentaiException(message)

    class RateLimited(val retryAfterSeconds: Long? = null) :
        EhentaiException("Rate limited by e-hentai (retryAfter=${retryAfterSeconds ?: "unknown"}s)")

    class Network(cause: Throwable? = null) :
        EhentaiException("Network error while talking to e-hentai", cause)

    class BadResponse(detail: String, cause: Throwable? = null) :
        EhentaiException("Unexpected response from e-hentai: $detail", cause)
}
