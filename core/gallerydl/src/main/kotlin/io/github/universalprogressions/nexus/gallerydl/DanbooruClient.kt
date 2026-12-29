package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder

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
    /**
     * 按请求 URL 动态取 Authorization 头（登录后无需重建客户端）。
     * 调用方可以只在匹配的 API 源站返回凭据，避免把 key 发给 CDN / 镜像站。
     */
    private val authorizationProvider: ((String) -> String?)? = null,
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
     * 用当前认证身份读取自己的资料；登录页的「测试连接」用。
     *
     * `/profile.json` 需要认证；凭据无效时会由 [get] 抛出
     * [GalleryDlException.Restricted]。只读 API key 也应当可以读取这里。
     */
    suspend fun fetchProfile(siteRoot: String = DEFAULT_SITE_ROOT): DanbooruProfile {
        val raw = get("${siteRoot.trimEnd('/')}/profile.json")
        val obj = try {
            json.parseToJsonElement(raw) as? JsonObject
                ?: throw IllegalArgumentException("profile response is not a JSON object")
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse profile JSON", e)
        }
        val name = obj["name"]?.jsonPrimitive?.contentOrNull
            ?: throw GalleryDlException.BadResponse("profile JSON has no name")
        return DanbooruProfile(
            id = obj["id"]?.jsonPrimitive?.longOrNull,
            name = name,
            level = obj["level_string"]?.jsonPrimitive?.contentOrNull,
        )
    }

    /**
     * 按精确名字查询一个 Danbooru 标签的当前分类（0 general / 1 artist /
     * 3 copyright / 4 character / 5 meta）。标签不存在时返回 null。
     *
     * 用于收藏条目的「角色 / 作者」徽标；本地词表缺失时由上层调用。
     * 只读 GET `/tags.json?search[name]=...`，同样走动态认证和全局限流。
     */
    suspend fun fetchTag(
        tagName: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): DanbooruTag? {
        if (tagName.isBlank()) return null
        val encoded = URLEncoder.encode(tagName, "UTF-8")
        val raw = get(
            "${siteRoot.trimEnd('/')}/tags.json?search[name]=$encoded&limit=5",
        )
        val array = try {
            json.parseToJsonElement(raw).jsonArray
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse tag JSON", e)
        }
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
            if (!name.equals(tagName, ignoreCase = true)) continue
            val category = obj["category"]?.jsonPrimitive?.intOrNull ?: continue
            return DanbooruTag(
                name = name,
                category = category,
                id = obj["id"]?.jsonPrimitive?.longOrNull,
                postCount = obj["post_count"]?.jsonPrimitive?.longOrNull ?: 0L,
                isDeprecated = obj["is_deprecated"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
        return null
    }

    /** Wiki 页面的 `other_names` 能反查 Pixiv 等来源原始标签的 Danbooru canonical 候选。 */
    suspend fun fetchWikiPagesByOtherName(
        rawTag: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): List<DanbooruWikiPageMatch> {
        if (rawTag.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(rawTag, "UTF-8")
        val raw = get(
            "${siteRoot.trimEnd('/')}/wiki_pages.json" +
                "?search[other_names_match]=$encoded&only=title,other_names,tag&limit=20",
        )
        val array = try {
            json.parseToJsonElement(raw).jsonArray
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse wiki pages JSON", e)
        }
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val tag = (obj["tag"] as? JsonObject)?.let(::parseTagObject)
            DanbooruWikiPageMatch(
                title = title,
                otherNames = stringList(obj["other_names"]),
                tag = tag,
            )
        }
    }

    /** Danbooru tag alias；`status` 保留 active/retired/deleted 等原始值。 */
    suspend fun fetchTagAliasesForAntecedent(
        antecedent: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): List<DanbooruTagAlias> = fetchTagAliases("antecedent_name", antecedent, siteRoot)

    suspend fun fetchTagAliasesForConsequent(
        consequent: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): List<DanbooruTagAlias> = fetchTagAliases("consequent_name", consequent, siteRoot)

    private suspend fun fetchTagAliases(
        field: String,
        name: String,
        siteRoot: String,
    ): List<DanbooruTagAlias> {
        if (name.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(name, "UTF-8")
        val raw = get(
            "${siteRoot.trimEnd('/')}/tag_aliases.json?search[$field]=$encoded&limit=200",
        )
        val array = try {
            json.parseToJsonElement(raw).jsonArray
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse tag aliases JSON", e)
        }
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val antecedent = obj["antecedent_name"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            val consequent = obj["consequent_name"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            DanbooruTagAlias(
                antecedentName = antecedent,
                consequentName = consequent,
                status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "active",
            )
        }
    }

    /** 作者资料；只取 profile，不扫描作品。 */
    suspend fun fetchArtist(
        artistId: Long,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): DanbooruArtistProfile {
        val raw = get("${siteRoot.trimEnd('/')}/artists/$artistId.json")
        val obj = try {
            json.parseToJsonElement(raw) as? JsonObject
                ?: throw IllegalArgumentException("artist response is not a JSON object")
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse artist JSON", e)
        }
        return parseArtistProfile(obj).let { profile ->
            if (profile.id == 0L) profile.copy(id = artistId) else profile
        }
    }

    /**
     * 按名称搜索 Danbooru 作者（`GET /artists.json?search[name]=...`）。
     * 用 artist 标签回填 `work_artist` 时把 tag 名解析成稳定的 artist id；
     * 调用方仍须做精确名称核对，不能只凭模糊搜索自动绑定。
     */
    suspend fun searchArtistsByName(
        name: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): List<DanbooruArtistProfile> {
        if (name.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(name, "UTF-8")
        val raw = get(
            "${siteRoot.trimEnd('/')}/artists.json?search[name]=$encoded" +
                "&only=id,name,other_names,group_name,is_deleted,is_banned&limit=20",
        )
        val array = try {
            json.parseToJsonElement(raw).jsonArray
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse artist search JSON", e)
        }
        return array.mapNotNull { element ->
            (element as? JsonObject)?.let(::parseArtistProfile)
        }
    }

    private fun parseArtistProfile(obj: JsonObject): DanbooruArtistProfile = DanbooruArtistProfile(
        id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
        name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        otherNames = stringList(obj["other_names"]),
        groupName = obj["group_name"]?.jsonPrimitive?.contentOrNull,
        isDeleted = jsonBoolean(obj["is_deleted"]),
        isBanned = jsonBoolean(obj["is_banned"]),
    )

    /** 某个作者的全部平台 URL（包括 inactive；由服务决定如何保存）。 */
    suspend fun fetchArtistUrlsForArtist(
        artistId: Long,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): List<DanbooruArtistUrlRecord> =
        fetchArtistUrls("artist_id", artistId.toString(), siteRoot)

    /** 按平台 URL 反查 artist_urls；Pixiv userId 匹配走这里。 */
    suspend fun fetchArtistUrlsByUrl(
        url: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
    ): List<DanbooruArtistUrlRecord> = fetchArtistUrls("url", url, siteRoot)

    private suspend fun fetchArtistUrls(
        field: String,
        value: String,
        siteRoot: String,
    ): List<DanbooruArtistUrlRecord> {
        val encoded = URLEncoder.encode(value, "UTF-8")
        val raw = get(
            "${siteRoot.trimEnd('/')}/artist_urls.json?search[$field]=$encoded&limit=200",
        )
        val array = try {
            json.parseToJsonElement(raw).jsonArray
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse artist URLs JSON", e)
        }
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val artistId = obj["artist_id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            DanbooruArtistUrlRecord(
                id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                artistId = artistId,
                url = url,
                isActive = jsonBoolean(obj["is_active"], default = true),
            )
        }
    }

    private fun parseTagObject(obj: JsonObject): DanbooruTag? {
        val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return null
        val category = obj["category"]?.jsonPrimitive?.intOrNull ?: return null
        return DanbooruTag(
            name = name,
            category = category,
            id = obj["id"]?.jsonPrimitive?.longOrNull,
            postCount = obj["post_count"]?.jsonPrimitive?.longOrNull ?: 0L,
            isDeprecated = obj["is_deprecated"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }

    private fun stringList(element: JsonElement?): List<String> = when (element) {
        is JsonArray -> element.mapNotNull { it.jsonPrimitive.contentOrNull }
        is JsonPrimitive -> element.contentOrNull
            ?.split(',', '\n')
            ?.map { it.trim() }
            ?: emptyList()
        else -> emptyList()
    }.filter { it.isNotEmpty() }

    private fun jsonBoolean(element: JsonElement?, default: Boolean = false): Boolean {
        val primitive = element as? JsonPrimitive ?: return default
        return primitive.booleanOrNull ?: (primitive.intOrNull == 1)
    }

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
            val batch = decodePosts(get(url))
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

    /**
     * 取一个 pool 的元数据。
     *
     * 404 / 删除的 pool 抛 [GalleryDlException.PostNotFound]；空的 pool 由调用方
     * 决定怎么提示（通常和「搜索没结果」同一条路）。
     */
    suspend fun fetchPool(poolId: Long, siteRoot: String = DEFAULT_SITE_ROOT): DanbooruPoolDto {
        val body = get("${siteRoot.trimEnd('/')}/pools/$poolId.json")
        val pool = try {
            json.decodeFromString<DanbooruPoolDto>(body)
        } catch (e: Exception) {
            throw GalleryDlException.BadResponse("failed to parse pool JSON", e)
        }
        if (pool.isDeleted) throw GalleryDlException.PostNotFound(poolId)
        return pool
    }

    /**
     * 取一个 pool 的元数据 + **按 pool 顺序**排列的全部帖子。
     *
     * 用搜索接口 `?tags=ordpool:{id}`（gallery-dl 的 `_collection_posts` 同款）：
     * 这样不用按 `post_ids` 逐个发请求，也能自动翻页。
     */
    suspend fun fetchPoolContents(
        poolId: Long,
        siteRoot: String = DEFAULT_SITE_ROOT,
        limit: Int = MAX_PAGE_SIZE,
        maxPages: Int = MAX_PAGES,
    ): DanbooruPoolContents {
        val pool = fetchPool(poolId, siteRoot)
        val posts = fetchAllByTags("ordpool:$poolId", siteRoot, limit, maxPages)
        if (posts.isEmpty()) throw GalleryDlException.EmptyResult(pool.label())
        return DanbooruPoolContents(pool, posts)
    }

    /**
     * 按标签搜索全部帖子（自动翻页）。
     *
     * 行为依据：gallery-dl 的 `DanbooruTagExtractor.posts()` ——
     * `GET /posts.json?tags={tags}&limit={page_size}&page={n}`。
     * 默认按 id 倒序；我们**不关心顺序**，只负责取全。
     */
    suspend fun searchPosts(
        tags: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
        limit: Int = MAX_PAGE_SIZE,
        maxPages: Int = MAX_PAGES,
        /**
         * 增量游标（UTC ISO-8601）。传入后附加
         * `search[updated_at]=>=<游标>`；null 表示全量搜索。
         */
        updatedAfter: String? = null,
    ): List<DanbooruPostDto> {
        if (tags.isBlank()) throw GalleryDlException.BadResponse("empty tag query")
        val posts = fetchAllByTags(tags, siteRoot, limit, maxPages, updatedAfter)
        if (posts.isEmpty()) throw GalleryDlException.EmptyResult("tags: $tags")
        return posts
    }

    /**
     * 全量核对用的轻量搜索：只取 id、updated_at 和判断能否下载所需的字段。
     *
     * Danbooru 的列表默认没有 status；缺失时 DTO 按 active 处理，和普通搜索一致。
     * 空结果返回空列表，方便核对报告「远端匹配 0 条」。
     */
    suspend fun searchPostStamps(
        tags: String,
        siteRoot: String = DEFAULT_SITE_ROOT,
        limit: Int = MAX_PAGE_SIZE,
        maxPages: Int = MAX_PAGES,
    ): List<DanbooruPostStamp> {
        if (tags.isBlank()) throw GalleryDlException.BadResponse("empty tag query")
        val posts = fetchAllByTags(
            tags = tags,
            siteRoot = siteRoot,
            limit = limit,
            maxPages = maxPages,
            only = "id,updated_at,file_url,file_ext",
        )
        return posts.map { DanbooruPostStamp(id = it.id, updatedAt = it.updatedAt) }
    }

    /**
     * 按 `tags` 参数翻页取帖子。
     *
     * 停止条件：某页不足 [limit]（到底）、或达到 [maxPages]（防御）。
     * 服务端可能因为权限隐藏部分帖子，所以**不能**用第一页数量推断总数。
     */
    private suspend fun fetchAllByTags(
        tags: String,
        siteRoot: String,
        limit: Int,
        maxPages: Int,
        updatedAfter: String? = null,
        only: String? = null,
    ): List<DanbooruPostDto> {
        val encoded = URLEncoder.encode(tags, "UTF-8")
        val updatedFilter = updatedAfter?.takeIf { it.isNotBlank() }?.let {
            URLEncoder.encode(">=${it.trim()}", "UTF-8")
        }
        val all = LinkedHashMap<Long, DanbooruPostDto>()
        var page = 1
        while (true) {
            val url = buildString {
                append(siteRoot.trimEnd('/'))
                append("/posts.json?tags=").append(encoded)
                if (updatedFilter != null) {
                    append("&search[updated_at]=").append(updatedFilter)
                }
                if (only != null) {
                    append("&only=").append(URLEncoder.encode(only, "UTF-8"))
                }
                append("&limit=").append(limit)
                append("&page=").append(page)
            }
            val batch = decodePosts(get(url))
            batch.filter { it.isUsable }.forEach { all[it.id] = it }
            if (batch.size < limit) break
            page++
            if (page > maxPages) break
        }
        return all.values.toList()
    }

    private fun decodePost(body: String): DanbooruPostDto = try {
        val obj = json.parseToJsonElement(body) as? JsonObject
            ?: throw IllegalArgumentException("post response is not a JSON object")
        json.decodeFromJsonElement<DanbooruPostDto>(obj).copy(raw = obj)
    } catch (e: Exception) {
        throw GalleryDlException.BadResponse("failed to parse post JSON", e)
    }

    /** 列表接口：每个元素都保留原始 JSON（写 sidecar 用）。 */
    private fun decodePosts(body: String): List<DanbooruPostDto> = try {
        json.parseToJsonElement(body).jsonArray.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            json.decodeFromJsonElement<DanbooruPostDto>(obj).copy(raw = obj)
        }
    } catch (e: Exception) {
        throw GalleryDlException.BadResponse("failed to parse posts list JSON", e)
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
            .apply { authorizationFor(url)?.let { header("Authorization", it) } }
            .build()

        return execute(request)
    }

    private suspend fun get(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .apply { authorizationFor(url)?.let { header("Authorization", it) } }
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

                response.code == 422 -> {
                    // 标签数量超限时 Danbooru 返回 422 + JSON：
                    // {"error":"PostQuery::TagLimitError","message":"You cannot search for more than N tags at a time."}
                    // 把它转成能让 UI 提示「减少标签 / 升级账号」的专门错误，
                    // 而不是只显示一个 HTTP 422。
                    val body = response.body?.string().orEmpty()
                    response.close()
                    throw if (body.contains("PostQuery::TagLimitError")) {
                        val limit = TAG_LIMIT_MESSAGE.find(body)
                            ?.groupValues?.getOrNull(1)?.toIntOrNull()
                        GalleryDlException.TagLimit(limit)
                    } else {
                        GalleryDlException.BadResponse("HTTP 422")
                    }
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

    private fun authorizationFor(url: String): String? =
        authorization ?: authorizationProvider?.invoke(url)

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

        private val TAG_LIMIT_MESSAGE =
            Regex("""more than (\d+) tags at a time""", RegexOption.IGNORE_CASE)
    }
}

/** 已认证的 Danbooru 用户；`level` 来自 `level_string`，旧响应缺失时为 null。 */
data class DanbooruProfile(
    val id: Long?,
    val name: String,
    val level: String?,
)

/** `/tags.json` 里我们关心的最小字段。 */
data class DanbooruTag(
    val name: String,
    val category: Int,
    val id: Long? = null,
    val postCount: Long = 0L,
    val isDeprecated: Boolean = false,
)

/** Wiki 页面里与来源 tag 匹配的候选；`tag` 为空表示没有 canonical 目标。 */
data class DanbooruWikiPageMatch(
    val title: String,
    val otherNames: List<String>,
    val tag: DanbooruTag?,
)

data class DanbooruTagAlias(
    val antecedentName: String,
    val consequentName: String,
    val status: String,
)

data class DanbooruArtistProfile(
    val id: Long,
    val name: String,
    val otherNames: List<String> = emptyList(),
    val groupName: String? = null,
    val isDeleted: Boolean = false,
    val isBanned: Boolean = false,
)

data class DanbooruArtistUrlRecord(
    val id: Long,
    val artistId: Long,
    val url: String,
    val isActive: Boolean = true,
)

/** 全量核对用的轻量远端条目。 */
data class DanbooruPostStamp(
    val id: Long,
    val updatedAt: String,
)
