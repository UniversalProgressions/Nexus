package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.HashError
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.storage.FileEntry
import io.github.universalprogressions.nexus.storage.ScanEvent
import io.github.universalprogressions.nexus.storage.ScanOutcome
import io.github.universalprogressions.nexus.storage.ScanRequest
import io.github.universalprogressions.nexus.storage.Storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 库扫描：遍历一个库根，把磁盘上的变化同步进库。
 *
 * ## 与 [GalleryImporter] 的分工
 *
 * - **导入** 是用户主动触发的，产出一个 work + 标签；
 * - **扫描** 是自动的，只维护 asset / location，**不改 work 归属**。
 *
 * 扫描不会把新文件自动塞进某个 work —— 那是用户的策展决定。
 *
 * ## 核心算法（docs/spec/ingest.md §3）
 *
 * ```
 * 对每个条目：
 *   已知 (device, path)？
 *     ├─ 是 → (size, mtime) 未变？ → 只 touch，不重算 hash
 *     │       变了 → 算 hash → 新 asset 或复用 → 更新 location
 *     └─ 否 → 算 hash → 新 asset 或复用 → 新 location
 *
 * 只有整棵树走完（Completed）才清扫 last_seen_run < 本次 的 location。
 * ```
 *
 * ## 为什么按批提交
 *
 * 10 万文件不能全塞内存。每批落一次库，崩溃最多丢一批。
 */
