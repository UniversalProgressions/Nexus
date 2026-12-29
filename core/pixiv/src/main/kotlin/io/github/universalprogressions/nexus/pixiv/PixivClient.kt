package io.github.universalprogressions.nexus.pixiv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

sealed class PixivException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class LoginRequired(message: String = "Pixiv 需要登录后才能访问") : PixivException(message)
    class NotFound(val illustId: Long? = null) : PixivException("Pixiv 作品不存在或已被删除")
    class RateLimited : PixivException("Pixiv 请求太频繁，请稍后再试")
    class Network(cause: Throwable) : PixivException("网络错误：${cause.message}", cause)
    class BadResponse(message: String, cause: Throwable? = null) : PixivException(message, cause)
    class Unavailable(message: String) : PixivException(message)
    class UnsupportedKind(val kind: String) : PixivException("Pixiv $kind 不支持")
    class MissingOriginal(val pageIndex: Int) :
        PixivException("Pixiv 第 ${pageIndex + 1} 页没有 original 图片")
    class PageCountMismatch(val expected: Int, val actual: Int) :
        PixivException("Pixiv 页数不一致：metadata=$expected，pages=$actual")
}

/**
 * Pixiv 网页 Ajax 客户端（不登录 App API / OAuth）。
 *
 * Cookie 由调用方动态提供，只进入请求头，不写日志、数据库或 sidecar；Cookie 缺失
 * 时仍可请求公开作品。所有图片下载都只接受 `/pages` 返回的 `urls.original`。
 */
class PixivClient(
    private val httpClient: OkHttpClient,
    private val cookieProvider: () -> String? = { null },
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val userAgent: String = DEFAULT_USER_AGENT,
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun fetchIllust(id: Long): PixivIllust {
        val body = fetchBody("${baseUrl.trimEnd('/')}/ajax/illust/$id") as? JsonObject
            ?: throw PixivException.BadResponse("Pixiv illust body 不是对象")
        val illustType = body.int("illustType") ?: 0
        if (illustType == 2) throw PixivException.UnsupportedKind("ugoira")
        val descriptionHtml = body.text("description") ?: body.text("illustComment").orEmpty()
        val tagRoot = body["tags"] as? JsonObject
        val tags = (tagRoot?.get("tags") as? JsonArray)?.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj.text("tag") ?: return@mapNotNull null
            PixivTag(name = name, translatedName = obj.text("translation"))
        }.orEmpty()
        return PixivIllust(
            id = body.text("illustId")?.toLongOrNull() ?: body.text("id")?.toLongOrNull() ?: id,
            illustType = illustType,
            title = body.text("illustTitle") ?: body.text("title").orEmpty(),
            descriptionHtml = descriptionHtml,
            descriptionText = PixivHtml.toPlainText(descriptionHtml),
            tags = tags,
            userId = body.text("userId").orEmpty(),
            userName = body.text("userName").orEmpty(),
            userAccount = body.text("userAccount").orEmpty(),
            createDate = body.text("createDate").orEmpty(),
            uploadDate = body.text("uploadDate").orEmpty(),
            reuploadDate = body.text("reuploadDate"),
            width = body.int("width") ?: 0,
            height = body.int("height") ?: 0,
            pageCount = body.int("pageCount") ?: 0,
            xRestrict = body.int("xRestrict") ?: 0,
            aiType = body.int("aiType"),
            bookmarkCount = body.int("bookmarkCount"),
            viewCount = body.int("viewCount"),
            likeCount = body.int("likeCount"),
        )
    }

    suspend fun fetchPages(id: Long): List<PixivIllustPage> {
        val body = fetchBody("${baseUrl.trimEnd('/')}/ajax/illust/$id/pages") as? JsonArray
            ?: throw PixivException.BadResponse("Pixiv pages body 不是数组")
        return body.mapIndexed { index, element ->
            val obj = element as? JsonObject
                ?: throw PixivException.BadResponse("Pixiv page $index 不是对象")
            val urls = obj["urls"] as? JsonObject
            val original = urls?.text("original")?.takeIf { it.isNotBlank() }
                ?: throw PixivException.MissingOriginal(index)
            PixivIllustPage(
                pageIndex = index,
                originalUrl = original,
                width = obj.int("width") ?: 0,
                height = obj.int("height") ?: 0,
            )
        }
    }

    /** 页序严格取 `/pages` 数组顺序；不排序、不根据文件名猜测。 */
    suspend fun fetchIllustWithPages(ref: PixivIllustRef): PixivIllustWithPages {
        val illust = fetchIllust(ref.illustId)
        val pages = try {
            fetchPages(ref.illustId)
        } catch (_: PixivException.NotFound) {
            if (illust.xRestrict > 0) {
                throw PixivException.LoginRequired("Pixiv R-18 作品需要登录 Cookies")
            }
            throw PixivException.NotFound(ref.illustId)
        }
        if (pages.isEmpty()) {
            throw PixivException.BadResponse("Pixiv 没有返回任何页面")
        }
        if (illust.pageCount > 0 && illust.pageCount != pages.size) {
            throw PixivException.PageCountMismatch(illust.pageCount, pages.size)
        }
        return PixivIllustWithPages(
            illust = if (illust.pageCount > 0) illust else illust.copy(pageCount = pages.size),
            pages = pages,
        )
    }

    /** 打开 original 图片流；调用方负责 close。 */
    suspend fun openOriginal(url: String): Response = withContext(Dispatchers.IO) {
        try {
            httpClient.newCall(request(url)).execute()
        } catch (e: IOException) {
            throw PixivException.Network(e)
        }
    }

    private suspend fun fetchBody(url: String): JsonElement {
        val raw = executeText(url)
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: throw PixivException.BadResponse("Pixiv 返回不是 JSON 对象")
        if (root["error"]?.jsonPrimitive()?.booleanOrNull == true) {
            throw PixivException.Unavailable(
                root.text("message")?.takeIf { it.isNotBlank() } ?: "Pixiv 请求失败",
            )
        }
        return root["body"] ?: throw PixivException.BadResponse("Pixiv 响应缺少 body")
    }

    private suspend fun executeText(url: String): String = withContext(Dispatchers.IO) {
        val response = try {
            httpClient.newCall(request(url)).execute()
        } catch (e: IOException) {
            throw PixivException.Network(e)
        }
        response.use {
            when {
                it.code == 403 -> throw PixivException.LoginRequired("Pixiv 拒绝访问（可能需要登录）")
                it.code == 404 -> throw PixivException.NotFound()
                it.code == 429 -> throw PixivException.RateLimited()
                !it.isSuccessful -> throw PixivException.Network(
                    IOException("HTTP ${it.code}"),
                )
            }
            it.body?.string() ?: throw PixivException.BadResponse("Pixiv 响应为空")
        }
    }

    private fun request(url: String): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Referer", "$DEFAULT_BASE_URL/")
            .header("Accept", "application/json, text/plain, */*")
        val cookie = cookieProvider()?.trim().orEmpty()
        if (cookie.isNotEmpty()) builder.header("Cookie", cookie)
        return builder.build()
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonElement.jsonPrimitive(): JsonPrimitive? = this as? JsonPrimitive

    companion object {
        const val DEFAULT_BASE_URL = "https://www.pixiv.net"
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
    }
}
