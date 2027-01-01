package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 来源型 Pool 的 sidecar v4。
 *
 * 只写来源型 Pool（gallery / pixiv_illust / danbooru_pool）。用户 Pool 和本地多图 Pool
 * 永远不写这份文件。`members[]` 数组顺序就是 Pool 顺序；成员只引用 Asset，不保存 work_id。
 * 文件命名：`.nexus-pool.json`。
 */
@Serializable
data class PoolSidecarV4(
    @SerialName("schema") val schema: Int = CURRENT_SCHEMA,
    @SerialName("type") val type: String = TYPE,
    @SerialName("authority") val authority: String = AUTHORITY_SOURCE,
    @SerialName("pool") val pool: PoolRef,
    @SerialName("sources") val sources: List<SidecarSourceV4> = emptyList(),
    @SerialName("artists") val artists: List<SidecarArtistV4> = emptyList(),
    @SerialName("members") val members: List<SidecarAssetRefV4> = emptyList(),
) {

    @Serializable
    data class PoolRef(
        @SerialName("id") val id: String,
        @SerialName("kind") val kind: String,
        /** 来源/默认标题；用户的显示标题覆盖只在用户数据备份。 */
        @SerialName("title") val title: String = "",
        @SerialName("created_at") val createdAt: Long = 0L,
    )

    companion object {
        const val CURRENT_SCHEMA = 4
        const val TYPE = "pool"
        const val AUTHORITY_SOURCE = "source"
        const val FILE_NAME = ".nexus-pool.json"

        val json: Json = Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun encode(sidecar: PoolSidecarV4): String = json.encodeToString(sidecar)

        fun decodeOrNull(text: String): PoolSidecarV4? = runCatching {
            json.decodeFromString<PoolSidecarV4>(text)
        }.getOrNull()?.takeIf {
            it.schema == CURRENT_SCHEMA &&
                it.type == TYPE &&
                it.authority == AUTHORITY_SOURCE
        }
    }
}
