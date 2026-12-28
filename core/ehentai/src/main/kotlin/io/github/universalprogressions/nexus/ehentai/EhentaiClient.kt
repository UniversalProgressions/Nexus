package io.github.universalprogressions.nexus.ehentai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * e-hentai / exhentai 元数据客户端（第 4 步）。
 *
 * 只抓 gallery HTML 并解析；不下载图片。exhentai 的登录通过调用方注入
 * [cookieProvider]（例如 Android Keystore 加密保存的 cookie 串），不写入日志。
 */
class EhentaiClient(
    private val httpClient: OkHttpClient,
    private val cookieProvider: () -> String? = { null },
    private val minIntervalMillis: Long = 1_000L,
    private val maxRetries: Int = 3,
    private val clock: () -> Long = System::currentTimeMillis,
    private val baseUrlForHost: (EhentaiHost) -> String = { it.baseUrl },
) {
    private val throttle = Mutex()
    private var lastRequestAt: Long = 0L

    /** 抓一个 gallery 的完整元数据与所有缩略图页。 */
    suspend fun fetchGallery(ref: EhentaiRef): EhentaiGallery {
        val first = parseOrThrow(get(pageUrl(ref, 0)), ref)
        val pages = LinkedHashMap<Int, EhentaiPage>()
        first.pages.forEach { pages[it.index] = it }
        val target = first.pageCount.coerceAtLeast(first.pages.size)

        var batchIndex = 1
        while (pages.size < target && batchIndex <= MAX_BATCHES) {
            val batch = parseOrThrow(get(pageUrl(ref, batchIndex)), ref)
            if (batch.pages.isEmpty()) break
            val before = pages.size
            batch.pages.forEach { pages.putIfAbsent(it.index, it) }
            if (pages.size == before) break
            batchIndex++
        }
        return EhentaiGallery(
            gid = ref.gid,
            token = ref.token,
            url = ref.canonicalUrl,
            title = first.title,
            titleJapanese = first.titleJapanese,
            pageCount = target,
            pages = pages.values.sortedBy { it.index },
            tags = first.tags,
            fileSize = first.fileSize,
            category = first.category,
            uploader = first.uploader,
            fetchedAt = clock(),
        )
    }

    /** 取单页 HTML 的显示图 URL（不下载图片）。 */
    suspend fun fetchPageImage(page: EhentaiPage): EhentaiPageImage {
        val html = get(page.url)
        return try {
            EhentaiHtml.parsePage(html, page)
        } catch (e: EhentaiException.BadResponse) {
            if (page.url.startsWith("https://exhentai.org/", ignoreCase = true)) {
                throw EhentaiException.LoginRequired("exhentai 页面图片需要登录 cookies 或登录已失效")
            }
            throw e
        }
    }

    /**
     * 打开图片字节流（调用方 close）。
     *
     * 图片 CDN/hath 不需要 cookie；这里**不附带 Cookie**，避免把登录凭据发给旁站。
     */
    suspend fun openImage(url: String): Response {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://e-hentai.org/")
            .build()
        return execute(request)
    }

    private fun pageUrl(ref: EhentaiRef, index: Int): String {
        val base = baseUrlForHost(ref.host).trimEnd('/')
        val path = "$base/g/${ref.gid}/${ref.token}/"
        return if (index <= 0) path else "$path?p=$index"
    }

    private fun parseOrThrow(html: String, ref: EhentaiRef): EhentaiHtml.Snapshot =
        try {
            EhentaiHtml.parse(html, ref)
        } catch (e: EhentaiException.BadResponse) {
            if (ref.host == EhentaiHost.EXHENTAI) {
                throw EhentaiException.LoginRequired(
                    "exhentai 页面没有 gallery 信息，可能需要登录 cookies 或 cookies 已失效",
                )
            }
            throw e
        }

    private suspend fun get(url: String): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
        cookieProvider()?.trim()?.takeIf { it.isNotEmpty() }?.let { cookie ->
            builder.header("Cookie", cookie.replace("\r", "").replace("\n", ""))
        }
        return execute(builder.build()).use { response ->
            response.body?.string() ?: throw EhentaiException.BadResponse("empty body")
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
                throw EhentaiException.Network(e)
            }
            when {
                response.isSuccessful -> return@withContext response

                response.code == 404 || response.code == 410 -> {
                    response.close()
                    throw EhentaiException.GalleryNotFound(gidOf(request))
                }

                response.code == 401 || response.code == 403 -> {
                    val code = response.code
                    response.close()
                    throw EhentaiException.Blocked("HTTP $code — login required or access blocked")
                }

                response.code == 429 -> {
                    val retryAfter = response.headers["Retry-After"]?.toLongOrNull()
                    response.close()
                    if (attempt++ < maxRetries) {
                        delay(retryAfter?.times(1_000) ?: backoffMillis(attempt))
                        continue
                    }
                    throw EhentaiException.RateLimited(retryAfter)
                }

                response.code in 500..599 -> {
                    val code = response.code
                    response.close()
                    if (attempt++ < maxRetries) {
                        delay(backoffMillis(attempt))
                        continue
                    }
                    throw EhentaiException.Network(IOException("server error $code"))
                }

                else -> {
                    val code = response.code
                    response.close()
                    throw EhentaiException.BadResponse("HTTP $code")
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    private fun gidOf(request: Request): Long =
        request.url.pathSegments.getOrNull(1)?.toLongOrNull() ?: 0L

    private suspend fun awaitThrottle() {
        throttle.withLock {
            val elapsed = System.currentTimeMillis() - lastRequestAt
            if (elapsed < minIntervalMillis) delay(minIntervalMillis - elapsed)
            lastRequestAt = System.currentTimeMillis()
        }
    }

    private fun backoffMillis(attempt: Int): Long =
        (1L shl (attempt - 1).coerceIn(0, 5)) * 500L

    companion object {
        const val USER_AGENT =
            "Nexus/0.1 (+https://github.com/UniversalProgressions/nexus)"
        private const val MAX_BATCHES = 2_000
    }
}
