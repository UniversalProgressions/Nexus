package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 单图 Work 的来源 sidecar v4。
 *
 * 一个 Work 只有一张 Asset；schema 4 用顶层 [type] 与 Pool sidecar 区分。
 * 只保存来源/结构信息，不保存用户标签、用户注释、用户 artists 或用户 Work 边。
 * 文件命名：`<完整图片文件名>.nexus-work.json`。
 */
@Serializable
data class WorkSidecarV4(
    @SerialName("schema") val schema: Int = CURRENT_SCHEMA,
    @SerialName("type") val type: String = TYPE,
    @SerialName("work") val work: WorkRef,
    @SerialName("asset") val asset: AssetRef,
    @SerialName("sources") val sources: List<SidecarSourceV4> = emptyList(),
    @SerialName("artists") val artists: List<SidecarArtistV4> = emptyList(),
    @SerialName("source_parents") val sourceParents: List<SidecarSourceParentV4> = emptyList(),
) {

    @Serializable
    data class WorkRef(
        @SerialName("id") val id: String,
        /** 来源/默认标题；用户的显示标题覆盖只在用户数据备份。 */
        @SerialName("title") val title: String = "",
        @SerialName("created_at") val createdAt: Long = 0L,
    )

    @Serializable
    data class AssetRef(
        @SerialName("file_source_site") val fileSourceSite: String,
        @SerialName("sha256") val sha256: String,
        @SerialName("name") val name: String? = null,
    )

    companion object {
        const val CURRENT_SCHEMA = 4
        const val TYPE = "work"
        const val FILE_SUFFIX = ".nexus-work.json"

        val json: Json = Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun encode(sidecar: WorkSidecarV4): String = json.encodeToString(sidecar)

        fun decodeOrNull(text: String): WorkSidecarV4? = runCatching {
            json.decodeFromString<WorkSidecarV4>(text)
        }.getOrNull()?.takeIf {
            it.schema == CURRENT_SCHEMA && it.type == TYPE
        }

        /** 图片文件名 `p0.jpg` 对应 `p0.jpg.nexus-work.json`。 */
        fun sidecarFileName(imageFileName: String): String = imageFileName + FILE_SUFFIX
    }
}
