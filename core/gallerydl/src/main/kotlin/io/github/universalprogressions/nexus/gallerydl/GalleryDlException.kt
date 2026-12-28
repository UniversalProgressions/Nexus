package io.github.universalprogressions.nexus.gallerydl

/**
 * gallerydl 模块的错误类型。
 *
 * 本模块不吞异常，也不返回 null 表示失败 —— 失败一律抛 [GalleryDlException] 的子类，
 * 由上层（任务队列）转换成 `job.last_error`（见 docs/runtime.md「错误处理」）。
 *
 * 失败矩阵见 docs/spec/gallerydl.md §9。
 */
sealed class GalleryDlException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {

    /** URL 不是受支持的 Danbooru 单帖地址。属正常分支，不是故障。 */
    class UnsupportedUrl(val url: String) :
        GalleryDlException("Not a supported Danbooru post URL: $url")

    /** 404：帖子已被删除。标记来源失效，**不重试**。 */
    class PostNotFound(val postId: Long) :
        GalleryDlException("Danbooru post $postId not found (deleted)")

    /** 403：受限帖，需要登录 / 更高权限。提示用户，不盲目重试。 */
    class Restricted(val postId: Long) :
        GalleryDlException("Danbooru post $postId requires authentication")

    /**
     * 云服务器的标签搜索上限（项目 tag limit）。
     *
     * 例如 Member 账号最多同时搜 3 个普通标签；匿名 2 个；Gold 无限。
     * 这是账号级别限制，不是网络故障，也不应盲目重试。
     */
    class TagLimit(val limit: Int?) :
        GalleryDlException(
            "Danbooru search tag limit exceeded" +
                (limit?.let { " (max $it)" } ?: ""),
        )

    /** 429：限流。可退避重试。 */
    class RateLimited(val retryAfterSeconds: Long? = null) :
        GalleryDlException("Rate limited by Danbooru (retryAfter=${retryAfterSeconds ?: "unknown"}s)")

    /** 5xx / 网络中断：可重试。 */
    class Network(cause: Throwable? = null) :
        GalleryDlException("Network error while talking to Danbooru", cause)

    /** 响应体不是我们期望的形状（JSON 解析失败等）。通常意味着上游改了 API。 */
    class BadResponse(detail: String, cause: Throwable? = null) :
        GalleryDlException("Unexpected response from Danbooru: $detail", cause)

    /**
     * 集合（pool / 标签搜索）里没有任何可下载的帖子。
     *
     * 这不是网络故障，重试没有意义；UI 应直接告诉用户「没有找到图片」。
     */
    class EmptyResult(val kind: String) :
        GalleryDlException("No usable posts in $kind")
}
