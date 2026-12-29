package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.SourceTagMapping
import io.github.universalprogressions.nexus.model.SourceTagMappingStatus
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** 来源原始标签的映射缓存；可随时删除并从 Danbooru 重新计算。 */
class SourceTagMappingRepository(private val db: NexusDb) {

    private val queries get() = db.sourceTagMappingQueries
    private val json = Json { encodeDefaults = true }
    private val listSerializer = ListSerializer(String.serializer())

    fun find(site: String, rawName: String): SourceTagMapping? =
        queries.selectSourceTagMapping(site, rawName).executeAsOneOrNull()?.let { row ->
            val candidates = runCatching {
                json.decodeFromString(listSerializer, row.candidate_tag_ids)
            }.getOrDefault(emptyList()).mapNotNull { Id.fromUuidString(it) }
            SourceTagMapping(
                id = row.id.toId(),
                site = row.site,
                rawName = row.raw_name,
                status = SourceTagMappingStatus.fromWireName(row.status),
                mappedTagId = row.mapped_tag_id?.toId(),
                candidateTagIds = candidates,
                fetchedAt = row.fetched_at,
            )
        }

    fun all(): List<SourceTagMapping> =
        queries.selectAllSourceTagMappings().executeAsList().map { row ->
            SourceTagMapping(
                id = row.id.toId(),
                site = row.site,
                rawName = row.raw_name,
                status = SourceTagMappingStatus.fromWireName(row.status),
                mappedTagId = row.mapped_tag_id?.toId(),
                candidateTagIds = runCatching {
                    json.decodeFromString(listSerializer, row.candidate_tag_ids)
                }.getOrDefault(emptyList()).mapNotNull { Id.fromUuidString(it) },
                fetchedAt = row.fetched_at,
            )
        }

    fun save(mapping: SourceTagMapping) {
        queries.insertOrReplaceSourceTagMapping(
            mapping.id.toBytes(),
            mapping.site,
            mapping.rawName,
            mapping.status.wireName,
            mapping.mappedTagId?.toBytes(),
            json.encodeToString(
                listSerializer,
                mapping.candidateTagIds.map { it.asUuidString() },
            ),
            mapping.fetchedAt,
        )
    }
}
