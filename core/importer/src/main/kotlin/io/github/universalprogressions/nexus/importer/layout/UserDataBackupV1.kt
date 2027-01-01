package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 用户数据备份 v1。
 *
 * 只包含用户可变层：Work/来源 Pool 的用户标签、注释、显示标题覆盖、用户 artists，
 * 用户 Work 边，以及用户 Pool 及其有序成员。来源 metadata 和媒体文件不在这里。
 *
 * 恢复前必须完整 decode；格式或 schema 不符时不做任何数据库修改。
 */
@Serializable
data class UserDataBackupV1(
    @SerialName("format") val format: String = FORMAT,
    @SerialName("schema") val schema: Int = CURRENT_SCHEMA,
    @SerialName("exported_at") val exportedAt: Long = 0L,
    @SerialName("works") val works: List<WorkUserData> = emptyList(),
    @SerialName("source_pools") val sourcePools: List<SourcePoolUserData> = emptyList(),
    @SerialName("user_pools") val userPools: List<UserPoolData> = emptyList(),
    @SerialName("work_edges") val workEdges: List<UserWorkEdge> = emptyList(),
) {

    @Serializable
    data class UserTag(
        @SerialName("name") val name: String,
        @SerialName("category") val category: String = "general",
    )

    @Serializable
    data class UserArtist(
        @SerialName("artist_id") val artistId: Long,
        @SerialName("confirmed") val confirmed: Boolean = true,
    )

    @Serializable
    data class WorkUserData(
        @SerialName("id") val id: String,
        @SerialName("user_tags") val userTags: List<UserTag> = emptyList(),
        @SerialName("note") val note: String = "",
        @SerialName("display_title") val displayTitle: String? = null,
        @SerialName("user_artists") val userArtists: List<UserArtist> = emptyList(),
    )

    @Serializable
    data class SourcePoolUserData(
        @SerialName("id") val id: String,
        @SerialName("user_tags") val userTags: List<UserTag> = emptyList(),
        @SerialName("note") val note: String = "",
        @SerialName("display_title") val displayTitle: String? = null,
        /** 用户对这个来源 Pool 的作者补充；不是成员 artists 的聚合。 */
        @SerialName("user_artists") val userArtists: List<UserArtist> = emptyList(),
    )

    @Serializable
    data class UserPoolData(
        @SerialName("id") val id: String,
        @SerialName("kind") val kind: String,
        @SerialName("title") val title: String,
        @SerialName("created_at") val createdAt: Long = 0L,
        @SerialName("user_tags") val userTags: List<UserTag> = emptyList(),
        @SerialName("note") val note: String = "",
        @SerialName("members") val members: List<SidecarAssetRefV4> = emptyList(),
    )

    @Serializable
    data class UserWorkEdge(
        @SerialName("parent_id") val parentId: String,
        @SerialName("child_id") val childId: String,
        @SerialName("position_hint") val positionHint: Int = 0,
    )

    companion object {
        const val FORMAT = "nexus-user-data"
        const val CURRENT_SCHEMA = 1

        val json: Json = Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun encode(backup: UserDataBackupV1): String = json.encodeToString(backup)

        fun decodeOrNull(text: String): UserDataBackupV1? = runCatching {
            json.decodeFromString<UserDataBackupV1>(text)
        }.getOrNull()?.takeIf {
            it.format == FORMAT && it.schema == CURRENT_SCHEMA
        }
    }
}
