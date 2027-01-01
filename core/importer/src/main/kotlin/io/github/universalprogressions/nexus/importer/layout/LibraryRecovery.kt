package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * **恢复**：从磁盘重建 DB。
 *
 * 这是整个存储方案的收口 —— `docs/spec/storage-layout.md` §7.1。
 * 设计前提是「路径 + sidecar 为权威，DB 是缓存」（ADR-AND-023），
 * 所以 DB 丢了、App 卸载重装了、用户用别的工具挪过文件，都能从这里回来。
 *
 * ```
 * 库根 → 遍历 → 识别 sidecar（v4 `.nexus-work.json` / `.nexus-pool.json`，以及旧格式）
 *   ↓
 * v4 优先恢复单图 Work 和来源 Pool；同目录有 v4 时旧 sidecar 仅当迁移输入跳过
 *   ↓
 * 旧 v3 sidecar 校验 files[] 的 sha256（旧 v2 仍可读）
 *   ↓
 * asset（sha256 去重）+ location（managed）
 *   ↓
 * work（内部 UUID）+ 成员 + work_source / work_source_tag
 *   ↓
 * 来源标签 → canonical tagging + tagging_origin；手工标签 → manual tagging；
 * artists[] → work_artist
 * ```
 *
 * ## 它不做什么
 *
 * - **不删任何东西**。磁盘是权威，恢复只往 DB 里补。
 * - **不猜 sidecar**。解析不了的文件当普通媒体处理，不中断整次恢复
 *   （遍历陌生目录会遇到各种 json）。
 * - 手工标签按 v3 `user_tags[]` 恢复；collection/自定义排序不在 sidecar 里，
 *   不属于当前数据模型。
 */
