package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Phone API 的训练集筛选查询（只读、纯 JVM 可测）。
 *
 * - 选择依据是 accepted 的 **work 标签**，与手机库页筛选一致（AND）。
 * - **训练集导出目前只支持 Danbooru**；nhentai 等其他来源不参与查询/计数/补全。
 * - 标签解析复用 [TagRepository.resolve]（大小写/空格/别名）。
 * - 图片只统计未遗忘的 image asset；同一 asset 多个 role 在 work 内去重。
 * - 分页顺序固定为 createdAt 降序、id 升序；cursor 是数字 offset（v1）。
 */
class LibraryQueryRepository(private val database: NexusDatabase) {

    private val db get() = database.db

    data class TagUsage(
        val name: String,
        val category: TagCategory,
        val workCount: Long,
    )

    data class TagSelector(
        val name: String,
        val category: TagCategory? = null,
    )

    data class QuerySpec(
        val include: List<TagSelector> = emptyList(),
        val exclude: List<TagSelector> = emptyList(),
        val limit: Int = DEFAULT_LIMIT,
        /** 数字 offset 字符串；null 表示第一页。 */
        val cursor: String? = null,
        /** 角色训练：排除含目标角色之外其他 accepted character 标签的 works。 */
        val excludeOtherCharacters: Boolean = false,
        /** PC 端检查被多角色过滤排除的 works：只看含其他 accepted character 标签的 works。 */
        val onlyOtherCharacters: Boolean = false,
        /** 只返回至少有 1 张可下载图片的 works（训练集浏览/导出的实际可用范围）。 */
        val requireAvailableImage: Boolean = false,
        /** 固定过滤掉视频、GIF、ugoira/archive 等动态媒体，只保留静态图片训练素材。 */
        val onlyStaticImages: Boolean = false,
    )

    data class Asset(
        val assetId: Id,
        val contentHashHex: String,
        val byteSize: Long,
        val roles: List<String>,
        /** 至少有一个未标记 missing 的位置。 */
        val available: Boolean,
        /** 检测出的动图类型：gif / apng / webp；静态图片为 null。 */
        val animatedImageKind: String?,
    )

    data class Work(
        val id: Id,
        val title: String,
        val sourceSite: String?,
        val sourcePost: String?,
        val imageCount: Int,
        val availableImageCount: Int,
        val assets: List<Asset>,
        /** 该 work 的非图片媒体类型（video / archive / audio 等）。 */
        val nonImageMediaKinds: List<String>,
        /** accepted 的 work 标签；供 PC 生成训练 caption。 */
        val captionTags: List<Pair<String, TagCategory>>,
    )

    data class Result(
        val workCount: Int,
        val imageCount: Int,
        val availableImageCount: Int,
        val works: List<Work>,
        val nextCursor: String?,
        val filteredMediaCounts: FilteredMediaCounts = FilteredMediaCounts(),
    )

    data class FilteredMediaCounts(
        val video: Int = 0,
        val gif: Int = 0,
        val ugoira: Int = 0,
        val apng: Int = 0,
        val animatedWebp: Int = 0,
        val other: Int = 0,
    )

    /**
     * 自动补全：只返回在 accepted work 标签中用过的标签。
     * prefix 为空时按 work 使用数取最热的前 limit 个。
     */
    fun suggestTags(
        prefix: String,
        category: TagCategory? = null,
        limit: Int = DEFAULT_SUGGEST_LIMIT,
    ): List<TagUsage> {
        val normalized = IdFactory.normalizeTagName(prefix)
        return db.searchQueries.selectUsedTagUsage().executeAsList()
            .asSequence()
            .filter { category == null || TagCategory.fromWireName(it.category) == category }
            .filter { normalized.isEmpty() || it.name.startsWith(normalized) }
            .map {
                TagUsage(
                    name = it.name,
                    category = TagCategory.fromWireName(it.category),
                    workCount = it.work_count,
                )
            }
            .sortedWith(compareByDescending<TagUsage> { it.workCount }.thenBy { it.name })
            .take(limit.coerceAtLeast(0))
            .toList()
    }

