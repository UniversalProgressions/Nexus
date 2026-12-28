package io.github.universalprogressions.nexus.phoneapi

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.universalprogressions.nexus.database.LibraryQueryRepository
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.smiley4.ktoropenapi.OpenApi
import io.github.smiley4.ktoropenapi.config.SchemaGenerator
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.openApi
import io.github.smiley4.ktoropenapi.post
import io.ktor.http.HttpHeaders
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.request.receive
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/** 只绑回环地址；PC 侧只能经 `adb forward tcp:<local> tcp:8720` 访问。 */
const val PHONE_API_HOST = "127.0.0.1"
const val PHONE_API_PORT = 8720
const val PHONE_API_VERSION = 1

@Serializable
data class PhoneApiHealthResponse(
    val status: String,
    val apiVersion: Int,
    val server: String,
    val port: Int,
    val timestampMillis: Long,
)

/**
 * 手机端只读 API 的 v1 契约入口。
 *
 * 目前这是第一个 spike：只有 health 与 OpenAPI 文档。
 * 后续 tags/suggest、library/query、assets/{id}/content 会在这里增量加入；
 * 每个请求/响应类型都用 @Serializable DTO，OpenAPI schema 由这些类型生成。
 */
fun Application.phoneApiModule(database: NexusDatabase) {
    val json = Json {
        encodeDefaults = true
    }
    val libraryQuery = LibraryQueryRepository(database)
    val thumbnailCache = ConcurrentHashMap<String, ByteArray>()

    install(ContentNegotiation) {
        json(json)
    }
    install(CORS) {
        anyHost()
        allowHeader(HttpHeaders.ContentType)
        allowHeader(HttpHeaders.Accept)
        allowNonSimpleContentTypes = true
    }
    install(OpenApi) {
        info {
            title = "Nexus Phone API"
            version = "1.0.0"
            description = "Read-only local API for Nexus Companion over USB ADB forwarding."
        }
        schemas {
            generator = SchemaGenerator.kotlinx(json)
        }
    }

    routing {
        get(
            "v1/health",
            {
                description = "Liveness and API version for Nexus Companion."
                response {
                    code(HttpStatusCode.OK) {
                        description = "The local API is running."
                        body<PhoneApiHealthResponse>()
                    }
                }
            },
        ) {
            if (!call.ensureLocalHost()) return@get
            call.respond(
                PhoneApiHealthResponse(
                    status = "ok",
                    apiVersion = PHONE_API_VERSION,
                    server = "nexus-android",
                    port = PHONE_API_PORT,
                    timestampMillis = System.currentTimeMillis(),
                ),
            )
        }

        get(
            "v1/tags/suggest",
            {
                description = "Prefix suggestions among tags used on accepted work taggings."
                request {
                    queryParameter<String>("q") {
                        description = "Prefix (empty returns the most used tags)."
                        required = false
                    }
                    queryParameter<String>("category") {
                        description = "Optional tag category filter."
                        required = false
                    }
                    queryParameter<Int>("limit") {
                        description = "Maximum suggestions (1..50)."
                        required = false
                    }
                }
                response {
                    code(HttpStatusCode.OK) {
                        description = "Matching used tags, ordered by work usage then name."
                        body<PhoneTagSuggestResponse>()
                    }
                    code(HttpStatusCode.BadRequest) {
                        description = "Invalid category or limit."
                        body<PhoneApiErrorResponse>()
                    }
                }
            },
        ) {
            if (!call.ensureLocalHost()) return@get
            val query = call.request.queryParameters["q"].orEmpty()
            val categoryText = call.request.queryParameters["category"]?.takeIf { it.isNotBlank() }
            val category = categoryText?.let { PhoneTagCategory.fromWireName(it) }
            if (categoryText != null && category == PhoneTagCategory.Unknown) {
                call.respond(HttpStatusCode.BadRequest, PhoneApiErrorResponse("unknown category"))
                return@get
            }
            val limitText = call.request.queryParameters["limit"]
            val limit = if (limitText == null) {
                LibraryQueryRepository.DEFAULT_SUGGEST_LIMIT
            } else {
                limitText.toIntOrNull()
                    ?: run {
                        call.respond(HttpStatusCode.BadRequest, PhoneApiErrorResponse("limit must be an integer"))
                        return@get
                    }
            }
            if (limit !in 1..LibraryQueryRepository.MAX_SUGGEST_LIMIT) {
                call.respond(HttpStatusCode.BadRequest, PhoneApiErrorResponse("limit must be in 1..${LibraryQueryRepository.MAX_SUGGEST_LIMIT}"))
                return@get
            }
            val items = libraryQuery.suggestTags(
                prefix = query,
                category = category?.toDomainTagCategory(),
                limit = limit,
            ).map {
                PhoneTagSuggestion(
                    name = it.name,
                    category = it.category.toPhoneTagCategory(),
                    workCount = it.workCount.toInt(),
                )
            }
            call.respond(PhoneTagSuggestResponse(items))
        }

        post(
            "v1/library/query",
            {
                description = "Query works and image assets by accepted work tags (AND)."
                request {
                    body<PhoneLibraryQueryRequest>()
                }
                response {
                    code(HttpStatusCode.OK) {
                        description = "Counts and the requested page of matching works."
                        body<PhoneLibraryQueryResponse>()
                    }
                    code(HttpStatusCode.BadRequest) {
                        description = "Invalid JSON, filter, limit, or cursor."
                        body<PhoneApiErrorResponse>()
                    }
                }
            },
        ) {
            if (!call.ensureLocalHost()) return@post
            val request = try {
                call.receive<PhoneLibraryQueryRequest>()
            } catch (error: Exception) {
                call.respond(HttpStatusCode.BadRequest, PhoneApiErrorResponse("invalid request body"))
                return@post
            }
            if (request.limit !in 1..LibraryQueryRepository.MAX_LIMIT) {
                call.respond(HttpStatusCode.BadRequest, PhoneApiErrorResponse("limit must be in 1..${LibraryQueryRepository.MAX_LIMIT}"))
                return@post
            }
            val result = try {
                libraryQuery.query(
                    LibraryQueryRepository.QuerySpec(
                        include = request.include.map {
                            LibraryQueryRepository.TagSelector(it.name, it.category?.toDomainTagCategory())
                        },
                        exclude = request.exclude.map {
                            LibraryQueryRepository.TagSelector(it.name, it.category?.toDomainTagCategory())
                        },
                        limit = request.limit,
                        cursor = request.cursor,
                        excludeOtherCharacters = request.excludeOtherCharacters,
                        onlyOtherCharacters = request.onlyOtherCharacters,
                        requireAvailableImage = request.requireAvailableImage,
                        onlyStaticImages = request.onlyStaticImages,
                    ),
                )
            } catch (error: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest, PhoneApiErrorResponse(error.message ?: "invalid query"))
                return@post
            }
            call.respond(
                PhoneLibraryQueryResponse(
                    workCount = result.workCount,
                    imageCount = result.imageCount,
                    availableImageCount = result.availableImageCount,
                    works = result.works.map { work ->
                        PhoneLibraryWork(
                            id = work.id.asUuidString(),
                            title = work.title,
                            sourceSite = work.sourceSite,
                            sourcePost = work.sourcePost,
                            imageCount = work.imageCount,
                            availableImageCount = work.availableImageCount,
                            nonImageMediaKinds = work.nonImageMediaKinds,
                            assets = work.assets.map { asset ->
                                PhoneLibraryAsset(
                                    id = asset.assetId.asUuidString(),
                                    contentHash = asset.contentHashHex,
                                    byteSize = asset.byteSize,
                                    roles = asset.roles.map { PhoneWorkAssetRole.fromWireName(it) },
                                    available = asset.available,
                                )
                            },
                            captionTags = work.captionTags.map { (name, category) ->
                                PhoneCaptionTag(
                                    name = name,
                                    category = category.toPhoneTagCategory(),
                                )
                            },
                        )
                    },
                    nextCursor = result.nextCursor,
                    filteredMediaCounts = PhoneFilteredMediaCounts(
                        video = result.filteredMediaCounts.video,
                        gif = result.filteredMediaCounts.gif,
                        ugoira = result.filteredMediaCounts.ugoira,
                        apng = result.filteredMediaCounts.apng,
                        animatedWebp = result.filteredMediaCounts.animatedWebp,
                        other = result.filteredMediaCounts.other,
                    ),
                ),
            )
        }

        get(
            "v1/assets/{assetId}/content",
            {
                description = "Stream the original bytes of an asset."
                request {
                    pathParameter<String>("assetId") {
                        description = "Asset UUID from library/query."
                    }
                }
                response {
                    code(HttpStatusCode.OK) {
                        description = "Raw image/file bytes; X-Nexus-Content-Sha256 is the content hash."
                    }
                    code(HttpStatusCode.NotFound) {
                        description = "Asset does not exist, is forgotten, or its file is unavailable."
                        body<PhoneApiErrorResponse>()
                    }
                }
            },
        ) {
            if (!call.ensureLocalHost()) return@get
            val assetId = call.parameters["assetId"]?.let { Id.fromUuidString(it) }
            val asset = assetId?.let { database.assets.findById(it) }
            if (asset == null || asset.forgottenAt != null) {
                call.respond(HttpStatusCode.NotFound, PhoneApiErrorResponse("asset not found"))
                return@get
            }
            val path = database.assets.locationsOf(asset.id)
                .sortedByDescending { it.isPrimary }
                .map { File(it.path) }
                .firstOrNull { it.isFile }
            if (path == null) {
                call.respond(HttpStatusCode.NotFound, PhoneApiErrorResponse("asset file unavailable"))
                return@get
            }
            call.response.headers.append("X-Nexus-Content-Sha256", asset.contentHash.toHex())
            call.respondFile(path)
        }

        get(
            "v1/assets/{assetId}/thumbnail",
            {
                description = "Decode and downscale an asset image for memory-efficient browsing."
                request {
                    pathParameter<String>("assetId") {
                        description = "Asset UUID from library/query."
                    }
                    queryParameter<Int>("size") {
                        description = "Max dimension in pixels, 64..768 (default 360)."
                    }
                }
                response {
                    code(HttpStatusCode.OK) {
                        description = "JPEG thumbnail (first frame for animated sources)."
                    }
                    code(HttpStatusCode.BadRequest) {
                        description = "size must be 64..768 or the file is not a decodable image."
                        body<PhoneApiErrorResponse>()
                    }
                    code(HttpStatusCode.NotFound) {
                        description = "Asset does not exist, is forgotten, or its file is unavailable."
                        body<PhoneApiErrorResponse>()
                    }
                }
            },
        ) {
            if (!call.ensureLocalHost()) return@get
            val assetId = call.parameters["assetId"]?.let { Id.fromUuidString(it) }
            val asset = assetId?.let { database.assets.findById(it) }
            if (asset == null || asset.forgottenAt != null) {
                call.respond(HttpStatusCode.NotFound, PhoneApiErrorResponse("asset not found"))
                return@get
            }
            val rawSize = call.request.queryParameters["size"]
            val size = if (rawSize == null) 360 else rawSize.toIntOrNull()
            if (size == null || size !in 64..768) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    PhoneApiErrorResponse("size must be in 64..768"),
                )
                return@get
            }
            val path = database.assets.locationsOf(asset.id)
                .sortedByDescending { it.isPrimary }
                .map { File(it.path) }
                .firstOrNull { it.isFile }
            if (path == null) {
                call.respond(HttpStatusCode.NotFound, PhoneApiErrorResponse("asset file unavailable"))
                return@get
            }
            val cacheKey = "${asset.id.asUuidString()}:$size"
            val bytes = thumbnailCache[cacheKey] ?: buildThumbnail(path, size)?.also {
                if (thumbnailCache.size > 256) thumbnailCache.clear()
                thumbnailCache[cacheKey] = it
            }
            if (bytes == null) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    PhoneApiErrorResponse("thumbnail unavailable for this file"),
                )
                return@get
            }
            call.response.headers.append(HttpHeaders.CacheControl, "private, max-age=3600")
            call.respondBytes(bytes, ContentType.Image.JPEG)
        }

        route("openapi.json") {
            openApi()
        }
    }
}

