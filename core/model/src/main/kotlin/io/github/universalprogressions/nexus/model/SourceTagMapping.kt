package io.github.universalprogressions.nexus.model

enum class SourceTagMappingStatus(val wireName: String) {
    Unique("unique"),
    Ambiguous("ambiguous"),
    Unmapped("unmapped"),
    ;

    companion object {
        fun fromWireName(name: String): SourceTagMappingStatus =
            entries.firstOrNull { it.wireName == name } ?: Unmapped
    }
}

/**
 * 来源原始标签的 canonical 映射缓存。
 *
 * [mappedTagId] 只在 [status] 为 [SourceTagMappingStatus.Unique] 时非空；
 * [candidateTagIds] 用于多候选选择，也记录唯一映射当时的候选。
 */
data class SourceTagMapping(
    val id: Id,
    val site: String,
    val rawName: String,
    val status: SourceTagMappingStatus,
    val mappedTagId: Id? = null,
    val candidateTagIds: List<Id> = emptyList(),
    val fetchedAt: Long = 0L,
)
