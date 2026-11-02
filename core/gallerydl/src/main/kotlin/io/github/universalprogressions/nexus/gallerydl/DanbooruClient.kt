package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Danbooru 单帖 API 客户端。
 *
 * 只做两件事：取元数据、取文件流。不做扫描、不做入库、不写盘 ——
 * 写盘和入库由上层负责（见 docs/spec/ingest.md §7）。
 *
 * ## 限流
 * 默认 1 req/s（spec §4）。所有请求共享一把 [Mutex] 做节流，
 * 因此同一个 client 实例内的并发会被串行化。
 *
 * ## 认证
 * 受限标签需要 HTTP Basic：用户名 + API key。凭据由调用方注入，
 * **本类不负责持久化，也不写日志**（spec §4）。
 *
 * @param httpClient 外部注入，便于单测（MockWebServer）和复用连接池。
 * @param authorization 预先算好的 `Authorization` 头值（见 [basicAuth]）；null 表示匿名访问。
 * @param minIntervalMillis 两次请求之间的最小间隔。
 */
class DanbooruClient(
    private val httpClient: OkHttpClient,
    private val authorization: String? = null,
    private val minIntervalMillis: Long = 1_000L,
    private val maxRetries: Int = 3,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val throttle = Mutex()
    private var lastRequestAt: Long = 0L

    /** 取单帖元数据。 */
    suspend fun fetchPost(ref: DanbooruPostRef): DanbooruPostDto = decodePost(get(ref.apiUrl))

    /** 按 id 取单个 post。关系树遍历时用（手里只有 id，没有 URL）。 */
    suspend fun fetchPost(postId: Long, siteRoot: String = DEFAULT_SITE_ROOT): DanbooruPostDto =
        decodePost(get("${siteRoot.trimEnd('/')}/posts/$postId.json"))

    /**
     * 取一个 post 的**全部直接子帖**，自动翻页。
     *
     * 用搜索接口：`GET /posts.json?tags=parent:{id}`。
     *
     * ## ⚠️ 接口会多返回自己
     *
     * 实测（2026-11-01）：`?tags=parent:12175617` 返回 4 条，
     * **其中包含 `12175617` 自己**（它的 `parent_id` 是 null）。
     * 这是 Danbooru 搜索索引的行为，不是我们的 bug。
     *
     * 所以这里**必须过滤** `parentId == postId` 的条目 ——
     * 不过滤也能跑（上面有 `visited` 与 `LinkedHashMap` 两道保护），
     * 但那是靠巧合，不是靠设计。
     *
     * ## 调用方务必先看 `hasChildren`
     *
     * 叶子节点占绝大多数。`hasChildren == false` 时直接跳过，
     * 一个子帖也不必拉 —— 这能省掉大部分请求（§13.1）。
     *
     * @param limit 单页上限。Danbooru 匿名最多 200。
     */
    suspend fun fetchAllChildren(
        postId: Long,
        siteRoot: String = DEFAULT_SITE_ROOT,
        limit: Int = MAX_PAGE_SIZE,
    ): List<DanbooruPostDto> {
        val all = mutableListOf<DanbooruPostDto>()
        var page = 1
        while (true) {
            val url = buildString {
                append(siteRoot.trimEnd('/'))
                append("/posts.json?tags=parent:").append(postId)
                append("&limit=").append(limit)
                append("&page=").append(page)
            }
            val batch = try {
                json.decodeFromString<List<DanbooruPostDto>>(get(url))
            } catch (e: Exception) {
                throw GalleryDlException.BadResponse("failed to parse posts list JSON", e)
            }
            all += batch
            // 拿到的不足一页 → 已经到底
            if (batch.size < limit) break
            page++
            // 防御：服务端分页异常时不要无限循环
            if (page > MAX_PAGES) break
        }

        // 去掉接口多带出来的「自己」。
        // 严格来说还应该校验 parentId == postId，但那会误删
        // 数据不一致（parent 指向别的 id）的真实子帖；
        // 只按 id 相等剔除最安全。
        return all.filter { it.id != postId }
    }

    private fun decodePost(body: String): DanbooruPostDto = try {
        json.decodeFromString<DanbooruPostDto>(body)
    } catch (e: Exception) {
        throw GalleryDlException.BadResponse("failed to parse post JSON", e)
    }


    /**
     * 打开文件下载流。调用方负责 close。
     *
     * 单独暴露流而不是 `ByteArray`，是为了让上层可以用 `.part` + Range 续传（spec §5）。
     */
    suspend fun openDownload(url: String): Response {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .apply { authorization?.let { header("Authorization", it) } }
            .build()

        return execute(request)
    }

    private suspend fun get(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .apply { authorization?.let { header("Authorization", it) } }
            .build()

        execute(request).use { response ->
            return response.body?.string()
                ?: throw GalleryDlException.BadResponse("empty body")
        }
    }

    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            awaitThrottle()
            val response = try {
                httpClient.newCall(request).execute()
            } catch (e: IOException) {
                if (attempt++ < maxRetries) {
                    delay(backoffMillis(attempt))
                    continue
                }
                throw GalleryDlException.Network(e)
            }

            when {
                response.isSuccessful -> return@withContext response

                response.code == 404 -> {
                    response.close()
                    val postId = request.url.pathSegments.lastOrNull()
                        ?.removeSuffix(".json")
                        ?.toLongOrNull() ?: 0L
                    throw GalleryDlException.PostNotFound(postId)
                }

                response.code == 403 || response.code == 401 -> {
                    response.close()
                    val postId = request.url.pathSegments.lastOrNull()
                        ?.removeSuffix(".json")
                        ?.toLongOrNull() ?: 0L
                    throw GalleryDlException.Restricted(postId)
                }

                response.code == 429 -> {
                    val retryAfter = response.headers["Retry-After"]?.toLongOrNull()
                    response.close()
                    if (attempt++ < maxRetries) {
                        delay(retryAfter?.times(1_000) ?: backoffMillis(attempt))
                        continue
                    }
                    throw GalleryDlException.RateLimited(retryAfter)
                }

                response.code in 500..599 -> {
                    response.close()
                    if (attempt++ < maxRetries) {
                        delay(backoffMillis(attempt))
                        continue
                    }
                    throw GalleryDlException.Network(
                        IOException("server error ${response.code}"),
                    )
                }

                else -> {
                    val code = response.code
                    response.close()
                    throw GalleryDlException.BadResponse("HTTP $code")
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    private suspend fun awaitThrottle() {
        throttle.withLock {
            val elapsed = System.currentTimeMillis() - lastRequestAt
            if (elapsed < minIntervalMillis) {
                delay(minIntervalMillis - elapsed)
            }
            lastRequestAt = System.currentTimeMillis()
        }
    }

    private fun backoffMillis(attempt: Int): Long =
        (1L shl (attempt - 1).coerceIn(0, 5)) * 500L

    companion object {
        /** 固定 UA（spec §4）。上游 gallery-dl 也固定 UA。 */
        const val USER_AGENT = "Nexus/0.1 (+https://github.com/UniversalProgressions/nexus)"

        /** 默认站点根。只给“按 id 取帖”的便捷重载用。 */
        const val DEFAULT_SITE_ROOT = "https://danbooru.donmai.us"

        /** 单页上限。Danbooru 匿名最多 200。 */
        const val MAX_PAGE_SIZE = 200

        /**
         * 翻页上限（防御用）。
         *
         * 200 × 50 = 10000 个子帖，远超任何真实案例。
         * 真的到了这个量，说明服务端分页行为异常，应该停下来而不是无限循环。
         */
        const val MAX_PAGES = 50

        /**
         * 生成 Danbooru 需要的 HTTP Basic 头值。
         *
         * 注意：OkHttp 5 里 `Credentials` 已不是类型，只能直接用 Java 的
         * [okhttp3.Credentials.basic] 静态方法拿到字符串。
         */
        fun basicAuth(login: String, apiKey: String): String =
            Credentials.basic(login, apiKey)
    }
}
