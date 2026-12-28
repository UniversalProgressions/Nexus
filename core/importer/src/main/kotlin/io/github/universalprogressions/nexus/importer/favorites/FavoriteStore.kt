package io.github.universalprogressions.nexus.importer.favorites

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * 一条收藏标签/查询的机器状态。描述正文在旁边的 `note.md`。
 *
 * `query` 是唯一权威的 Danbooru 查询字符串（含 AND / OR / 括号 / 排除）；
 * `keywords` 只是派生出来供 UI 展示/检索的摘要，不参与发送请求。
 */
@Serializable
data class FavoriteMeta(
    val schema: Int = CURRENT_SCHEMA,
    val id: String,
    val site: String = "danbooru",
    val title: String = "",
    val query: String,
    val keywords: List<String> = emptyList(),
    /**
     * 关键词分类缓存：tag 名 → Danbooru wire name（character / artist / ...）。
     * 它是可重新查询的缓存，不参与请求；旧文件没有该字段时按空 Map 读取。
     */
    val keywordCategories: Map<String, String> = emptyMap(),
    val createdAt: String,
    val updatedAt: String,
    val sync: FavoriteSyncState = FavoriteSyncState(),
    /** 上一次「全量核对」看到过的远端条目，作为下次比较的基准。 */
    val audit: FavoriteAuditState = FavoriteAuditState(),
) {
    companion object {
        const val CURRENT_SCHEMA = 1
    }

    /**
     * 只有「一个裸标签」的查询才返回该标签，用于展示标签分类。
     * 多标签、AND/OR、括号、排除和 metatag 不在这里猜分类。
     */
    fun singleTagOrNull(): String? {
        val normalized = query.trim()
        if (normalized.isEmpty()) return null
        if (normalized.startsWith("-") || normalized.startsWith("~")) return null
        if (normalized.any { it.isWhitespace() || it == '(' || it == ')' || it == ':' }) return null
        return normalized
    }

    /**
     * 从一个派生关键词里取出用于查询分类的真实标签名：
     * `-comic` → `comic`，`~tag` → `tag`；metatag（`rating:general`）和
     * 带括号的残片不算标签。找不到就返回 null（不猜分类）。
     */
    fun tagNameOfKeyword(keyword: String): String? {
        var name = keyword.trim()
        if (name.isEmpty()) return null
        if (name.startsWith("-") || name.startsWith("~")) name = name.substring(1)
        if (name.isEmpty()) return null
        if (name.equals("or", ignoreCase = true) || name.equals("and", ignoreCase = true)) return null
        if (name.any { it.isWhitespace() || it == '(' || it == ')' || it == ':' }) return null
        return name
    }

    /** 当前查询里应该向分类服务查询的去重标签名。 */
    fun tagLookupNames(): List<String> =
        keywords.mapNotNull(::tagNameOfKeyword).distinct()
}

/** 收藏的同步游标；时间均为 UTC ISO-8601。 */
@Serializable
data class FavoriteSyncState(
    val lastSyncedAt: String? = null,
    val updatedAfter: String? = null,
    val lastFullCheckAt: String? = null,
    val pendingPostIds: List<Long> = emptyList(),
)

/** 一次全量核对保存的远端轻量结果（id + updated_at）。 */
@Serializable
data class FavoriteAuditPost(
    val id: Long,
    val updatedAt: String,
)

@Serializable
data class FavoriteAuditState(
    val auditedAt: String? = null,
    val posts: List<FavoriteAuditPost> = emptyList(),
)

/** 比较两次远端轻量结果得到的差异。 */
data class FavoriteAuditDiff(
    val firstBaseline: Boolean,
    val newIds: List<Long>,
    val changedIds: List<Long>,
    val noLongerReturnedIds: List<Long>,
)

/**
 * 与之前保存的远端基准比较。首次（auditedAt == null）只建立基准，
 * 不把全部帖子报成「新增」。
 */
fun diffFavoriteAudit(
    previous: FavoriteAuditState,
    current: List<FavoriteAuditPost>,
): FavoriteAuditDiff {
    val before = previous.posts.associateBy { it.id }
    val after = current.associateBy { it.id }
    if (previous.auditedAt == null) {
        return FavoriteAuditDiff(
            firstBaseline = true,
            newIds = emptyList(),
            changedIds = emptyList(),
            noLongerReturnedIds = emptyList(),
        )
    }
    return FavoriteAuditDiff(
        firstBaseline = false,
        newIds = (after.keys - before.keys).sorted(),
        changedIds = after.keys.filter { id ->
            val old = before[id]
            old != null && old.updatedAt != after.getValue(id).updatedAt
        }
            .sorted(),
        noLongerReturnedIds = (before.keys - after.keys).sorted(),
    )
}

