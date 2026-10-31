package io.github.universalprogressions.nexus.nhentai

/**
 * nhentai 客户端的错误类型。
 *
 * 参考实现（repos/nhentai/src/api.ts）把所有 API 错误塞进一个
 * `nhentaiAPIError`，调用方只能去读 `response` 字段自己判断。
 * 这里按**可恢复性**分类型 —— 任务队列需要靠这个决定重试策略。
 */
sealed class NhentaiException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {

    /** URL 不是受支持的 nhentai gallery 地址。属正常分支，不是故障。 */
    class UnsupportedUrl(val url: String) :
        NhentaiException("Not a supported nhentai gallery URL: $url")

    /** 404：gallery 不存在或已删除。**不重试**。 */
    class GalleryNotFound(val galleryId: Long) :
        NhentaiException("nhentai gallery $galleryId not found")

    /**
     * 被 Cloudflare 挑战挡住（401/403）。
     *
     * 参考实现为此提供了 FlareSolverr 代理方案，我们**未实现**。
     * 遇到它只能提示用户稍后重试或换网络。
     */
    class Blocked(message: String) : NhentaiException(message)

    /** 429：限流。可退避重试。 */
    class RateLimited(val retryAfterSeconds: Long? = null) :
        NhentaiException("Rate limited by nhentai (retryAfter=${retryAfterSeconds ?: "unknown"}s)")

    /** 5xx 或网络中断：可重试。 */
    class Network(cause: Throwable? = null) :
        NhentaiException("Network error while talking to nhentai", cause)

    /** 响应不是期望的形状（JSON 解析失败、图片类型未知）。通常意味着上游变了。 */
    class BadResponse(detail: String, cause: Throwable? = null) :
        NhentaiException("Unexpected response from nhentai: $detail", cause)
}