class LibraryScanner(
    private val database: NexusDatabase,
    private val storage: Storage,
    private val hasher: Hasher,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * 扫描一个库根。
     *
     * @param root 库根目录。
     * @param runId 本次扫描标识。**必须单调递增**，否则 missing 清扫会算错。
     * @param onProgress 每处理完一批回调一次（已发现条目数）。
     */
    suspend fun scan(
        root: File,
        runId: Long,
        /**
         * 扫完要不要做「missing 清扫」。
         *
         * **只有完整的库根扫描才能传 true**。清扫是按 rootId 做的：
         * 本次没看到的位置一律标 missing。如果只扫了某一个作品的目录
         * （`WorkRefresher` 就是这样），清扫会把**其他所有作品**的文件
         * 全标成丢失 —— 真机上出现过 16 个假 missing。
         *
         * 局部扫描时传 false：文件没被看到不代表它没了。
         *
         * 注意顺序：它在 `onProgress` **之前**，这样尾随 lambda 仍然绑定
         * 到 `onProgress`（放在最后会被当成 Boolean 的参数）。
         */
        sweepMissing: Boolean = true,
        onProgress: (Long) -> Unit = {},
    ): ScanResult = withContext(Dispatchers.IO) {
        val started = clock()

        var discovered = 0
        var added = 0
        var updated = 0
        var touched = 0
        var hashed = 0
        val skipped = mutableListOf<SkippedFile>()

        var finalOutcome: ScanOutcome = ScanOutcome.Failed("scan did not finish")

        storage.scanWithOutcome(ScanRequest(root, runId)).collect { event ->
            when (event) {
                is ScanEvent.Batch -> {
                    val entries = event.entries.filter { !it.isDirectory && isMedia(it.path) }
                    if (entries.isEmpty()) return@collect

                    discovered += entries.size

                    // 1. 分类：哪些能跳过 hash
                    val (skipHashing, needHashing) = partitionByKnownState(entries)

                    // 2. 跳过的只 touch，不重算 hash —— 这是扫描快的关键
                    skipHashing.forEach { entry ->
                        val location = database.assets.findLocation(deviceId, entry.path)
                        if (location != null) {
                            database.assets.touchLocation(
                                location.id,
                                runId,
                                entry.size,
                                entry.mtimeSeconds,
                            )
                            touched++
                        }
                    }

                    // 3. 需要 hash 的批量算
                    if (needHashing.isNotEmpty()) {
                        val batch = hasher.hashAll(needHashing.map { File(it.path) })
                        hashed += batch.hashes.size

                        batch.errors.forEach { err ->
                            skipped += SkippedFile(
                                err.file,
                                when (err.reason) {
                                    HashError.Reason.NotFound -> SkippedFile.Reason.Unreadable
                                    else -> SkippedFile.Reason.HashFailed
                                },
                                err.message,
                            )
                        }

                        // 4. 落库：一个事务里做，保证「asset + location」原子
                        val pathToEntry = needHashing.associateBy { it.path }
                        val now = clock()

                        val (localAdded, localUpdated) = database.inTransaction {
                            var a = 0
                            var u = 0

                            batch.hashes.forEach { (file, hash) ->
                                val entry = pathToEntry[file.path] ?: return@forEach
                                val existingLocation =
                                    database.assets.findLocation(deviceId, entry.path)

                                // 保留该路径原来所属的来源；新发现的文件归 unknown。
                                // 扫描不做跨来源哈希去重。
                                val fileSourceSite = existingLocation
                                    ?.let { database.assets.findById(it.assetId)?.fileSourceSite }
                                    ?: "unknown"
                                val existingAsset = database.assets.findByHash(fileSourceSite, hash)
                                val assetId: Id

                                if (existingAsset != null) {
                                    assetId = existingAsset.id
                                } else {
                                    val created = Asset(
                                        id = IdFactory.random(),
                                        contentHash = hash,
                                        indexedAt = now,
                                        byteSize = entry.size,
                                        mediaKind = mediaKindOf(entry.path),
                                        fileSourceSite = fileSourceSite,
                                    )
                                    database.assets.insert(created)
                                    assetId = created.id
                                    a++
                                }

                                if (existingLocation != null) {
                                    if (existingLocation.assetId == assetId) {
                                        // 内容没变，只是属性变了
                                        database.assets.touchLocation(
                                            existingLocation.id,
                                            runId,
                                            entry.size,
                                            entry.mtimeSeconds,
                                        )
                                    } else {
                                        // 内容变了：旧 location 要改指向新 asset
                                        database.assets.deleteLocation(existingLocation.id)
                                        insertLocation(assetId, entry, runId)
                                    }
                                    u++
                                } else {
                                    insertLocation(assetId, entry, runId)
                                    u++
                                }
                            }

                            a to u
                        }

                        added += localAdded
                        updated += localUpdated
                    }

                    onProgress(discovered.toLong())
                }

                is ScanEvent.Done -> finalOutcome = event.outcome
            }
        }

        // 5. 清扫：**只有完整走完**才敢标 missing。
        //    RootUnavailable 时标 missing 会把整卷文件误判成删除
        //    （docs/spec/core-storage.md §5）。
        var markedMissing = 0
        if (sweepMissing && finalOutcome is ScanOutcome.Completed) {
            markedMissing = database.inTransaction {
                val before = database.assets.countMissingUnderRoot(rootId)
                database.assets.markStaleLocationsMissing(rootId, runId)
                (database.assets.countMissingUnderRoot(rootId) - before).toInt()
            }
        }

        ScanResult(
            root = root,
            outcome = finalOutcome,
            discovered = discovered,
            added = added,
            updated = updated,
            touched = touched,
            hashed = hashed,
            markedMissing = markedMissing,
            skipped = skipped,
            elapsedMillis = clock() - started,
        )
    }

    // ------------------------------------------------------------------ helper

    /**
     * 分成「可以跳过 hash」与「必须算 hash」两组。
     *
     * 跳过条件：已知位置，且 `(size, mtime)` 都没变。
     *
     * mtime 用**秒级**比较，与 `FileEntry.mtimeSeconds` 一致 ——
     * FAT32 的 2 秒精度、FUSE 的转换都靠这个粒度兜住。
     */
    private fun partitionByKnownState(
        entries: List<FileEntry>,
    ): Pair<List<FileEntry>, List<FileEntry>> {
        val skip = mutableListOf<FileEntry>()
        val needsHash = mutableListOf<FileEntry>()

        entries.forEach { entry ->
            val known = database.assets.findLocation(deviceId, entry.path)
            val knownSize = known?.let { database.assets.findById(it.assetId)?.byteSize }
            if (known != null &&
                knownSize == entry.size &&
                known.mtimeSeconds == entry.mtimeSeconds
            ) {
                skip += entry
            } else {
                needsHash += entry
            }
        }

        return skip to needsHash
    }

    private fun insertLocation(assetId: Id, entry: FileEntry, runId: Long) {
        // 每个 asset 最多一个 primary —— 复用的 asset 可能已有
        val hasPrimary = database.assets.locationsOf(assetId).any { it.isPrimary }

        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = deviceId,
                path = entry.path,
                rootId = rootId,
                size = entry.size,
                mtimeSeconds = entry.mtimeSeconds,
                kind = LocationKind.Original,
                isPrimary = !hasPrimary,
                isMissing = false,
                lastSeenRun = runId,
            ),
        )
    }

    private fun isMedia(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in MEDIA_EXTENSIONS

    private fun mediaKindOf(path: String): MediaKind {
        val ext = path.substringAfterLast('.', "").lowercase()
        return when (ext) {
            in IMAGE_EXTENSIONS -> MediaKind.Image
            in VIDEO_EXTENSIONS -> MediaKind.Video
            in AUDIO_EXTENSIONS -> MediaKind.Audio
            else -> MediaKind.Other
        }
    }

    companion object {
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif")
        val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mkv", "avi", "mov")
        val AUDIO_EXTENSIONS = setOf("mp3", "flac", "ogg", "m4a", "wav")
        val MEDIA_EXTENSIONS = IMAGE_EXTENSIONS + VIDEO_EXTENSIONS + AUDIO_EXTENSIONS
    }
}
