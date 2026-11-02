package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.ExternalRef
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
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
import io.github.universalprogressions.nexus.model.WorkAssetRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把**一个已下载好的 Danbooru post** 完整入库：
 * `asset` + `location` + `work_asset` + `external_ref` + `tagging`。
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

        val hash = ContentHash(hexToBytes(written.sha256))
        val now = clock()

        database.inTransaction {
            // ── 1. asset：按 hash 复用（同内容不同 post → 同一个 asset）──
            val existing = database.assets.findByHash(hash)
            val assetId: Id = if (existing != null) {
                existing.id
            } else {
                val created = Asset(
                    id = IdFactory.random(),
                    contentHash = hash,
                    indexedAt = now,
                    byteSize = written.size,
                    mediaKind = mediaKindOf(post.fileExt),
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

            // ── 4. 来源记录 ────────────────────────────────────────
            database.externalRefs.upsert(
                ExternalRef(
                    site = SITE,
                    post = post.id.toString(),
                    page = 0,
                    assetId = assetId,
                    url = POST_URL_PREFIX + post.id,
                    payload = null,
                    createdAt = now,
                ),
            )

            // ── 5. 标签：打在 work 上（importer.md §2.1）─────────────
            // 只有词表里存在的才写；未知的跳过（importer.md §2.2）。
            post.tags().forEach { tag ->
                val entity = database.tags.resolve(tag.name) ?: return@forEach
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
            }

            assetId
        }
    }

    private fun mediaKindOf(ext: String): MediaKind = when (ext.lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "avif" -> MediaKind.Image
        "mp4", "webm", "mkv", "avi", "mov" -> MediaKind.Video
        "mp3", "flac", "ogg", "m4a", "wav" -> MediaKind.Audio
        else -> MediaKind.Other
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "odd hex length: ${hex.length}" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private companion object {
        const val SITE = "danbooru"
        const val POST_URL_PREFIX = "https://danbooru.donmai.us/posts/"
    }
}
