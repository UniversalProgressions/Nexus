package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Danbooru post sidecar → 单图 Work sidecar v4。
 *
 * 旧 post sidecar 没有内部 Work UUID、用户标签或用户 artists。迁移时由调用方传入
 * 数据库里的 Work UUID 和来源 artists；DB 已丢失时只能生成新的来源 sidecar，
 * 用户数据不在旧 post sidecar 中，不能凭空恢复。
 */
object DanbooruPostSidecarV4Migration {

    fun toWork(
        sidecar: DanbooruPostSidecar,
        workId: String,
        createdAt: Long = 0L,
        artists: List<SidecarArtistV4> = emptyList(),
    ): WorkSidecarV4 {
        val parent = sidecar.parentId?.let {
            SidecarSourceParentV4(
                site = DanbooruPostSidecar.SITE,
                sourceKind = "post",
                sourceId = it.toString(),
            )
        }
        return WorkSidecarV4(
            work = WorkSidecarV4.WorkRef(
                id = workId,
                title = sidecar.title,
                createdAt = createdAt,
            ),
            asset = WorkSidecarV4.AssetRef(
                fileSourceSite = DanbooruPostSidecar.SITE,
                sha256 = sidecar.sha256,
                name = sidecar.file.takeIf { it.isNotBlank() },
            ),
            sources = listOf(
                SidecarSourceV4(
                    site = DanbooruPostSidecar.SITE,
                    sourceKind = "post",
                    sourceId = sidecar.postId.toString(),
                    url = sidecar.url,
                    fetchedAt = sidecar.fetchedAt,
                    metadata = metadata(sidecar),
                    tags = sidecar.tags.map {
                        SidecarSourceTagV4(
                            rawName = it.name,
                            rawCategory = it.category,
                        )
                    },
                ),
            ),
            artists = artists.filterNot { it.origin.equals("manual", ignoreCase = true) },
            sourceParents = listOfNotNull(parent),
        )
    }

    private fun metadata(sidecar: DanbooruPostSidecar): JsonObject {
        val raw = sidecar.raw
        return if (raw != null) {
            buildJsonObject {
                if ("payload_schema" !in raw) {
                    put("payload_schema", sidecar.payloadSchema)
                }
                raw.forEach { (key, value) -> put(key, value) }
            }
        } else {
            buildJsonObject {
                put("payload_schema", sidecar.payloadSchema)
                put("id", sidecar.postId)
                put("rating", sidecar.rating)
                put("title", sidecar.title)
                put("url", sidecar.url)
                put("source_url", sidecar.sourceUrl)
                put("parent_id", sidecar.parentId)
                put("has_children", sidecar.hasChildren)
                put("md5", sidecar.md5)
            }
        }
    }
}