data class FavoriteRecord(
    val meta: FavoriteMeta,
    /** `note.md` 的完整 Markdown 原文；不参与机器状态。 */
    val note: String,
)

data class FavoriteProblem(
    val directory: String,
    val reason: String,
)

data class FavoriteScanResult(
    val records: List<FavoriteRecord>,
    val problems: List<FavoriteProblem>,
)

class FavoriteStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * `Nexus/favorites/<uuid>/meta.json` + `note.md` 的读写。
 *
 * - 文件是权威，没有共享 index；每次 [scan] 从目录重建；
 * - `meta.json` 最后写，作为该条收藏完整的提交标记；
 * - `note.md` 是用户原文，不做 Markdown 解析或改写；
 * - 目录名必须是合法 UUID，且必须与 meta.id 一致（防路径穿越/复制错位）；
 * - 这个目录里只放文本，封面/图片不要放进来（库恢复会扫描到散装媒体）。
 */
class FavoriteStore(
    val libraryRoot: File,
    private val clock: () -> Instant = { Instant.now() },
) {

    val directory: File get() = File(libraryRoot, DIRECTORY_NAME)

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /** 首次收藏：全量历史由之后的同步任务处理，这里只创建本地记录。 */
    fun create(
        title: String,
        query: String,
        keywords: List<String> = emptyList(),
        note: String = "",
    ): FavoriteRecord {
        val cleanQuery = query.trim()
        require(cleanQuery.isNotEmpty()) { "favorite query must not be blank" }
        val id = UUID.randomUUID().toString()
        val now = nowText()
        val meta = FavoriteMeta(
            id = id,
            title = title.trim(),
            query = cleanQuery,
            keywords = keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            createdAt = now,
            updatedAt = now,
        )
        val record = FavoriteRecord(meta, note)
        write(record)
        return record
    }

    /**
     * 修改标题、查询、关键词或描述。`createdAt` 保留；查询文本不变时保留已有
     * 同步游标，查询文本变了则自动清空游标（旧游标不再属于新查询）。
     */
    fun update(
        id: String,
        title: String,
        query: String,
        keywords: List<String> = emptyList(),
        note: String,
    ): FavoriteRecord {
        val existing = read(id) ?: throw FavoriteStoreException("favorite not found: $id")
        val cleanQuery = query.trim()
        require(cleanQuery.isNotEmpty()) { "favorite query must not be blank" }
        val queryChanged = cleanQuery != existing.meta.query
        val meta = existing.meta.copy(
            title = title.trim(),
            query = cleanQuery,
            keywords = keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            keywordCategories = if (queryChanged) emptyMap() else existing.meta.keywordCategories,
            sync = if (queryChanged) FavoriteSyncState() else existing.meta.sync,
            audit = if (queryChanged) FavoriteAuditState() else existing.meta.audit,
            updatedAt = nowText(),
        )
        val record = FavoriteRecord(meta, note)
        write(record)
        return record
    }

    /** 清空同步游标（改了查询之后）；不动标题、描述和时间之外的用户内容。 */
    fun resetSync(id: String): FavoriteRecord {
        val existing = read(id) ?: throw FavoriteStoreException("favorite not found: $id")
        val record = existing.copy(
            meta = existing.meta.copy(
                sync = FavoriteSyncState(),
                updatedAt = nowText(),
            ),
        )
        write(record)
        return record
    }

    /**
     * 只更新标签分类缓存；它是派生缓存，不改用户可见的查询/描述，也不动
     * createdAt / updatedAt / sync 游标。
     */
    fun setKeywordCategories(id: String, categories: Map<String, String>): FavoriteRecord {
        val existing = read(id) ?: throw FavoriteStoreException("favorite not found: $id")
        val allowed = existing.meta.tagLookupNames().toSet()
        val filtered = categories.filterKeys { it in allowed }
        if (filtered == existing.meta.keywordCategories) return existing
        val record = existing.copy(
            meta = existing.meta.copy(keywordCategories = filtered),
        )
        write(record)
        return record
    }

    /** 写同步游标/结果缓存；不改用户编辑时间，也不重写 query/note。 */
    fun setSyncState(id: String, sync: FavoriteSyncState): FavoriteRecord {
        val existing = read(id) ?: throw FavoriteStoreException("favorite not found: $id")
        if (sync == existing.meta.sync) return existing
        val record = existing.copy(meta = existing.meta.copy(sync = sync))
        write(record)
        return record
    }

    /** 只更新全量核对的远端基准，不动用户编辑时间/同步游标。 */
    fun setAuditState(id: String, audit: FavoriteAuditState): FavoriteRecord {
        val existing = read(id) ?: throw FavoriteStoreException("favorite not found: $id")
        if (audit == existing.meta.audit) return existing
        val record = existing.copy(meta = existing.meta.copy(audit = audit))
        write(record)
        return record
    }

    /**
     * 从备份恢复一条收藏。只补缺失的 id，不覆盖当前已有收藏（返回 false）。
     * meta 的 schema/query/id 仍会经过 [write] 的校验。
     */
    fun importIfAbsent(record: FavoriteRecord): Boolean {
        if (!isUuid(record.meta.id)) throw FavoriteStoreException("favorite id must be a UUID")
        if (read(record.meta.id) != null) return false
        write(record)
        return true
    }

    fun read(id: String): FavoriteRecord? {
        if (!isUuid(id)) return null
        val dir = File(directory, id)
        val metaFile = File(dir, META_FILE)
        if (!metaFile.isFile) return null
        return decode(dir, metaFile)
    }

    /**
     * 扫描全部收藏；坏掉的目录只记入 `problems`，不影响其他收藏读取。
     * 返回按 `createdAt` 新到旧排序。
     */
    fun scan(): FavoriteScanResult {
        val problems = mutableListOf<FavoriteProblem>()
        val records = mutableListOf<FavoriteRecord>()
        val dirs = directory.listFiles { file -> file.isDirectory }.orEmpty()
        for (dir in dirs) {
            val metaFile = File(dir, META_FILE)
            if (!metaFile.isFile) {
                problems += FavoriteProblem(dir.name, "缺少 meta.json")
                continue
            }
            try {
                val record = decode(dir, metaFile)
                records += record
            } catch (e: Exception) {
                problems += FavoriteProblem(dir.name, e.message ?: e.javaClass.simpleName)
            }
        }
        return FavoriteScanResult(
            records = records.sortedByDescending { it.meta.createdAt },
            problems = problems,
        )
    }

    fun delete(id: String): Boolean {
        if (!isUuid(id)) return false
        val dir = File(directory, id)
        if (dir.parentFile != directory) return false
        return dir.deleteRecursively()
    }

    private fun decode(dir: File, metaFile: File): FavoriteRecord {
        val id = dir.name
        if (!isUuid(id)) throw FavoriteStoreException("directory is not a UUID favorite id")
        val meta = try {
            json.decodeFromString<FavoriteMeta>(metaFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            throw FavoriteStoreException("meta.json 无法解析", e)
        }
        if (meta.schema != FavoriteMeta.CURRENT_SCHEMA) {
            throw FavoriteStoreException("不支持的 schema: ${meta.schema}")
        }
        if (meta.id != id) throw FavoriteStoreException("meta.id 与目录名不一致")
        if (meta.query.isBlank()) throw FavoriteStoreException("query 不能为空")
        val noteFile = File(dir, NOTE_FILE)
        val note = if (noteFile.isFile) noteFile.readText(Charsets.UTF_8) else ""
        return FavoriteRecord(meta, note)
    }

    private fun write(record: FavoriteRecord) {
        val meta = record.meta
        if (!isUuid(meta.id)) throw FavoriteStoreException("favorite id must be a UUID")
        if (meta.schema != FavoriteMeta.CURRENT_SCHEMA) {
            throw FavoriteStoreException("unsupported favorite schema: ${meta.schema}")
        }
        if (meta.query.isBlank()) throw FavoriteStoreException("query 不能为空")
        val dir = File(directory, meta.id)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw FavoriteStoreException("无法创建收藏目录: ${dir.absolutePath}")
        }
        // 先写 note，再写 meta；meta 存在即表示这一条已完整落盘。
        writeAtomic(File(dir, NOTE_FILE), record.note.toByteArray(Charsets.UTF_8))
        writeAtomic(File(dir, META_FILE), json.encodeToString(meta).toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val part = File(target.parentFile, target.name + ".part")
        part.writeBytes(bytes)
        try {
            Files.move(
                part.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun nowText(): String =
        clock().truncatedTo(ChronoUnit.SECONDS).toString()

    companion object {
        const val DIRECTORY_NAME = "favorites"
        const val META_FILE = "meta.json"
        const val NOTE_FILE = "note.md"

        /**
         * 从 Danbooru 查询里派生展示/索引用的关键词。
         *
         * 只做轻量分词：去掉括号，按空白切分，去掉 `or` / `and`；保留 `-tag`
         * 和 `rating:general` 之类的原始写法。它不是语法解析器，真正发给 API
         * 的仍只有 [FavoriteMeta.query]。
         */
        fun keywordsFromQuery(query: String): List<String> =
            query.replace('(', ' ').replace(')', ' ')
                .split(Regex("\\s+"))
                .map { it.trim() }
                .filter {
                    it.isNotEmpty() &&
                        !it.equals("or", ignoreCase = true) &&
                        !it.equals("and", ignoreCase = true)
                }
                .distinct()

        private fun isUuid(value: String): Boolean =
            runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    }
}
