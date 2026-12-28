package io.github.universalprogressions.nexus.importer.favorites

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.temporal.ChronoUnit

class FavoriteBackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 收藏查询与描述的便携备份。
 *
 * 只包含收藏定义（meta.json + note.md），不包含已下载的媒体文件，
 * 也不包含 Danbooru 账号/API key。文件为 UTF-8 JSON，可单独保存、复制和导入。
 */
object FavoriteBackup {
    const val FORMAT = "nexus-favorites-backup"
    const val CURRENT_SCHEMA = 1

    @Serializable
    private data class Entry(
        val meta: FavoriteMeta,
        val note: String,
    )

    @Serializable
    private data class Document(
        val format: String = FORMAT,
        val schema: Int = CURRENT_SCHEMA,
        val exportedAt: String,
        val favorites: List<Entry>,
    )

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(records: List<FavoriteRecord>, exportedAt: Instant): String =
        json.encodeToString(
            Document(
                exportedAt = exportedAt.truncatedTo(ChronoUnit.SECONDS).toString(),
                favorites = records.map { Entry(it.meta, it.note) },
            ),
        )

    fun decode(text: String): List<FavoriteRecord> {
        val doc = try {
            json.decodeFromString<Document>(text)
        } catch (e: Exception) {
            throw FavoriteBackupException("这不是有效的收藏备份 JSON", e)
        }
        if (doc.format != FORMAT) throw FavoriteBackupException("备份格式不是 Nexus 收藏备份")
        if (doc.schema != CURRENT_SCHEMA) {
            throw FavoriteBackupException("不支持的备份版本: ${doc.schema}")
        }
        if (doc.favorites.any { it.meta.schema != FavoriteMeta.CURRENT_SCHEMA }) {
            throw FavoriteBackupException("备份里有不支持的收藏 schema")
        }
        if (doc.favorites.map { it.meta.id }.distinct().size != doc.favorites.size) {
            throw FavoriteBackupException("备份里有重复的收藏 id")
        }
        return doc.favorites.map { FavoriteRecord(it.meta, it.note) }
    }

    /** 导出时间不是恢复状态的一部分，仅用于展示/排查；保留在文件里。 */
    fun exportedAt(text: String): String? = runCatching {
        json.decodeFromString<Document>(text).exportedAt
    }.getOrNull()
}