private fun buildThumbnail(path: File, maxSize: Int): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= maxSize) {
        sampleSize *= 2
    }
    val decoded = BitmapFactory.decodeFile(
        path.absolutePath,
        BitmapFactory.Options().apply { inSampleSize = sampleSize },
    ) ?: return null
    return try {
        val scale = minOf(1f, maxSize.toFloat() / maxOf(decoded.width, decoded.height))
        val outputBitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            decoded
        }
        try {
            ByteArrayOutputStream().use { out ->
                if (!outputBitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)) return null
                out.toByteArray()
            }
        } finally {
            if (outputBitmap !== decoded) outputBitmap.recycle()
        }
    } finally {
        decoded.recycle()
    }
}

private suspend fun ApplicationCall.ensureLocalHost(): Boolean {
    if (isAllowedHostHeader(request.headers[HttpHeaders.Host])) return true
    respond(
        HttpStatusCode.Forbidden,
        PhoneApiErrorResponse("Host must be localhost or 127.0.0.1"),
    )
    return false
}

fun startPhoneApiServer(database: NexusDatabase): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> =
    embeddedServer(
        factory = CIO,
        host = PHONE_API_HOST,
        port = PHONE_API_PORT,
    ) {
        phoneApiModule(database)
    }.start(wait = false)
