package io.github.universalprogressions.nexus.metadata

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class FollowedArtistStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 本地关注作者名单。
 *
 * 按 Phase 0 决定，这是用户数据，不新增数据库字段：持久化在受管库文件
 * `{libraryRoot}/artists/followed.json`，数据库重建后仍可读。文件只保存
 * Danbooru artist id（稳定身份），显示名等资料仍从可重建的 `danbooru_artist` 缓存取。
 */
class FollowedArtistStore(private val libraryRoot: File) {

    @Serializable
    private data class FileContent(
        @SerialName("schema") val schema: Int = SCHEMA,
        @SerialName("artist_ids") val artistIds: List<Long> = emptyList(),
    )

    val file: File get() = File(File(libraryRoot, DIRECTORY_NAME), FILE_NAME)

    /** 读取关注列表；文件损坏时抛异常而不是悄悄覆盖用户数据。 */
    fun ids(): List<Long> {
        if (!file.isFile) return emptyList()
        val content = runCatching {
            json.decodeFromString(FileContent.serializer(), file.readText())
        }.getOrElse { error ->
            throw FollowedArtistStoreException("无法读取关注作者名单：${file.absolutePath}", error)
        }
        if (content.schema != SCHEMA) {
            throw FollowedArtistStoreException("不支持的关注作者名单 schema：${content.schema}")
        }
        if (content.artistIds.any { it <= 0L }) {
            throw FollowedArtistStoreException("关注作者名单包含无效 artist id")
        }
        return content.artistIds.distinct().sorted()
    }

    fun isFollowed(artistId: Long): Boolean = artistId in ids()

    fun follow(artistId: Long) {
        require(artistId > 0L) { "artist id must be positive" }
        save((ids() + artistId).distinct().sorted())
    }

    fun unfollow(artistId: Long) {
        save(ids().filterNot { it == artistId })
    }

    private fun save(ids: List<Long>) {
        val directory = file.parentFile ?: return
        if (!directory.exists() && !directory.mkdirs()) {
            throw FollowedArtistStoreException("无法创建作者目录：${directory.absolutePath}")
        }
        val part = File(directory, "${file.name}.part")
        runCatching {
            part.writeText(json.encodeToString(FileContent.serializer(), FileContent(artistIds = ids)))
            Files.move(
                part.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.getOrElse { error ->
            runCatching { part.delete() }
            throw FollowedArtistStoreException("无法保存关注作者名单：${file.absolutePath}", error)
        }
    }

    private companion object {
        const val SCHEMA = 1
        const val DIRECTORY_NAME = "artists"
        const val FILE_NAME = "followed.json"

        val json = Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }
    }
}
