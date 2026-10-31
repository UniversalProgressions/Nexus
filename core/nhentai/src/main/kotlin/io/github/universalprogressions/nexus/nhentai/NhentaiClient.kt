package io.github.universalprogressions.nexus.nhentai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * nhentai API 客户端。
 *
 * 行为参考 https://github.com/DiamondMiner88/nhentai （MIT），用 Kotlin 独立重写。
 * 当前**只实现单个 gallery 的元数据获取**。
 *
 * ## 未实现
 *
 * 参考实现里还有搜索、随机、评论、相关推荐、FlareSolverr 代理、黑名单过滤。
 * 我们还没用到，所以不做 —— 需要时按需再加。
 *
 * ## 错误处理
 *
 * 参考实现把所有 API 错误塞进一个 `nhentaiAPIError`。我们按可恢复性分类型：
 * 404 不重试（gallery 被删）、429 退避重试、5xx 退避重试。
 *
 * @param httpClient 外部注入，便于单测与复用连接池。
 * @param minIntervalMillis 两次请求之间的最小间隔。nhentai 没有公开限流文档，
 *   默认 1 秒属于保守选择。
 */
class NhentaiClient(
    private val httpClient: OkHttpClient,
    private val minIntervalMillis: Long = 1_000L,
    private val maxRetries: Int = 3,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val throttle = Mutex()
    private var lastRequestAt: Long = 0L

    /**
     * 取一个 gallery 的元数据。
     *
     * @throws NhentaiException 见各子类型。
     */
    suspend fun fetchGallery(ref: NhentaiRef): NhentaiGallery {
        val body = get(ref.apiUrl)

        val dto = try {
            json.decodeFromString<NhentaiGalleryDto>(body)
        } catch (e: Exception) {
            throw NhentaiException.BadResponse("failed to parse gallery JSON", e)
        }

        return dto.toDomain()
    }

    /**
     * 打开一张图的下载流。调用方负责 close。
     *
     * 单独暴露流而不是 `ByteArray`，让上层可以用 `.part` + Range 续传。
     */
    suspend fun openImage(url: String): Response {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", NhentaiUrl.HOST + "/")
            .build()
        return execute(request)
    }

    // ------------------------------------------------------------------ http

    private suspend fun get(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        execute(request).use { response ->
            return response.body?.string()
                ?: throw NhentaiException.BadResponse("empty body")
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
                throw NhentaiException.Network(e)
            }

            when {
                response.isSuccessful -> return@withContext response

                response.code == 404 -> {
                    response.close()
                    throw NhentaiException.GalleryNotFound(galleryIdOf(request))
                }

                // nhentai 会用 403 表示 Cloudflare 挑战；重试没用
                response.code == 403 || response.code == 401 -> {
                    val code = response.code
                    response.close()
                    throw NhentaiException.Blocked("HTTP $code — likely a Cloudflare challenge")
                }

                response.code == 429 -> {
                    val retryAfter = response.headers["Retry-After"]?.toLongOrNull()
                    response.close()
                    if (attempt++ < maxRetries) {
                        delay(retryAfter?.times(1_000) ?: backoffMillis(attempt))
                        continue
                    }
                    throw NhentaiException.RateLimited(retryAfter)
                }

                response.code in 500..599 -> {
                    val code = response.code
                    response.close()
                    if (attempt++ < maxRetries) {
                        delay(backoffMillis(attempt))
                        continue
                    }
                    throw NhentaiException.Network(IOException("server error $code"))
                }

                else -> {
                    val code = response.code
                    response.close()
                    throw NhentaiException.BadResponse("HTTP $code")
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    private fun galleryIdOf(request: Request): Long =
        request.url.pathSegments.lastOrNull()?.toLongOrNull() ?: 0L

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
        /**
         * 固定 UA。参考实现没设 UA，但 nhentai 对无 UA 的请求更严格，
         * 显式声明对我们更稳。
         */
        const val USER_AGENT = "Nexus/0.1 (+https://github.com/UniversalProgressions/nexus)"
    }
}

// ------------------------------------------------------------------ 映射

/**
 * DTO → 领域模型。
 *
 * 图片 URL 的构造规则来自 repos/nhentai/src/image.ts：
 *
 * ```
 * 页面：  {IMAGE_URL}/galleries/{mediaId}/{page}.{ext}
 * 封面：  {THUMBS_URL}/galleries/{mediaId}/cover.{ext}
 * 缩略图： {THUMBS_URL}/galleries/{mediaId}/thumb.{ext}
 * ```
 *
 * 注意 `mediaId` **不是** `galleryId`，两者不同 —— 这是最容易踩的坑。
 */
internal fun NhentaiGalleryDto.toDomain(): NhentaiGallery {
    val media = mediaId

    val pageList = images.pages.mapIndexed { index, raw ->
        val ext = extensionFor(raw.t)
        val pageNumber = index + 1
        NhentaiPage(
            pageNumber = pageNumber,
            image = NhentaiImage(
                url = "${NhentaiUrl.IMAGE_HOST}/galleries/$media/$pageNumber.$ext",
                extension = ext,
                width = raw.w,
                height = raw.h,
            ),
        )
    }

    val coverExt = extensionFor(images.cover.t)
    val cover = NhentaiImage(
        url = "${NhentaiUrl.THUMBS_HOST}/galleries/$media/cover.$coverExt",
        extension = coverExt,
        width = images.cover.w,
        height = images.cover.h,
    )

    val thumbExt = extensionFor(images.thumbnail.t)
    val thumbnail = NhentaiImage(
        url = "${NhentaiUrl.THUMBS_HOST}/galleries/$media/thumb.$thumbExt",
        extension = thumbExt,
        width = images.thumbnail.w,
        height = images.thumbnail.h,
    )

    return NhentaiGallery(
        galleryId = id,
        mediaId = media,
        titles = NhentaiTitles(
            english = title.english,
            japanese = title.japanese,
            pretty = title.pretty,
        ),
        pages = pageList,
        cover = cover,
        thumbnail = thumbnail,
        scanlator = scanlator.ifBlank { null },
        uploadDateEpochSeconds = uploadDate,
        numPages = numPages,
        numFavorites = numFavorites,
        tags = tags.map { raw ->
            NhentaiTag(
                id = raw.id,
                name = raw.name,
                category = mapTagCategory(raw.type),
                count = raw.count,
                rawType = raw.type,
            )
        },
    )
}
