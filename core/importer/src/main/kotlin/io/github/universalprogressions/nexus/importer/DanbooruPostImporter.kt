package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.importer.layout.WorkSidecarV4
import io.github.universalprogressions.nexus.importer.layout.WorkSidecarV4Writer
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.model.WorkAssetRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 把**一个已下载好的 Danbooru post** 完整入库：
 * `asset` + `location` + `work_asset` + `work_source_tag` + `tagging`。
 *
 * ## 为什么需要它
 *
 * 导入链被拆成三块：
 *
 * | 层 | 干什么 |
 * |---|---|
 * | `DanbooruTreeImporter` | 只建 work + work_edge（树结构）|
 * | `DanbooruLibraryWriter` | 只落文件 + 写 sidecar |
 * | **本类** | **把上面两者接起来：文件成为 work 的成员** |
 *
 * 漏掉本类的后果：库里能看到 work，但它是空的 —— 「无封面、0 页」，
 * 因为 **asset / location / work_asset 都没写**。
 * （第一次真机验证就是这么暴露出来的。）
 *
 * ## 顺序
 *
 * 在文件已经写完之后调用（`DanbooruLibraryWriter` 成功）。它不碰文件，只写 DB。
 */
class DanbooruPostImporter(
    private val database: NexusDatabase,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * 把一个 post 登记为它所属 work 的成员。
     *
     * @return 成功时给出 asset id；work 不存在时返回 null
     *   （不应该发生，因为树先于下载写入；返回 null 是为了不抛异常打断整批下载）。
     */
    suspend fun import(
        post: DanbooruPostDto,
        written: DanbooruLibraryWriter.Result.Success,
    ): Id? = withContext(Dispatchers.IO) {
        val work = database.works.findBySource(SITE, post.id.toString())
            ?: return@withContext null
        val workSource = database.works.sources(work.id)
            .firstOrNull { it.site == SITE && it.sourceId == post.id.toString() }

        val hash = ContentHash(hexToBytes(written.sha256))
        val now = clock()
        val sourceMd5 = post.md5?.takeIf { it.isNotBlank() }
        val sidecarJson = runCatching { written.sidecarFile.readText() }.getOrNull()

        val assetId = database.inTransaction {
            // ── 1. asset：按 hash 复用（同内容不同 post → 同一个 asset）──
            val existing = database.assets.findByHash(SITE, hash)
            val assetId: Id = if (existing != null) {
                // 旧 asset 可能还没有来源 md5；顺手补上。
                if (existing.md5 == null && sourceMd5 != null) {
                    database.assets.updateMd5(existing.id, sourceMd5)
                }
                existing.id
            } else {
                val created = Asset(
                    id = IdFactory.random(),
                    contentHash = hash,
                    indexedAt = now,
                    byteSize = written.size,
                    mediaKind = mediaKindOf(post.fileExt),
                    fileSourceSite = SITE,
                    md5 = sourceMd5,
                )
                database.assets.insert(created)
                created.id
            }

            // ── 2. location：路径就是 hash 分桶的产物 ────────────────
            val path = written.imageFile.absolutePath
            if (database.assets.findLocation(deviceId, path) == null) {
                val hasPrimary = database.assets.locationsOf(assetId).any { it.isPrimary }
                database.assets.insertLocation(
                    AssetLocation(
                        id = IdFactory.random(),
                        assetId = assetId,
                        deviceId = deviceId,
                        path = path,
                        rootId = rootId,
                        size = written.size,
                        mtimeSeconds = written.imageFile.lastModified() / 1000L,
                        kind = LocationKind.Managed,
                        isPrimary = !hasPrimary,
                        isMissing = false,
                        lastSeenRun = 0L,
                    ),
                )
            }

            // ── 3. work 的成员 ─────────────────────────────────────
            // 一张图一个 work，所以是一对一；role=Page 与现有 UI 的“页”概念对齐。
            database.works.addAsset(work.id, assetId, WorkAssetRole.Page)

            // ── 4. 标签：打在 work 上（importer.md §2.1）─────────────
            workSource?.let { source ->
                database.works.updateSourceMetadata(
                    source.id,
                    POST_URL_PREFIX + post.id,
                    sidecarJson ?: source.metadataJson,
                    now,
                )
            }
            // 词表里没有的标签也会新建（来源标签，importer.md §2.2）。
            post.tags().forEach { tag ->
                val entity = database.tags.resolveOrCreate(tag.name, tag.category) ?: return@forEach
                database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Work,
                        targetId = work.id,
                        tagId = entity.id,
                        source = TagSource.Import,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
                if (workSource != null) {
                    database.works.addSourceTag(
                        workSourceId = workSource.id,
                        tagId = entity.id,
                        rawName = tag.name,
                        rawCategory = tag.category,
                    )
                    database.taggings.addOrigin(
                        TaggingOrigin(
                            targetKind = TagTargetKind.Work,
                            targetId = work.id,
                            tagId = entity.id,
                            source = TagSource.Import,
                            workSourceId = workSource.id,
                        ),
                    )
                }
            }

            assetId
        }
        // v4 sidecar 是第二套持久化；失败时让导入失败，下一次重试可补偿。
        WorkSidecarV4Writer(database).write(work.id)
        return@withContext assetId
    }

    private fun mediaKindOf(ext: String): MediaKind = when (ext.lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "avif" -> MediaKind.Image
        "mp4", "webm", "mkv", "avi", "mov" -> MediaKind.Video
        "mp3", "flac", "ogg", "m4a", "wav" -> MediaKind.Audio
        // ugoira：原样保存的 zip，播放由查看器的 `Ugoira` 负责（不在这里拆帧）。
        "zip" -> MediaKind.Archive
        else -> MediaKind.Other
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "odd hex length: ${hex.length}" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    /**
     * 这个 post 是否已经**完整落盘**：work 存在、成员路径存在、且 sidecar 也在。
     *
     * 用于下载前跳过：pool / 搜索可能重叠，重试也会再次遇到已经下过的 post。
     * 只看路径存在还不够 —— `DanbooruLibraryWriter` 先写图片、后写 sidecar，
     * 中途失败可能留下「图片在、sidecar 缺」的残局；那种情况必须重下。
     */
    fun hasLocalCopy(postId: Long): Boolean {
        val work = database.works.findBySource(SITE, postId.toString()) ?: return false
        return database.works.members(work.id).any { member ->
            val path = member.path ?: return@any false
            val image = File(path)
            if (!image.isFile) return@any false
            val sidecar = File(image.parentFile, image.nameWithoutExtension + ".json")
            val v4 = File(image.parentFile, image.name + WorkSidecarV4.FILE_SUFFIX)
            sidecar.isFile && v4.isFile
        }
    }

    /**
     * 是否已经有这份**内容**：
     *
     * 1. 同一个 post 已完整落盘（[hasLocalCopy]）；
     * 2. 或 `post.md5` 命中一个已有 asset，且该 asset 的文件还在。
     *
     * 第 2 条覆盖「不同 post id、同一张图」的转载。md5 来自元数据，
     * 所以可以在下载前判断，不需要先下完算 sha256。
     */
    fun hasLocalContent(post: DanbooruPostDto): Boolean {
        if (hasLocalCopy(post.id)) return true
        // 这个 post 已有本地成员但 sidecar 不完整时，不能拿别处相同 md5 跳过，
        // 否则缺失的 v4 sidecar 永远不会被补写。
        val existingWork = database.works.findBySource(SITE, post.id.toString())
        if (existingWork != null && database.works.members(existingWork.id).isNotEmpty()) {
            return false
        }

        val md5 = post.md5?.takeIf { it.isNotBlank() } ?: return false
        val asset = database.assets.findByMd5(SITE, md5) ?: return false
        return database.assets.locationsOf(asset.id).any { location ->
            File(location.path).isFile
        }
    }

    private companion object {
        const val SITE = "danbooru"
        const val POST_URL_PREFIX = "https://danbooru.donmai.us/posts/"
    }
}
