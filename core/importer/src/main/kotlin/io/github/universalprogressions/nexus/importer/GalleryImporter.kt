package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.ExternalRef
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 把一个「已存在的 gallery 文件夹 + 它的 nhentai.json」导入库。
 *
 * ## 这条流程在做什么
 *
 * 用户手上已经有图片了（可能来自 nhentai 官方下载，也可能是别处拿到的
 * 去广告纯净版）。我们不下载任何东西，只做**登记与打标**：
 *
 * ```
 * 目录里的每个图片文件 → 算 hash → 一个 Asset + 一条 AssetLocation
 * 整个目录          → 一个 Work（kind = Sequence）
 * 旁车里的每个 tag   → 一条 Tagging，打在 **Work** 上
 * 旁车本身          → 一条 ExternalRef，记「这个 work 来自 nhentai 的哪个 gallery」
 * ```
 *
 * ## 为什么标签打在 Work 上而不是每个 Asset
 *
 * 一本漫画的标签（原作、画师、角色）描述的是**整本**，不是某一页。
 * 打在 18 个 asset 上会产生 18 倍冗余，而且搜索时归并成 work 卡片的逻辑会变复杂
 * （见 docs/spec/search.md §1「不自动继承」）。
 *
 * ## 幂等
 *
 * - 内容相同的文件：hash 命中就复用已有 asset，只加 location；
 * - 同一 `(site, post, page)` 的 external_ref：更新而不是新增；
 * - 同一 work 重复导入：会新建一个 work（work 没有天然唯一键）。
 *   重导前应该先删旧的 —— 这个策略留给调用方，导入器不擅自删除。
 */