class LibraryRecovery(
    private val database: NexusDatabase,
    private val hasher: Hasher,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * 扫描一个库根并重建。
     *
     * @param verifyContent 是否校验 sha256。true 更可靠，但要把所有文件读一遍。
     */
    suspend fun recover(
        root: File,
        verifyContent: Boolean = true,
        onProgress: (RecoveryProgress) -> Unit = {},
    ): RecoveryResult = withContext(Dispatchers.IO) {
        val started = clock()

        // 不能只看 isDirectory：没有「所有文件访问」权限时目录可能还能 stat，
        // 但 listFiles() 返回 null。那样会静默扫出 0 个 sidecar / 0 张图片，
        // 用户等两分钟只看到一个误导性的“恢复 0 个”。
        if (!LibraryRoot.hasListingAccess(root)) {
            return@withContext RecoveryResult(
                root = root,
                worksRecovered = 0,
                assetsLinked = 0,
                unlistedFiles = emptyList(),
                problems = listOf<RecoveryProblem>(RecoveryProblem.RootMissing(root.absolutePath)),
                elapsedMillis = clock() - started,
            )
        }

        val problems = mutableListOf<RecoveryProblem>()
        val unlisted = mutableListOf<File>()
        var worksRecovered = 0
        var poolsRecovered = 0
        var assetsLinked = 0

        // ① 先收集所有 sidecar，并记住它们覆盖了哪些文件。
        //    这样后面才知道哪些媒体文件是「没被任何 sidecar 列出的散装文件」。
        val sidecars = mutableListOf<Pair<File, GallerySidecarV3>>()
        val danbooruPosts = mutableListOf<Pair<File, DanbooruPostSidecar>>()
        val v4Works = mutableListOf<Pair<File, WorkSidecarV4>>()
        val v4Pools = mutableListOf<Pair<File, PoolSidecarV4>>()
        val legacyCandidates = mutableListOf<File>()
        val claimed = mutableSetOf<String>()

        val candidateFiles = LibraryRoot.siteDirs(root).flatMap { siteDir ->
            siteDir.walkTopDown()
                .onEnter { dir -> dir == siteDir || !dir.name.startsWith(".") }
                .filter { it.isFile && isSidecarName(it.name) }
                .toList()
        }
        candidateFiles.forEach { file ->
            val text = runCatching { file.readText() }.getOrNull().orEmpty()
            if (file.name.endsWith(WorkSidecarV4.FILE_SUFFIX, ignoreCase = true)) {
                val decoded = WorkSidecarV4.decodeOrNull(text)
                if (decoded == null) {
                    problems += RecoveryProblem.UnreadableSidecar(file.absolutePath)
                    return@forEach
                }
                v4Works += file to decoded
                val imageName = decoded.asset.name?.takeIf { it.isNotBlank() }
                    ?: file.name.removeSuffix(WorkSidecarV4.FILE_SUFFIX)
                claimed += File(file.parentFile, imageName).absolutePath
                return@forEach
            }
            if (file.name == PoolSidecarV4.FILE_NAME) {
                val decoded = PoolSidecarV4.decodeOrNull(text)
                if (decoded == null) {
                    problems += RecoveryProblem.UnreadableSidecar(file.absolutePath)
                    return@forEach
                }
                v4Pools += file to decoded
                decoded.members.forEach { ref ->
                    val name = ref.name?.takeIf { it.isNotBlank() } ?: return@forEach
                    val media = File(file.parentFile, name)
                    if (media.isFile) claimed += media.absolutePath
                }
                return@forEach
            }
            legacyCandidates += file
        }

        val v4PoolDirs = v4Pools.mapNotNullTo(mutableSetOf()) { it.first.parentFile?.absolutePath }
        val v4WorkDirs = v4Works.mapNotNullTo(mutableSetOf()) { it.first.parentFile?.absolutePath }
        val v4WorkImagePaths = v4Works.mapTo(mutableSetOf()) {
            it.first.absolutePath.removeSuffix(WorkSidecarV4.FILE_SUFFIX)
        }
        legacyCandidates.forEach { file ->
            val text = runCatching { file.readText() }.getOrNull().orEmpty()
            val post = DanbooruPostSidecar.decodeOrNull(text)
            if (post != null) {
                val imagePath = post.file.takeIf { it.isNotBlank() }
                    ?.let { File(file.parentFile, it).absolutePath }
                if (imagePath != null && imagePath in v4WorkImagePaths) {
                    // v4 Work sidecar 已接管这个图片，旧 post sidecar 只做迁移输入。
                    return@forEach
                }
                danbooruPosts += file to post
                if (imagePath != null) claimed += imagePath
                return@forEach
            }

            val dirPath = file.parentFile?.absolutePath.orEmpty()
            if (dirPath in v4PoolDirs || dirPath in v4WorkDirs) {
                // 同目录已有 v4 Pool/Work，旧 v3 `.nexus.json` 不能再次恢复成多成员 Work。
                return@forEach
            }

            val current = GallerySidecarV3.decodeOrNull(text)
            if (current != null) {
                sidecars += file to current
                current.files.forEach { ref ->
                    claimed += File(file.parentFile, ref.name).absolutePath
                }
                return@forEach
            }

            val legacy = LibrarySidecar.decodeOrNull(text)
            if (legacy == null) {
                problems.add(RecoveryProblem.UnreadableSidecar(file.absolutePath))
                return@forEach
            }
            val workId = database.works.findBySource(legacy.site, legacy.workId)?.id
                ?: IdFactory.random()
            val converted = GallerySidecarV3Migration.fromV2WithoutDatabase(legacy, workId)
            sidecars += file to converted
            converted.files.forEach { ref ->
                claimed += File(file.parentFile, ref.name).absolutePath
            }
        }

        onProgress(
            RecoveryProgress(
                sidecars = sidecars.size + danbooruPosts.size,
                // 进度这里按旧格式计数即可；下方仍会处理 v4 sidecar。
                files = claimed.size,
                phase = RecoveryProgress.Phase.Sidecars,
            ),
        )

        // v4 先恢复：Work 先建出来，Pool 的成员可以通过来源域 + hash 复用其 Asset。
        val v4WorkOutcome = recoverV4Works(v4Works, verifyContent)
        worksRecovered += v4WorkOutcome.works
        assetsLinked += v4WorkOutcome.assets
        problems += v4WorkOutcome.problems

        val v4PoolOutcome = recoverV4Pools(v4Pools, verifyContent)
        poolsRecovered += v4PoolOutcome.pools
        assetsLinked += v4PoolOutcome.assets
        problems += v4PoolOutcome.problems

        // ② danbooru：post 级 sidecar → 每个 post 一个 work，按 parent_id 连边。
        //
        // 必须在 library sidecar 之前跑完：连边需要所有 work 都已存在。
        val danbooru = recoverDanbooruPosts(danbooruPosts, verifyContent)
        worksRecovered += danbooru.works
        assetsLinked += danbooru.assets
        problems += danbooru.problems

        if (danbooruPosts.isNotEmpty()) {
            onProgress(
                RecoveryProgress(
                    sidecars = sidecars.size + danbooruPosts.size,
                    files = claimed.size,
                    done = danbooruPosts.size,
                    phase = RecoveryProgress.Phase.Works,
                ),
            )
        }

        // ② 逐个 sidecar 重建 work
        sidecars.forEachIndexed { index, (sidecarFile, sidecar) ->
            when (val outcome = recoverWork(sidecarFile, sidecar, verifyContent)) {
                is WorkOutcome.Recovered -> {
                    worksRecovered++
                    assetsLinked += outcome.assets
                    problems += outcome.problems
                }

                is WorkOutcome.Skipped -> {
                    problems.add(outcome.reason)
                    // 已经收集到的其他问题（如成员缺失、内容不符）一并报上去，
                    // 否则用户只知道「这个 work 没恢复」，不知道原因。
                    problems.addAll(outcome.problems)
                }
            }
            onProgress(
                RecoveryProgress(
                    sidecars = sidecars.size,
                    files = claimed.size,
                    done = index + 1,
                    phase = RecoveryProgress.Phase.Works,
                ),
            )
        }

        // ③ 没被任何 sidecar 列出的媒体文件 → 散装 asset。
        //    它们是「托管目录里的孤儿」：可能是用户手动放进来的，
        //    也可能是 sidecar 被删了。登记但标出来，交给 Doctor。
        root.walkTopDown()
            .onEnter { dir -> dir == root || !dir.name.startsWith(".") }
            .filter { it.isFile && isMedia(it.name) && it.absolutePath !in claimed }
            .forEach { file ->
                val hash = runCatching { hasher.hash(file) }.getOrNull() ?: return@forEach
                linkOrCreate(file, hash, clock(), fileSourceSite = "unknown")
                assetsLinked++
                unlisted += file
            }

        RecoveryResult(
            root = root,
            worksRecovered = worksRecovered,
            poolsRecovered = poolsRecovered,
            assetsLinked = assetsLinked,
            unlistedFiles = unlisted,
            problems = problems,
            elapsedMillis = clock() - started,
        )
    }

    // ------------------------------------------------------------ danbooru

    /**
     * danbooru 的恢复：**一 post 一 work**，关系靠 `parent_id` 重建。
     *
     * ## 为什么必须和导入保持一致
     *
     * [DanbooruTreeImporter] 用 `source = (danbooru, post_id)` 作为幂等键。
     * 恢复如果改用「根 post 做 work 身份」，那么恢复完再导入同一棵树时
     * 会**再建一批新 work**，库就重了。所以这里跟随实现。
     *
     * > 注意：`storage-layout.md` §7.1.2 与 ADR-AND-030 写的是
     * > 「每棵树的根 → 一个 work」，与实现（每个 post 一个 work + `work_edge`）
     * > 不一致。以**实现**为准，文档待修。
     *
     * 见 `docs/spec/storage-layout.md` §7.1.2 的步骤 1–5。
     */
    private suspend fun recoverDanbooruPosts(
        posts: List<Pair<File, DanbooruPostSidecar>>,
        verifyContent: Boolean,
    ): DanbooruOutcome {
        if (posts.isEmpty()) return DanbooruOutcome(0, 0, emptyList())

        val problems = mutableListOf<RecoveryProblem>()
        val now = clock()

        // 哈希是 suspend 的，而事务不是 —— 先在事务外把文件读成 hash。
        val resolved = posts.mapNotNull { (sidecarFile, post) ->
            val image = post.file
                .takeIf { it.isNotBlank() }
                ?.let { File(sidecarFile.parentFile, it) }

            if (image == null || !image.isFile) {
                problems += RecoveryProblem.MissingMember(
                    image?.absolutePath ?: sidecarFile.absolutePath,
                )
                return@mapNotNull null
            }

            val hash = runCatching { hasher.hash(image) }.getOrNull()
            if (hash == null) {
                problems += RecoveryProblem.MissingMember(image.absolutePath)
                return@mapNotNull null
            }

            // sha256 对不上说明文件被换过，不能算作同一个 asset
            if (verifyContent && post.sha256.isNotBlank() && hash.toHex() != post.sha256) {
                problems += RecoveryProblem.ContentMismatch(image.absolutePath, post.sha256)
                return@mapNotNull null
            }

            ResolvedPost(post, sidecarFile, image, hash)
        }

        var linked = 0
        val workIdByPost = HashMap<Long, Id>(resolved.size)

        database.inTransaction {
            resolved.forEach { item ->
                val post = item.sidecar
        val assetId = linkOrCreate(item.image, item.hash, now, SITE_DANBOORU).also { linked++ }

                val existing = database.works.findBySource(SITE_DANBOORU, post.postId.toString())
                val workId = existing?.id ?: run {
                    val id = IdFactory.random()
                    database.works.insert(
                        Work(
                            id = id,
                            title = danbooruTitleOf(post),
                            kind = WorkKind.Standalone,
                            createdAt = post.fetchedAt.takeIf { it > 0 } ?: now,
                            source = WorkSource(SITE_DANBOORU, post.postId.toString()),
                            layout = WorkLayout.Flat,
                            sidecarPath = item.sidecarFile.absolutePath,
                        ),
                    )
                    id
                }

                workIdByPost[post.postId] = workId
                database.works.addAsset(workId, assetId, WorkAssetRole.Page)

                val workSource = database.works.sources(workId)
                    .firstOrNull { it.site == SITE_DANBOORU && it.sourceId == post.postId.toString() }
                workSource?.let { source ->
                    database.works.updateSourceMetadata(
                        source.id,
                        post.url.ifBlank { null } ?: source.url,
                        DanbooruPostSidecar.encode(post),
                        post.fetchedAt.takeIf { it > 0 } ?: source.fetchedAt,
                    )
                }

                // 标签：词表里没有的也会新建为来源标签（importer.md §2.2）
                post.tags.forEach { tag ->
                    val entity = database.tags.resolveOrCreate(tag.name, tag.category) ?: return@forEach
                    database.taggings.upsert(
                        Tagging(
                            targetKind = TagTargetKind.Work,
                            targetId = workId,
                            tagId = entity.id,
                            source = TagSource.Import,
                            review = TagReview.Accepted,
                            createdAt = now,
                        ),
                    )
                    workSource?.let { source ->
                        database.works.addSourceTag(
                            workSourceId = source.id,
                            tagId = entity.id,
                            rawName = tag.name,
                            rawCategory = tag.category,
                        )
                        database.taggings.addOrigin(
                            TaggingOrigin(
                                targetKind = TagTargetKind.Work,
                                targetId = workId,
                                tagId = entity.id,
                                source = TagSource.Import,
                                workSourceId = source.id,
                            ),
                        )
                    }
                }
            }

            // 连边要等所有 work 都建好 —— 父帖的 sidecar 可能排在子帖后面。
            resolved.forEach { item ->
                val parentPostId = item.sidecar.parentId ?: return@forEach
                val parentWork = workIdByPost[parentPostId] ?: return@forEach
                val childWork = workIdByPost[item.sidecar.postId] ?: return@forEach
                database.works.addEdge(parentWork, childWork)
            }
        }

        // 计数口径与 nhentai 那条路径一致：**处理成功**的 work 数，
        // 不管它是新建的还是复用的 —— 重跑恢复时不该显示「恢复了 0 个」。
        return DanbooruOutcome(resolved.size, linked, problems)
    }

    /** 校验通过、可以入库的一条 post。 */
    private data class ResolvedPost(
        val sidecar: DanbooruPostSidecar,
        val sidecarFile: File,
        val image: File,
        val hash: ContentHash,
    )

    private data class DanbooruOutcome(
        val works: Int,
        val assets: Int,
        val problems: List<RecoveryProblem>,
    )

    // ------------------------------------------------------------ v4 sidecar

    private data class ResolvedV4Work(
        val sidecarFile: File,
        val sidecar: WorkSidecarV4,
        val image: File,
        val hash: ContentHash,
        val workId: Id,
    )

    private data class V4WorkOutcome(
        val works: Int,
        val assets: Int,
        val problems: List<RecoveryProblem>,
    )

    private suspend fun recoverV4Works(
        entries: List<Pair<File, WorkSidecarV4>>,
        verifyContent: Boolean,
    ): V4WorkOutcome {
        if (entries.isEmpty()) return V4WorkOutcome(0, 0, emptyList())
        val problems = mutableListOf<RecoveryProblem>()
        val now = clock()
        val resolved = entries.mapNotNull { (sidecarFile, sidecar) ->
            val workId = Id.fromUuidString(sidecar.work.id) ?: run {
                problems += RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath)
                return@mapNotNull null
            }
            val dir = sidecarFile.parentFile ?: run {
                problems += RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath)
                return@mapNotNull null
            }
            val sourceConflict = sidecar.sources.any { source ->
                if (source.site.isBlank() || source.sourceKind.isBlank() || source.sourceId.isBlank()) {
                    false
                } else {
                    val owner = database.works.findSource(
                        source.site,
                        source.sourceKind,
                        source.sourceId,
                    )
                    owner != null && owner.workId != workId
                }
            }
            if (sourceConflict) {
                problems += RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath)
                return@mapNotNull null
            }
            val imageName = sidecar.asset.name?.takeIf { it.isNotBlank() }
                ?: sidecarFile.name.removeSuffix(WorkSidecarV4.FILE_SUFFIX)
            val image = File(dir, imageName)
            if (!image.isFile) {
                problems += RecoveryProblem.MissingMember(image.absolutePath)
                return@mapNotNull null
            }
            val hash = runCatching { hasher.hash(image) }.getOrNull() ?: run {
                problems += RecoveryProblem.MissingMember(image.absolutePath)
                return@mapNotNull null
            }
            if (verifyContent && hash.toHex() != sidecar.asset.sha256) {
                problems += RecoveryProblem.ContentMismatch(image.absolutePath, sidecar.asset.sha256)
                return@mapNotNull null
            }
            ResolvedV4Work(sidecarFile, sidecar, image, hash, workId)
        }

        var linked = 0
        var recovered = 0
        database.inTransaction {
            resolved.forEach { item ->
                val membersBefore = database.works.members(item.workId)
                    .map { it.assetId }
                    .distinct()
                val site = item.sidecar.asset.fileSourceSite.ifBlank { "unknown" }
                val assetId = linkOrCreate(item.image, item.hash, now, site).also { linked++ }
                if (membersBefore.any { it != assetId }) {
                    problems += RecoveryProblem.WorkAssetConflict(item.sidecarFile.absolutePath)
                    return@forEach
                }
                if (database.works.findById(item.workId) == null) {
                    database.works.insert(
                        Work(
                            id = item.workId,
                            title = item.sidecar.work.title.ifBlank { item.workId.asUuidString() },
                            kind = WorkKind.Standalone,
                            createdAt = item.sidecar.work.createdAt.takeIf { it > 0 } ?: now,
                            layout = WorkLayout.Flat,
                            folderPath = item.image.parentFile?.absolutePath,
                            sidecarPath = item.sidecarFile.absolutePath,
                        ),
                    )
                }
                database.works.addAsset(item.workId, assetId, WorkAssetRole.Page)

                item.sidecar.sources.forEach { source ->
                    if (source.site.isBlank() || source.sourceKind.isBlank() || source.sourceId.isBlank()) {
                        return@forEach
                    }
                    val record = database.works.addSource(
                        workId = item.workId,
                        site = source.site,
                        sourceKind = source.sourceKind,
                        sourceId = source.sourceId,
                        url = source.url.ifBlank { null },
                        metadataJson = source.metadata?.toString(),
                        fetchedAt = source.fetchedAt.takeIf { it > 0 },
                        createdAt = now,
                    )
                    if (source.url.isNotBlank() || source.metadata != null || source.fetchedAt > 0) {
                        database.works.updateSourceMetadata(
                            record.id,
                            source.url.ifBlank { record.url },
                            source.metadata?.toString() ?: record.metadataJson,
                            source.fetchedAt.takeIf { it > 0 } ?: record.fetchedAt,
                        )
                    }
                    source.tags.forEach { tag ->
                        val entity = canonicalTagFor(source.site, tag.rawName, tag.rawCategory)
                        database.works.addSourceTag(
                            workSourceId = record.id,
                            tagId = entity?.id,
                            rawName = tag.rawName,
                            rawCategory = tag.rawCategory,
                            translatedName = tag.translatedName,
                            sourceTagId = tag.sourceTagId,
                        )
                        if (entity != null) {
                            database.taggings.upsert(
                                Tagging(
                                    targetKind = TagTargetKind.Work,
                                    targetId = item.workId,
                                    tagId = entity.id,
                                    source = TagSource.Import,
                                    review = TagReview.Accepted,
                                    createdAt = now,
                                ),
                            )
                            database.taggings.addOrigin(
                                TaggingOrigin(
                                    targetKind = TagTargetKind.Work,
                                    targetId = item.workId,
                                    tagId = entity.id,
                                    source = TagSource.Import,
                                    workSourceId = record.id,
                                ),
                            )
                        }
                    }
                }
                item.sidecar.artists
                    .filterNot { it.origin.equals("manual", ignoreCase = true) }
                    .forEach { artist ->
                        database.artists.bindWorkArtist(
                            workId = item.workId,
                            artistId = artist.artistId,
                            origin = artist.origin,
                            createdAt = now,
                        )
                    }
                recovered++
            }
            resolved.forEach { item ->
                item.sidecar.sourceParents.forEach { parent ->
                    val parentWorkId = database.works.findSource(
                        parent.site,
                        parent.sourceKind,
                        parent.sourceId,
                    )?.workId
                    when {
                        parentWorkId == null -> problems += RecoveryProblem.UnresolvedSourceParent(
                            sidecarPath = item.sidecarFile.absolutePath,
                            site = parent.site,
                            sourceKind = parent.sourceKind,
                            sourceId = parent.sourceId,
                        )
                        parentWorkId != item.workId ->
                            database.works.addEdge(parentWorkId, item.workId)
                    }
                }
            }
        }
        return V4WorkOutcome(recovered, linked, problems)
    }

    private data class V4MemberPlan(
        val ref: SidecarAssetRefV4,
        val hash: ContentHash,
        val existingAssetId: Id?,
        val file: File?,
    )

    private data class V4PoolOutcome(
        val pools: Int,
        val assets: Int,
        val problems: List<RecoveryProblem>,
    )

    private suspend fun recoverV4Pools(
        entries: List<Pair<File, PoolSidecarV4>>,
        verifyContent: Boolean,
    ): V4PoolOutcome {
        if (entries.isEmpty()) return V4PoolOutcome(0, 0, emptyList())
        val problems = mutableListOf<RecoveryProblem>()
        val now = clock()
        var pools = 0
        var linked = 0
        entries.forEach { (sidecarFile, sidecar) ->
            val poolId = Id.fromUuidString(sidecar.pool.id) ?: run {
                problems += RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath)
                return@forEach
            }
            val kind = runCatching { PoolKind.fromWireName(sidecar.pool.kind) }.getOrNull() ?: run {
                problems += RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath)
                return@forEach
            }
            val sourceConflict = sidecar.sources.any { source ->
                val owner = database.pools.findBySource(source.site, source.sourceKind, source.sourceId)
                owner != null && owner.id != poolId
            }
            if (sourceConflict) {
                problems += RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath)
                return@forEach
            }

            val dir = sidecarFile.parentFile
            val plans = mutableListOf<V4MemberPlan>()
            sidecar.members.forEach { ref ->
                val hash = contentHashFromHex(ref.sha256)
                if (hash == null) {
                    problems += RecoveryProblem.MissingMember(
                        File(dir, ref.name ?: ref.sha256).absolutePath,
                    )
                    return@forEach
                }
                val existing = database.assets.findByHash(ref.fileSourceSite, hash)
                if (existing != null) {
                    plans += V4MemberPlan(ref, hash, existing.id, null)
                    return@forEach
                }
                val local = ref.name?.takeIf { it.isNotBlank() }
                    ?.let { File(dir, it) }
                    ?.takeIf { it.isFile }
                if (local == null) {
                    problems += RecoveryProblem.MissingMember(
                        File(dir, ref.name ?: ref.sha256).absolutePath,
                    )
                    return@forEach
                }
                val actual = runCatching { hasher.hash(local) }.getOrNull()
                if (actual == null) {
                    problems += RecoveryProblem.MissingMember(local.absolutePath)
                    return@forEach
                }
                if (verifyContent && actual.toHex() != ref.sha256) {
                    problems += RecoveryProblem.ContentMismatch(local.absolutePath, ref.sha256)
                    return@forEach
                }
                plans += V4MemberPlan(ref, actual, null, local)
            }
            if (plans.isEmpty()) {
                problems += RecoveryProblem.WorkWithoutFiles(sidecarFile.absolutePath)
                return@forEach
            }

            database.inTransaction {
                val existingPool = database.pools.findById(poolId)
                if (existingPool == null) {
                    database.pools.insert(
                        Pool(
                            id = poolId,
                            title = sidecar.pool.title.ifBlank { poolId.asUuidString() },
                            kind = kind,
                            authority = PoolAuthority.Source,
                            createdAt = sidecar.pool.createdAt.takeIf { it > 0 } ?: now,
                            sidecarPath = sidecarFile.absolutePath,
                        ),
                    )
                } else if (existingPool.sidecarPath != sidecarFile.absolutePath) {
                    database.pools.update(
                        existingPool.copy(sidecarPath = sidecarFile.absolutePath),
                    )
                }
                val assetIds = plans.map { plan ->
                    plan.existingAssetId ?: linkOrCreate(
                        plan.file!!,
                        plan.hash,
                        now,
                        plan.ref.fileSourceSite.ifBlank { "unknown" },
                    ).also { linked++ }
                }
                if (existingPool == null) {
                    database.pools.replaceMembers(poolId, assetIds)
                } else {
                    assetIds.forEach { database.pools.addMember(poolId, it) }
                }

                val mappedTagIds = mutableListOf<Id>()
                sidecar.sources.forEach { source ->
                    val existingSource = database.pools.sourcesOf(poolId).firstOrNull {
                        it.site == source.site &&
                            it.sourceKind == source.sourceKind &&
                            it.sourceId == source.sourceId
                    }
                    val sourceId = existingSource?.id ?: IdFactory.random()
                    if (existingSource == null) {
                        database.pools.addSource(
                            PoolSourceRecord(
                                id = sourceId,
                                poolId = poolId,
                                site = source.site,
                                sourceKind = source.sourceKind,
                                sourceId = source.sourceId,
                                url = source.url.ifBlank { null },
                                metadataJson = source.metadata?.toString(),
                                fetchedAt = source.fetchedAt.takeIf { it > 0 },
                                createdAt = now,
                            ),
                        )
                    } else {
                        database.pools.updateSource(
                            existingSource.id,
                            source.url.ifBlank { null },
                            source.metadata?.toString(),
                            source.fetchedAt.takeIf { it > 0 },
                        )
                    }
                    val tags = source.tags.map { tag ->
                        val entity = canonicalTagFor(source.site, tag.rawName, tag.rawCategory)
                        entity?.id?.let { mappedTagIds += it }
                        PoolSourceTag(
                            id = IdFactory.random(),
                            poolSourceId = sourceId,
                            rawName = tag.rawName,
                            rawCategory = tag.rawCategory,
                            translatedName = tag.translatedName,
                            sourceTagId = tag.sourceTagId,
                            mappedTagId = entity?.id,
                        )
                    }
                    database.pools.replaceSourceTags(sourceId, tags)
                }
                if (sidecar.sources.isNotEmpty()) {
                    database.taggings.deleteBySource(
                        TagTargetKind.Pool,
                        poolId,
                        TagSource.Import,
                    )
                    mappedTagIds.distinct().forEach { tagId ->
                        database.taggings.upsert(
                            Tagging(
                                targetKind = TagTargetKind.Pool,
                                targetId = poolId,
                                tagId = tagId,
                                source = TagSource.Import,
                                review = TagReview.Accepted,
                                createdAt = now,
                            ),
                        )
                    }
                }
                sidecar.artists
                    .filterNot { it.origin.equals("manual", ignoreCase = true) }
                    .forEach { artist ->
                        database.pools.bindSourceArtist(
                            poolId = poolId,
                            artistId = artist.artistId,
                            origin = artist.origin,
                            confirmed = true,
                            createdAt = now,
                        )
                    }
            }
            pools++
        }
        return V4PoolOutcome(pools, linked, problems)
    }

    private fun contentHashFromHex(hex: String): ContentHash? {
        val normalized = hex.trim().lowercase()
        if (normalized.length != 64) return null
        return runCatching {
            ContentHash(
                ByteArray(32) { index ->
                    normalized.substring(index * 2, index * 2 + 2).toInt(16).toByte()
                },
            )
        }.getOrNull()
    }

    /**
     * danbooru 的 work 标题：优先「版权 · 画师」，与 [DanbooruTreeImporter] 一致。
     *
     * danbooru 的 post 本来就没有标题字段，这是站点性质，不是我们漏了。
     */
    private fun danbooruTitleOf(post: DanbooruPostSidecar): String {
        val artist = post.tags.firstOrNull { it.category == "artist" }?.name
        val copyright = post.tags.firstOrNull { it.category == "copyright" }?.name
        return when {
            artist != null && copyright != null -> "$copyright · $artist"
            artist != null -> artist
            copyright != null -> copyright
            post.title.isNotBlank() -> post.title
            else -> "post ${post.postId}"
        }
    }

    // ------------------------------------------------------------ 单个 work

    private sealed interface WorkOutcome {
        data class Recovered(val assets: Int, val problems: List<RecoveryProblem>) : WorkOutcome

        /**
         * 这个 work 没能恢复。
         *
         * @param problems 除了 [reason] 之外**已经收集到的**问题（如成员缺失、
         *   内容不符）。不带出去的话，用户只会看到「没有文件」，看不到原因。
         */
        data class Skipped(
            val reason: RecoveryProblem,
            val problems: List<RecoveryProblem> = emptyList(),
        ) : WorkOutcome
    }

    private suspend fun recoverWork(
        sidecarFile: File,
        sidecar: GallerySidecarV3,
        verifyContent: Boolean,
    ): WorkOutcome {
        val dir = sidecarFile.parentFile
            ?: return WorkOutcome.Skipped(RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath))
        val workId = Id.fromUuidString(sidecar.work.id)
            ?: return WorkOutcome.Skipped(
                RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath),
            )

        val problems = mutableListOf<RecoveryProblem>()

        // 先按 sidecar 的清单找出磁盘上存在的成员
        val present = sidecar.files
            .map { ref -> File(dir, ref.name) to ref }
            .filter { (file, _) -> file.isFile }

        val missing = sidecar.files.map { it.name }.toSet() -
            present.map { it.second.name }.toSet()
        missing.forEach { problems.add(RecoveryProblem.MissingMember(File(dir, it).absolutePath)) }

        if (present.isEmpty()) {
            return WorkOutcome.Skipped(
                RecoveryProblem.WorkWithoutFiles(sidecarFile.absolutePath),
                problems.toList(),
            )
        }

        // 校验：sha256 对不上说明文件被替换过，不能算作同一个 asset。
        // v3 不再存 size，因此 verifyContent=false 时只能相信 sidecar 的清单。
        val verified = present.filter { (file, ref) ->
            val ok = if (verifyContent) {
                runCatching { hasher.hash(file).toHex() }.getOrNull() == ref.sha256
            } else {
                true
            }
            if (!ok) problems.add(RecoveryProblem.ContentMismatch(file.absolutePath, ref.sha256))
            ok
        }

        if (verified.isEmpty()) {
            // 已经收集的 problems（含 ContentMismatch）必须一起带出去，
            // 否则用户只看到「没有文件」，看不到「为什么」 (踩过)。
            return WorkOutcome.Skipped(
                RecoveryProblem.WorkWithoutFiles(sidecarFile.absolutePath),
                problems.toList(),
            )
        }

        val now = clock()

        // 哈希是 suspend 的，而 `inTransaction` 的 lambda 不是 ——
        // 所以先在事务**外**把文件读成 hash，再一次性入库。
        val hashedFiles = verified.mapNotNull { (file, _) ->
            runCatching { hasher.hash(file) }.getOrNull()?.let { file to it }
        }

        if (hashedFiles.isEmpty()) {
            return WorkOutcome.Skipped(
                RecoveryProblem.WorkWithoutFiles(sidecarFile.absolutePath),
                problems.toList(),
            )
        }

        // 同一远程来源身份只能属于一个 Work。sidecar 的 Work UUID 与库中已有的
        // 另一条来源归属冲突时拒绝恢复，避免 addSource 抛异常打断整次恢复。
        sidecar.sources.firstOrNull()?.let { source ->
            val owner = database.works.findSource(source.site, source.sourceKind, source.sourceId)
            if (owner != null && owner.workId != workId) {
                return WorkOutcome.Skipped(
                    RecoveryProblem.UnreadableSidecar(sidecarFile.absolutePath),
                    problems.toList(),
                )
            }
        }

        var linked = 0

        database.inTransaction {
            val assetIds = hashedFiles.map { (file, hash) ->
                linkOrCreate(file, hash, now, sidecar.fileSourceSite).also { linked++ }
            }

            if (assetIds.isEmpty()) return@inTransaction

            // 内部 UUID 是 v3 的身份。重跑时按它复用，不再按站内 id 生成新 Work。
            if (database.works.findById(workId) == null) {
                database.works.insert(
                    Work(
                        id = workId,
                        title = sidecar.work.title.ifBlank { sidecar.work.id },
                        kind = WorkKind.fromWireName(sidecar.work.kind),
                        createdAt = sidecar.sources.firstOrNull()?.fetchedAt
                            ?.takeIf { it > 0 } ?: now,
                        source = null,
                        // 形态看 sidecar 文件名：`.nexus.json` 只在多文件 work 的目录里
                        layout = if (sidecarFile.name == LibraryPath.SIDECAR_FOLDER_NAME) {
                            WorkLayout.Folder
                        } else {
                            WorkLayout.Flat
                        },
                        folderPath = dir.absolutePath,
                        sidecarPath = sidecarFile.absolutePath,
                    ),
                )
            }

            // v3 files[] 的数组顺序就是页序；恢复时同时回写 position。
            assetIds.forEachIndexed { index, assetId ->
                database.works.addAsset(workId, assetId, WorkAssetRole.Page, position = index)
                database.works.setAssetPosition(workId, assetId, WorkAssetRole.Page, index)
            }

            // 来源元数据、原始标签、导入投影和 provenance 一起恢复。
            sidecar.sources.forEach { source ->
                if (source.site.isBlank() || source.sourceKind.isBlank() || source.sourceId.isBlank()) {
                    return@forEach
                }
                val record = database.works.addSource(
                    workId = workId,
                    site = source.site,
                    sourceKind = source.sourceKind,
                    sourceId = source.sourceId,
                    url = source.url.ifBlank { null },
                    metadataJson = source.metadata?.toString(),
                    fetchedAt = source.fetchedAt.takeIf { it > 0 },
                )
                if (source.url.isNotBlank() || source.metadata != null || source.fetchedAt > 0) {
                    database.works.updateSourceMetadata(
                        record.id,
                        source.url.ifBlank { record.url },
                        source.metadata?.toString() ?: record.metadataJson,
                        source.fetchedAt.takeIf { it > 0 } ?: record.fetchedAt,
                    )
                }

                source.tags.forEach { tag ->
                    val entity = canonicalTagFor(source.site, tag.rawName, tag.rawCategory)
                    database.works.addSourceTag(
                        workSourceId = record.id,
                        tagId = entity?.id,
                        rawName = tag.rawName,
                        rawCategory = tag.rawCategory,
                        translatedName = tag.translatedName,
                        sourceTagId = tag.sourceTagId,
                    )
                    if (entity != null) {
                        database.taggings.upsert(
                            Tagging(
                                targetKind = TagTargetKind.Work,
                                targetId = workId,
                                tagId = entity.id,
                                source = TagSource.Import,
                                review = TagReview.Accepted,
                                createdAt = now,
                            ),
                        )
                        database.taggings.addOrigin(
                            TaggingOrigin(
                                targetKind = TagTargetKind.Work,
                                targetId = workId,
                                tagId = entity.id,
                                source = TagSource.Import,
                                workSourceId = record.id,
                            ),
                        )
                    }
                }
            }

            // 手工标签是用户数据，v3 按 canonical 名称/分类保存。
            sidecar.userTags.forEach { userTag ->
                val entity = database.tags.resolveOrCreate(userTag.name, userTag.category)
                    ?: return@forEach
                database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Work,
                        targetId = workId,
                        tagId = entity.id,
                        source = TagSource.Manual,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
            }

            // artist 资料可重新联网获取；关系本身按稳定 artist_id 恢复。
            sidecar.artists.forEach { artist ->
                database.artists.bindWorkArtist(
                    workId = workId,
                    artistId = artist.artistId,
                    origin = artist.origin,
                    confirmed = true,
                    createdAt = now,
                )
            }
        }

        return WorkOutcome.Recovered(assets = linked, problems = problems)
    }

    /**
     * 从来源原始标签恢复 canonical 投影。
     *
     * 旧运行时对 nhentai/e-hentai 会把任意来源标签建成统一词表标签，重建时保留
     * 这一行为；Pixiv 只接受已经由词表/alias/映射服务解析出来的 canonical 标签，
     * 不能把日文原始标签直接当作 Danbooru canonical。
     */
    private fun canonicalTagFor(site: String, rawName: String, rawCategory: String?): Tag? =
        if (site.equals("pixiv", ignoreCase = true)) {
            database.tags.resolve(rawName)
        } else {
            database.tags.resolveOrCreate(
                rawName,
                canonicalCategoryFor(site, rawCategory),
            )
        }

    private fun canonicalCategoryFor(site: String, rawCategory: String?): String {
        val raw = rawCategory?.lowercase()
        return when (site.lowercase()) {
            "nhentai", "e-hentai", "exhentai" -> when (raw) {
                "artist" -> "artist"
                "parody", "series" -> "copyright"
                "character" -> "character"
                else -> "general"
            }
            else -> raw?.takeIf {
                it in setOf("general", "artist", "copyright", "character", "meta")
            } ?: "general"
        }
    }

    // ------------------------------------------------------------ asset

    /** 登记一个文件为 asset + location；已存在则只补 location。 */
    private fun linkOrCreate(
        file: File,
        hash: ContentHash,
        now: Long,
        fileSourceSite: String,
    ): Id {
        val asset = database.assets.findByHash(fileSourceSite, hash) ?: run {
            val created = Asset(
                id = IdFactory.random(),
                contentHash = hash,
                indexedAt = now,
                byteSize = file.length(),
                mediaKind = mediaKindOf(file.name),
                fileSourceSite = fileSourceSite,
            )
            database.assets.insert(created)
            created
        }

        val existing = database.assets.findLocation(deviceId, file.absolutePath)
        if (existing == null) {
            val hasPrimary = database.assets.locationsOf(asset.id).any { it.isPrimary }
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = asset.id,
                    deviceId = deviceId,
                    path = file.absolutePath,
                    rootId = rootId,
                    size = file.length(),
                    mtimeSeconds = file.lastModified() / 1000L,
                    kind = LocationKind.Managed,
                    isPrimary = !hasPrimary,
                    isMissing = false,
                    lastSeenRun = 0L,
                ),
            )
        } else {
            // 位置已经在，但状态可能是旧的。
            //
            // 我们刚刚才把这个文件读出来算过 hash —— 它在磁盘上，
            // 那 is_missing 就不能是 1（真机上踩过：文件在、DB 说丢了）。
            if (existing.isMissing) {
                database.assets.setMissing(existing.id, missing = false)
            }

            // 主位置如果指向一个已经不存在的文件，把这个**已验证存在**的顶上。
            // 否则 work 的成员路径会一直解析到那个不存在的副本。
            val primary = database.assets.locationsOf(asset.id).firstOrNull { it.isPrimary }
            val primaryMissing = primary != null && !File(primary.path).isFile
            if (!existing.isPrimary && primaryMissing) {
                database.assets.promoteToPrimary(asset.id, existing.id)
            }
        }

        return asset.id
    }

    // ------------------------------------------------------------ 命名/类型

    private fun isSidecarName(name: String): Boolean =
        name == LibraryPath.SIDECAR_FOLDER_NAME ||
            name == PoolSidecarV4.FILE_NAME ||
            name.endsWith(WorkSidecarV4.FILE_SUFFIX, ignoreCase = true) ||
            (name.endsWith(".json", ignoreCase = true) && !name.startsWith("."))

    private fun isMedia(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in MEDIA_EXTENSIONS

    private fun mediaKindOf(name: String): MediaKind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            in IMAGE_EXTENSIONS -> MediaKind.Image
            in VIDEO_EXTENSIONS -> MediaKind.Video
            in AUDIO_EXTENSIONS -> MediaKind.Audio
            else -> MediaKind.Other
        }
    }

    // ------------------------------------------------------------ 结果

    data class RecoveryProgress(
        val sidecars: Int,
        val files: Int,
        val done: Int = 0,
        val phase: Phase = Phase.Sidecars,
    ) {
        enum class Phase { Sidecars, Works }
    }

    data class RecoveryResult(
        val root: File,
        val worksRecovered: Int,
        val poolsRecovered: Int = 0,
        val assetsLinked: Int,
        /**
         * 托管目录里**没被任何 sidecar 列出**的媒体文件。
         *
         * 不是错误，但值得让用户知道：可能是用户自己放进来的，
         * 也可能是 sidecar 被删了。交给 Doctor 展示。
         */
        val unlistedFiles: List<File>,
        val problems: List<RecoveryProblem>,
        val elapsedMillis: Long,
    )

    companion object {
        /** 与 [DanbooruPostSidecar.SITE] 一致；`work.source` 用的就是这个字符串。 */
        private const val SITE_DANBOORU = "danbooru"

        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif")
        val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mkv", "avi", "mov")
        val AUDIO_EXTENSIONS = setOf("mp3", "flac", "ogg", "m4a", "wav")
        val MEDIA_EXTENSIONS = IMAGE_EXTENSIONS + VIDEO_EXTENSIONS + AUDIO_EXTENSIONS
    }
}

