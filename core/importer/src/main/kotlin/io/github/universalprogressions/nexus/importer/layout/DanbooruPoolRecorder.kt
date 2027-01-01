package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import java.io.File
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 把一次成功的 Danbooru pool 导入写成来源 Pool。
 *
 * 成员按 pool 顺序引用已经存在的 Asset（先找同 post 的 Work，再退回同 md5 的
 * Danbooru Asset）；重复 Asset 只保留第一次出现。写入来源 metadata/tags、
 * Pool 的导入 tagging 投影和 `.nexus-pool.json`。用户层不会被触碰。
 */
class DanbooruPoolRecorder(
    private val database: NexusDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    data class Outcome(
        val poolId: Id,
        val created: Boolean,
        val memberCount: Int,
        val skippedPostIds: List<Long>,
        val sidecarFile: File,
    )

    fun record(
        pool: DanbooruPoolDto,
        orderedPosts: List<DanbooruPostDto>,
        libraryRoot: File,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
        now: Long = clock(),
    ): Outcome {
        val sourceIdText = pool.id.toString()
        val legacy = database.works.findSource(SITE, "pool", sourceIdText)
        var existing = database.pools.findBySource(SITE, "pool", sourceIdText)
        if (existing == null && legacy != null) {
            val sync = WorkPoolShadowSync(database).sync(legacy.workId, libraryRoot, now)
            check(sync.ok) { "旧 Danbooru Pool 同步失败：${sync.describeFailure()}" }
            existing = database.pools.findBySource(SITE, "pool", sourceIdText)
        }
        val poolId = existing?.id ?: IdFactory.random()
        val created = existing == null

        val skipped = mutableListOf<Long>()
        val memberAssetIds = mutableListOf<Id>()
        orderedPosts.forEach { post ->
            val work = database.works.findWorkBySource(SITE, "post", post.id.toString())
            val assetId = work?.let { database.works.members(it.id).firstOrNull()?.assetId }
                ?: post.md5?.takeIf { it.isNotBlank() }
                    ?.let { md5 -> database.assets.findByMd5(SITE, md5)?.id }
            if (assetId == null) {
                skipped += post.id
            } else if (assetId !in memberAssetIds) {
                memberAssetIds += assetId
            }
        }

        val title = pool.name.ifBlank { "Danbooru pool ${pool.id}" }
        val canonicalUrl = "${siteRoot.trimEnd('/')}/pools/${pool.id}"
        val metadataJson = buildJsonObject {
            put("payload_schema", "danbooru.pool.v1")
            put("id", pool.id)
            put("name", pool.name)
            put("category", pool.category)
            put("post_count", pool.postCount)
            put("created_at", pool.createdAt)
            put("updated_at", pool.updatedAt)
            put("description", pool.description)
        }.toString()
        val tagNames = pool.tagString.split(WHITESPACE)
            .filter { it.isNotBlank() }
            .distinct()

        database.inTransaction {
            val current = database.pools.findById(poolId)
            if (current == null) {
                database.pools.insert(
                    Pool(
                        id = poolId,
                        title = title,
                        kind = PoolKind.DanbooruPool,
                        authority = PoolAuthority.Source,
                        createdAt = now,
                        sidecarPath = null,
                    ),
                )
            } else {
                check(current.authority == PoolAuthority.Source) {
                    "Pool ${poolId.asUuidString()} 不是来源 Pool，拒绝覆盖"
                }
                database.pools.update(current.copy(title = title, kind = PoolKind.DanbooruPool))
            }
            database.pools.replaceMembers(poolId, memberAssetIds)

            val existingSource = database.pools.sourcesOf(poolId).firstOrNull {
                it.site == SITE && it.sourceKind == "pool" && it.sourceId == sourceIdText
            }
            val poolSourceId = existingSource?.id ?: legacy?.id ?: IdFactory.random()
            if (existingSource == null) {
                database.pools.addSource(
                    PoolSourceRecord(
                        id = poolSourceId,
                        poolId = poolId,
                        site = SITE,
                        sourceKind = "pool",
                        sourceId = sourceIdText,
                        url = canonicalUrl,
                        metadataJson = metadataJson,
                        fetchedAt = now,
                        createdAt = now,
                    ),
                )
            } else {
                database.pools.updateSource(
                    existingSource.id,
                    canonicalUrl,
                    metadataJson,
                    now,
                )
            }

            val sourceTags = tagNames.map { rawName ->
                val mapped = database.tags.resolveOrCreate(rawName, "general")
                PoolSourceTag(
                    id = IdFactory.random(),
                    poolSourceId = poolSourceId,
                    rawName = rawName,
                    rawCategory = null,
                    translatedName = null,
                    sourceTagId = null,
                    mappedTagId = mapped?.id,
                )
            }
            database.pools.replaceSourceTags(poolSourceId, sourceTags)
            database.taggings.deleteBySource(
                TagTargetKind.Pool,
                poolId,
                TagSource.Import,
            )
            sourceTags.mapNotNull { it.mappedTagId }.forEach { tagId ->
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

        val sidecar = PoolSidecarV4Writer(database).write(poolId, libraryRoot)
        return Outcome(
            poolId = poolId,
            created = created,
            memberCount = memberAssetIds.size,
            skippedPostIds = skipped,
            sidecarFile = sidecar,
        )
    }

    private companion object {
        const val SITE = "danbooru"
        val WHITESPACE = Regex("\\s+")
    }
}
