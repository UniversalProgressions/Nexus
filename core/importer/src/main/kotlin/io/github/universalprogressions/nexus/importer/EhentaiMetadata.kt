package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.WorkSourceMetadataService
import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.ehentai.EhentaiRef
import io.github.universalprogressions.nexus.ehentai.canonicalCategory
import kotlinx.serialization.json.Json

/** EhentaiGallery → WorkSourceMetadataService 输入的统一映射（第 4 步）。 */
object EhentaiMetadata {
    private val json = Json { encodeDefaults = true }

    fun metadataJson(gallery: EhentaiGallery): String = json.encodeToString(gallery)

    fun sourceInput(gallery: EhentaiGallery): WorkSourceMetadataService.SourceInput =
        WorkSourceMetadataService.SourceInput(
            site = EhentaiRef.SITE,
            sourceKind = "gallery",
            sourceId = gallery.gid.toString(),
            url = gallery.url,
            metadataJson = metadataJson(gallery),
            fetchedAt = gallery.fetchedAt.takeIf { it > 0 },
        )

    fun tagInputs(gallery: EhentaiGallery): List<WorkSourceMetadataService.TagInput> =
        gallery.tags.map { tag ->
            WorkSourceMetadataService.TagInput(
                // e-hentai 同名标签在不同 namespace 可能存在；canonical 名保留 ns:name，
                // 避免 work_source_tag(tag_id) 冲突导致原始标签丢失。
                name = tag.rawTag,
                category = tag.canonicalCategory().wireName,
                rawCategory = tag.namespace,
            )
        }
}