/**
 * 恢复过程中的问题。**不抛异常** —— 一个坏文件不能杀死整次恢复。
 *
 * 放在顶层而不是嵌在 `LibraryRecovery` 里：
 * [LibraryRecovery.RecoveryResult] 也要引用它，同级嵌套类之间
 * 互相引用在 Kotlin 里会解析到错误的作用域（踩过）。
 */
sealed interface RecoveryProblem {
    /** 库根不存在或不是目录。 */
    data class RootMissing(val path: String) : RecoveryProblem

    /** sidecar 读不出来或格式不认识。 */
    data class UnreadableSidecar(val path: String) : RecoveryProblem

    /** sidecar 里的成员一个都不在磁盘上。 */
    data class WorkWithoutFiles(val path: String) : RecoveryProblem

    /** sidecar 列出了这个成员，但磁盘上没有。 */
    data class MissingMember(val path: String) : RecoveryProblem

    /** 磁盘文件的 sha256 与 sidecar 不符 —— 内容被替换了。 */
    data class ContentMismatch(
        val path: String,
        val expectedSha256: String,
    ) : RecoveryProblem

    /** v4 Work sidecar 指向的 Asset 已被另一个 Work 占用。 */
    data class WorkAssetConflict(val path: String) : RecoveryProblem

    /** v4 Work sidecar 声明的来源父引用在库中找不到对应 Work。 */
    data class UnresolvedSourceParent(
        val sidecarPath: String,
        val site: String,
        val sourceKind: String,
        val sourceId: String,
    ) : RecoveryProblem
}
