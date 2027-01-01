package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.WorkKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 旧 gallery sidecar v2 + 旧 DB 中独有的数据 → sidecar v3。
 *
 * 纯转换，不读写磁盘、不联网。调用方负责：
 * - 提供旧 DB 中的内部 Work UUID（v2 只有站内 id）；
 * - 提供 work_source、来源标签、artist 关联和手工标签；
 * - 在真正需要校验时补算缺失的 sha256。
 *
 * 目标格式与边界见 docs/spec/artist-supplement.md §5.2。
 */
object GallerySidecarV3Migration {

    data class SourceSnapshot(
        val site: String,
        val sourceKind: String,
        val sourceId: String,
        val url: String = "",
        val fetchedAt: Long = 0L,
        val metadataJson: String? = null,
        val tags: List<GallerySidecarV3.SourceTag> = emptyList(),
    )

    data class Context(
        val workId: Id,
        val title: String,
        val kind: WorkKind,
        val fileSourceSite: String,
        val sources: List<SourceSnapshot> = emptyList(),
        val artists: List<GallerySidecarV3.ArtistRef> = emptyList(),
        val userTags: List<GallerySidecarV3.UserTag> = emptyList(),
    )

    fun fromV2(sidecar: LibrarySidecar, context: Context): GallerySidecarV3 {
        val legacyTags = sidecar.tags
            .map { LibrarySidecar.Tag(name = it.name, category = it.category) }
            .map { GallerySidecarV3.SourceTag(rawName = it.name, rawCategory = it.category) }
            .distinctBy { it.rawName }

        val sourceSnapshots = context.sources.mapNotNull { source ->
            if (source.site.isBlank() || source.sourceKind.isBlank() || source.sourceId.isBlank()) {
                null
            } else {
                source
            }
        }.mapIndexed { index, source ->
            val tags = when {
                source.tags.isNotEmpty() -> source.tags
                // 只有一条来源时旧 tags 的归属没有歧义；多来源不能猜。
                context.sources.size == 1 && index == 0 -> legacyTags
                else -> emptyList()
            }
            GallerySidecarV3.Source(
                site = source.site,
                sourceKind = normalizedSourceKind(source.site, source.sourceKind),
                sourceId = source.sourceId,
                url = source.url,
                fetchedAt = source.fetchedAt,
                metadata = normalizeMetadata(source.site, source.metadataJson),
                tags = tags.distinctBy { it.rawName },
            )
        }.ifEmpty {
            if (sidecar.site.isBlank() || sidecar.workId.isBlank() || sidecar.kind.isBlank()) {
                emptyList()
            } else {
                listOf(
                    GallerySidecarV3.Source(
                        site = sidecar.site,
                        sourceKind = normalizedSourceKind(sidecar.site, sidecar.kind),
                        sourceId = sidecar.workId,
                        url = sidecar.url,
                        fetchedAt = sidecar.fetchedAt,
                        tags = legacyTags,
                    ),
                )
            }
        }

        return GallerySidecarV3(
            work = GallerySidecarV3.WorkRef(
                id = context.workId.asUuidString(),
                title = context.title,
                kind = context.kind.wireName,
            ),
            fileSourceSite = context.fileSourceSite.ifBlank {
                sidecar.fileSourceSite ?: sourceSnapshots.firstOrNull()?.site ?: "unknown"
            },
            // 数组顺序就是页序；v2 的 size/page 属于可重算/溯源字段，不再落 v3。
            files = sidecar.files.map { GallerySidecarV3.FileRef(name = it.name, sha256 = it.sha256) },
            sources = sourceSnapshots,
            artists = context.artists.distinctBy { it.artistId to it.origin },
            userTags = context.userTags.distinctBy { it.name to it.category },
        )
    }

    /**
     * 没有旧 DB 可读时的恢复兜底：生成/复用调用方给的 Work UUID。
     *
     * v2 只有一份全局 tags，没有来源归属；这里把它挂在第一条来源上，等于保留
     * 旧恢复“标签属于整个 Work”的语义，不把标签复制到所有来源。
     * 有旧 DB 时应走 [GallerySidecarV3MigrationService]，优先使用 DB 中的来源标签。
     */
    fun fromV2WithoutDatabase(sidecar: LibrarySidecar, workId: Id): GallerySidecarV3 {
        val legacyTags = sidecar.tags
            .map { GallerySidecarV3.SourceTag(rawName = it.name, rawCategory = it.category) }
            .distinctBy { it.rawName }
        return fromV2(
            sidecar = sidecar,
            context = Context(
                workId = workId,
                title = sidecar.title.ifBlank { sidecar.workId },
                kind = WorkKind.Sequence,
                fileSourceSite = sidecar.fileSourceSite ?: sidecar.site,
                sources = sidecar.sources.mapIndexed { index, source ->
                    SourceSnapshot(
                        site = source.site,
                        sourceKind = normalizedSourceKind(source.site, source.sourceKind),
                        sourceId = source.sourceId,
                        url = source.url,
                        fetchedAt = source.fetchedAt ?: 0L,
                        metadataJson = source.metadataJson,
                        tags = if (index == 0) legacyTags else emptyList(),
                    )
                },
            ),
        )
    }

    /**
     * 给旧来源 payload 补 `payload_schema`，并把 `tags` 从 payload 移出。
     *
     * 旧来源没有版本号，标签也可能嵌在 payload 里；统一到共享 source 外层后，
     * payload 只保留来源自己的规范化字段，标签由 `sources[].tags[]` 表达。
     * 无法解析的 JSON 不猜，返回 null；调用方应保留原文字段以便排错。
     */
    fun normalizeMetadata(
        site: String,
        metadataJson: String?,
        sourceKind: String? = null,
    ): JsonObject? {
        if (metadataJson.isNullOrBlank()) return null
        val parsed = runCatching { Json.parseToJsonElement(metadataJson) }.getOrNull() ?: return null
        val objectValue = parsed as? JsonObject ?: buildJsonObject { put("value", parsed) }
        return buildJsonObject {
            if ("payload_schema" !in objectValue) {
                put("payload_schema", payloadSchemaFor(site, sourceKind))
            }
            objectValue.forEach { (key, value) ->
                if (key != "tags") put(key, value)
            }
        }
    }

    fun payloadSchemaFor(site: String, sourceKind: String? = null): String = when {
        site == "danbooru" && sourceKind == "pool" -> "danbooru.pool.v1"
        site == "nhentai" -> "nhentai.gallery.v1"
        site == "e-hentai" -> "ehentai.gallery.v1"
        site == "danbooru" -> "danbooru.post.v1"
        site == "pixiv" -> "pixiv.illust.v1"
        else -> "${site.ifBlank { "unknown" }}.source.v1"
    }

    /** 旧 gallery v2 的 Danbooru `artist_post` 与 work_source 的 `post` 是同一身份。 */
    private fun normalizedSourceKind(site: String, kind: String): String =
        if (site == "danbooru" && (kind == "artist_post" || kind == "artist")) "post" else kind
}
