package io.github.universalprogressions.nexus.importer.favorites

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 收藏增量游标的纯函数。
 *
 * 游标用服务器返回的 `updated_at` 最大值（不是本机时间），统一规范化为 UTC；
 * 下次查询用 `search[updated_at]=>=游标`（含相等），同秒/边界更新不会漏。
 */
object FavoriteSyncPolicy {

    fun parseInstant(value: String): Instant? {
        val text = value.trim()
        if (text.isEmpty()) return null
        return runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
            ?: runCatching { Instant.parse(text) }.getOrNull()
    }

    /** 返回规范化后的最大游标；没有任何可用时间时保留旧游标。 */
    fun nextCursor(previous: String?, updatedAtValues: Iterable<String>): String? {
        val previousInstant = previous?.let(::parseInstant)
        val latest = updatedAtValues.mapNotNull(::parseInstant).maxOrNull()
        val chosen = listOfNotNull(latest, previousInstant).maxOrNull() ?: return previous
        return format(chosen)
    }

    fun format(instant: Instant): String =
        DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS))
}