class GalleryImporter(
    private val database: NexusDatabase,
    private val hasher: Hasher,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * 导入一个目录。
     *
     * @param folder 含图片文件的目录。
     * @param sidecar 已经解析好的旁车。
     * @param sidecarFile 旁车文件本身，用于写 external_ref 的 payload。
     * @param runId 本次扫描的 run id，写入 location 的 `last_seen_run`。
     */
    suspend fun import(
        folder: File,
        sidecar: NhentaiSidecar,
        sidecarFile: File,
        runId: Long = 0L,
    ): ImportResult = withContext(Dispatchers.IO) {
        val started = clock()

        val files = listFilesInPageOrder(folder)

        val imported = mutableListOf<ImportedAsset>()
        val skipped = mutableListOf<SkippedFile>()

        // ── 1. 每个文件 → Asset + Location ───────────────────────────────
        //
        // 算 hash 是这里最慢的一步，用批量接口并发跑。
        val hashable = files.filter { it.canRead() }
        files.filterNot { it.canRead() }.forEach {
            skipped += SkippedFile(it, SkippedFile.Reason.Unreadable, "cannot read")
        }

        val batch = hasher.hashAll(hashable)

        batch.errors.forEach { err ->
            skipped += SkippedFile(
                err.file,
                when (err.reason) {
                    io.github.universalprogressions.nexus.hashing.HashError.Reason.NotFound ->
                        SkippedFile.Reason.Unreadable
                    else -> SkippedFile.Reason.HashFailed
                },
                err.message,
            )
        }

        val now = clock()
        val workId = IdFactory.random()

        database.inTransaction {
            // ── 2. Work（先建，后面 tagging 要挂在它上面）────────────────
            //
            // **归属 = Original，形态 = Folder**：
            // - 用户指定的是自己已有的目录，我们只登记，**没资格删文件**；
            // - 一本漫画的图片都在同一个目录里，形态自然是 folder。
            //
            // 这两个值以前被塞进一个枚举（folder_per_work），
            // 拆开后才能表达「就地的目录」这种组合。
            database.works.insert(
                Work(
                    id = workId,
                    title = sidecar.displayTitle,
                    kind = WorkKind.Sequence,
                    createdAt = now,
                    source = WorkSource(
                        site = NhentaiSidecar.SITE,
                        post = sidecar.galleryId.toString(),
                    ),
                    layout = WorkLayout.Folder,
                    folderPath = folder.absolutePath,
                    sidecarPath = sidecarFile.absolutePath,
                ),
            )
            val workSource = database.works.findSource(
                NhentaiSidecar.SITE,
                "gallery",
                sidecar.galleryId.toString(),
            )

            // ── 3. asset / location ────────────────────────────────────
            batch.hashes.forEach { (file, hash) ->
                val existing = database.assets.findByHash(NhentaiSidecar.SITE, hash)
                val assetId: Id

                if (existing != null) {
                    assetId = existing.id
                    imported += ImportedAsset(assetId, file, reused = true)
                } else {
                    val asset = Asset(
                        id = IdFactory.random(),
                        contentHash = hash,
                        indexedAt = now,
                        byteSize = file.length(),
                        mediaKind = MediaKind.Image,
                        fileSourceSite = NhentaiSidecar.SITE,
                    )
                    database.assets.insert(asset)
                    assetId = asset.id
                    imported += ImportedAsset(assetId, file, reused = false)
                }

                // 同一 (device, path) 已存在就跳过 —— schema 有唯一索引
                if (database.assets.findLocation(deviceId, file.absolutePath) == null) {
                    // 每个 asset **最多一个** primary（部分唯一索引 location_one_primary）。
                    // 复用的 asset 可能已在别处有一个 primary，所以只给第一个位置置位。
                    val hasPrimary = existing != null &&
                        database.assets.locationsOf(assetId).any { it.isPrimary }

                    database.assets.insertLocation(
                        AssetLocation(
                            id = IdFactory.random(),
                            assetId = assetId,
                            deviceId = deviceId,
                            path = file.absolutePath,
                            rootId = rootId,
                            size = file.length(),
                            mtimeSeconds = file.lastModified() / 1000L,
                            kind = LocationKind.Original,
                            isPrimary = !hasPrimary,
                            isMissing = false,
                            lastSeenRun = runId,
                        ),
                    )
                }

                // 唯一索引 work_asset_order 使用显式 position；organizer 之后会按最终
                // 文件名自然序重写它，这里先保证导入阶段每个成员的位置唯一。
                database.works.addAsset(
                    workId,
                    assetId,
                    WorkAssetRole.Page,
                    position = imported.size - 1,
                )
            }

            // ── 4. 标签：打在 Work 上 ─────────────────────────────────
            var applied = 0
            sidecar.tags.forEach { tag ->
                // 词表里可能没有这个标签（nhentai 的 tag 与 Danbooru 词表不完全重合）。
                // 以前是跳过，现在**新建为来源标签** —— 否则元数据里缺画师/角色，
                // 也没法点它搜索。见 importer.md §2.2。
                val entity = database.tags.resolveOrCreate(tag.name, tag.category) ?: return@forEach

                val inserted = database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Work,
                        targetId = workId,
                        tagId = entity.id,
                        source = TagSource.Import,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
                if (inserted) applied++
                if (workSource != null) {
                    database.works.addSourceTag(
                        workSourceId = workSource.id,
                        tagId = entity.id,
                        rawName = tag.name,
                        rawCategory = tag.sourceType.ifBlank { tag.category },
                    )
                    database.taggings.addOrigin(
                        TaggingOrigin(
                            targetKind = TagTargetKind.Work,
                            targetId = workId,
                            tagId = entity.id,
                            source = TagSource.Import,
                            workSourceId = workSource.id,
                        ),
                    )
                }
            }

            // ── 5. ExternalRef：这个 work 来自哪个 gallery ─────────────
            //
            // 注意 external_ref 挂在 **asset** 上（schema 如此）。
            // gallery 级溯源挂在 work 上更自然，但当前 schema 只支持 asset。
            // 折中：挂在第一张图上，page=0 表示「gallery 级」。
            imported.firstOrNull()?.let { first ->
                database.externalRefs.upsert(
                    ExternalRef(
                        site = NhentaiSidecar.SITE,
                        post = sidecar.galleryId.toString(),
                        page = 0,
                        assetId = first.assetId,
                        url = sidecar.url,
                        payload = runCatching { sidecarFile.readText() }.getOrNull(),
                        createdAt = now,
                    ),
                )
            }

            applied
        }.let { applied ->
            ImportResult(
                workId = workId,
                folder = folder,
                assets = imported,
                skipped = skipped,
                tagsApplied = applied,
                elapsedMillis = clock() - started,
            )
        }
    }

    /**
     * 列出目录里的图片文件，按**自然页序**排序。
     *
     * 用户解压出来的命名可能是 `1.jpg`、`2.jpg`，也可能是 `001.jpg`，
     * 还可能是 `page-10.jpg`。直接按字符串排会把 10 排到 2 前面，
     * 所以这里按「文件名里的数字」做自然排序。
     */
    private fun listFilesInPageOrder(folder: File): List<File> {
        val children = folder.listFiles() ?: return emptyList()
        return children
            .filter { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS }
            .sortedWith(NATURAL_ORDER)
    }

    companion object {
        /** 视为图片的扩展名。与 `DirectoryBrowser.IMAGE_EXTENSIONS` 保持一致。 */
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif")

        // NATURAL_ORDER / leadingNumber 在包顶层（NaturalOrder.kt）——
        // 整理器也要用同一份，不能各写一份，否则顺序规则会漂移。
    }
}