    /**
     * 查询匹配的 works 和图片。
     *
     * include 为空表示不按标签筛选；只要有一个 include 无法解析/类别不符，结果为空。
     * exclude 中的未知标签不影响结果（它不可能命中任何 work）。
     */
    fun query(spec: QuerySpec): Result {
        require(spec.limit in 1..MAX_LIMIT) { "limit must be in 1..$MAX_LIMIT" }
        val offset = parseCursor(spec.cursor)

        val includeIds = resolveIncludeIds(spec.include)
        if (includeIds == null) {
            return Result(
                workCount = 0,
                imageCount = 0,
                availableImageCount = 0,
                works = emptyList(),
                nextCursor = null,
            )
        }
        val excludeIds = resolveExcludeIds(spec.exclude)
        val tagsByWork = acceptedTagsByWork()
        val targetCharacterIds: Set<Id>? = if (spec.excludeOtherCharacters || spec.onlyOtherCharacters) {
            spec.include.mapNotNull { selector ->
                val tag = database.tags.resolve(selector.name) ?: return@mapNotNull null
                if (selector.category != null && tag.category != selector.category) return@mapNotNull null
                tag.id.takeIf { tag.category == TagCategory.Character }
            }.toSet().takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val characterTagIds: Set<Id> = if (targetCharacterIds != null) {
            db.searchQueries.selectUsedTagUsage().executeAsList()
                .filter { TagCategory.fromWireName(it.category) == TagCategory.Character }
                .map { it.id.toId() }
                .toSet()
        } else {
            emptySet()
        }

        val allAssetsByWork = workImageAssets(imageSamplePaths())
        val nonImageKindsByWork = nonImageMediaKindsByWork()
        val taggedWorks = database.works.summaries()
            .asSequence()
            .filter { it.source?.site == TRAINING_SOURCE_SITE }
            .filter { work ->
                val assigned = tagsByWork[work.id].orEmpty()
                val hasOtherCharacter = targetCharacterIds != null &&
                    assigned.any { it in characterTagIds && it !in targetCharacterIds }
                val characterMatches = when {
                    spec.onlyOtherCharacters -> hasOtherCharacter
                    spec.excludeOtherCharacters -> !hasOtherCharacter
                    else -> true
                }
                includeIds.all { it in assigned } &&
                    (excludeIds.isEmpty() || assigned.none { it in excludeIds }) &&
                    characterMatches &&
                    (!spec.requireAvailableImage || allAssetsByWork[work.id].orEmpty().any { it.available })
            }
            .map { work ->
                work to unsupportedMediaKind(
                    allAssetsByWork[work.id].orEmpty(),
                    nonImageKindsByWork[work.id].orEmpty(),
                )
            }
            .toList()
        val filteredMediaCounts = FilteredMediaCounts(
            video = taggedWorks.count { it.second == "video" },
            gif = taggedWorks.count { it.second == "gif" },
            ugoira = taggedWorks.count { it.second == "ugoira" },
            apng = taggedWorks.count { it.second == "apng" },
            animatedWebp = taggedWorks.count { it.second == "animatedWebp" },
            other = taggedWorks.count { it.second == "other" },
        )
        val allWorks = taggedWorks
            .asSequence()
            .filter { !spec.onlyStaticImages || it.second == null }
            .map { it.first }
            .sortedWith(
                compareByDescending<WorkSummary> { it.createdAt }
                    .thenBy { it.id.asUuidString() },
            )
            .toList()

        val matchedAssets = allWorks.flatMap { work -> allAssetsByWork[work.id].orEmpty() }
        val distinctImageIds = matchedAssets.map { it.assetId }.toSet()
        val availableImageIds = matchedAssets.filter { it.available }.map { it.assetId }.toSet()

        val page = allWorks.drop(offset).take(spec.limit)
        val nextOffset = offset + page.size
        return Result(
            workCount = allWorks.size,
            imageCount = distinctImageIds.size,
            availableImageCount = availableImageIds.size,
            works = page.map { work ->
                val assets = allAssetsByWork[work.id].orEmpty()
                val availableCount = assets.filter { it.available }.map { it.assetId }.toSet().size
                Work(
                    id = work.id,
                    title = work.title,
                    sourceSite = work.source?.site,
                    sourcePost = work.source?.post,
                    imageCount = assets.map { it.assetId }.toSet().size,
                    availableImageCount = availableCount,
                    assets = assets,
                    nonImageMediaKinds = nonImageKindsByWork[work.id].orEmpty(),
                    captionTags = database.works.tags(work.id),
                )
            },
            nextCursor = if (nextOffset < allWorks.size) nextOffset.toString() else null,
            filteredMediaCounts = filteredMediaCounts,
        )
    }

    /** 解析一个标签选择器；兼容别名，但类别必须相符（若调用方指定了类别）。 */
    private fun resolveSelector(selector: TagSelector): Id? {
        val tag = database.tags.resolve(selector.name) ?: return null
        if (selector.category != null && tag.category != selector.category) return null
        return tag.id
    }

    /** 返回 null 表示 include 中有一个标签无法命中（结果集应为空）。 */
    private fun resolveIncludeIds(selectors: List<TagSelector>): Set<Id>? {
        val ids = LinkedHashSet<Id>()
        for (selector in selectors) {
            ids.add(resolveSelector(selector) ?: return null)
        }
        return ids
    }

    private fun resolveExcludeIds(selectors: List<TagSelector>): Set<Id> =
        selectors.mapNotNull(::resolveSelector).toSet()

    private fun acceptedTagsByWork(): Map<Id, Set<Id>> =
        db.searchQueries.selectAcceptedWorkTaggings().executeAsList()
            .groupBy({ it.target_id.toId() }, { it.tag_id.toId() })
            .mapValues { (_, ids) -> ids.toSet() }

    private fun imageSamplePaths(): Map<Pair<Id, Id>, String> {
        val result = LinkedHashMap<Pair<Id, Id>, String>()
        for (row in db.searchQueries.selectWorkImageAssetLocations().executeAsList()) {
            val key = row.work_id.toId() to row.asset_id.toId()
            if (key !in result) result[key] = row.path
        }
        return result
    }

    private fun workImageAssets(samplePaths: Map<Pair<Id, Id>, String>): Map<Id, List<Asset>> {
        val grouped = db.searchQueries.selectWorkImageAssets().executeAsList()
            .groupBy({ it.work_id.toId() }, { it })
        return grouped.mapValues { (workId, rows) ->
            rows.groupBy { it.asset_id.toId() }.map { (assetId, roles) ->
                Asset(
                    assetId = assetId,
                    contentHashHex = ContentHash(roles.first().content_hash).toHex(),
                    byteSize = roles.first().byte_size,
                    roles = roles.map { it.role }.distinct().sorted(),
                    available = roles.first().available_locations > 0,
                    animatedImageKind = animationKind(
                        assetId,
                        samplePaths[workId to assetId],
                    ),
                )
            }
        }
    }

    private fun nonImageMediaKindsByWork(): Map<Id, List<String>> =
        db.searchQueries.selectWorkNonImageAssetKinds().executeAsList()
            .groupBy({ it.work_id.toId() }, { it.media_kind })
            .mapValues { (_, kinds) -> kinds.distinct().sorted() }

    private fun unsupportedMediaKind(assets: List<Asset>, nonImageKinds: List<String>): String? {
        if ("video" in nonImageKinds) return "video"
        if ("archive" in nonImageKinds) return "ugoira"
        val animatedKinds = assets.mapNotNull { it.animatedImageKind }.toSet()
        if ("gif" in animatedKinds) return "gif"
        if ("apng" in animatedKinds) return "apng"
        if ("webp" in animatedKinds) return "animatedWebp"
        if (nonImageKinds.isNotEmpty() || assets.isEmpty()) return "other"
        return null
    }

    private val animationCache = ConcurrentHashMap<String, String>()

    private fun animationKind(assetId: Id, path: String?): String? {
        val key = assetId.asUuidString()
        val cached = animationCache[key]
        if (cached != null) return cached.takeIf { it != STATIC_ANIMATION_CACHE }
        val detected = ImageAnimationDetector.detect(path)
        animationCache[key] = detected ?: STATIC_ANIMATION_CACHE
        return detected
    }

    private fun parseCursor(cursor: String?): Int {
        if (cursor == null) return 0
        val value = cursor.toIntOrNull()
        require(value != null && value >= 0) { "cursor must be a non-negative offset" }
        return value
    }

    companion object {
        /** 训练集导出当前唯一支持的来源；以后支持更多来源时再扩展。 */
        const val TRAINING_SOURCE_SITE = "danbooru"
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 200
        const val DEFAULT_SUGGEST_LIMIT = 20
        const val MAX_SUGGEST_LIMIT = 50
        private const val STATIC_ANIMATION_CACHE = "-"
    }
}
