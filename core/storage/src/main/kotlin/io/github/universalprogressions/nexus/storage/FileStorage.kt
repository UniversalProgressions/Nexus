package io.github.universalprogressions.nexus.storage

import io.github.universalprogressions.nexus.common.PathError
import io.github.universalprogressions.nexus.common.Progress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 基于真实路径的 [Storage] 实现。
 *
 * 前提是 `MANAGE_EXTERNAL_STORAGE` 已授权（ADR-AND-004），所以可以直接用
 * `File` / `java.nio.file`，不需要 SAF 或 MediaStore。
 *
 * @param ignorePolicy 遍历时的物理忽略规则。
 * @param statConcurrency 并发读取文件属性的上限。FUSE 上 `stat` 很慢，
 *   并发能吃到收益，但太高会打爆 FUSE。
 */
class FileStorage(
    private val ignorePolicy: IgnorePolicy = DefaultIgnorePolicy(),
    private val statConcurrency: Int = DEFAULT_STAT_CONCURRENCY,
) : Storage {

    // ---------------------------------------------------------------- scan

    override fun scan(
        request: ScanRequest,
        batchSize: Int,
    ): Flow<List<FileEntry>> = flow {
        collectScan(request, batchSize) { event ->
            // 只把 Batch 交出去；结束原因由 scanWithOutcome 消费
            if (event is ScanEvent.Batch) emit(event.entries)
        }
    }.flowOn(Dispatchers.IO)

    override fun scanWithOutcome(
        request: ScanRequest,
        batchSize: Int,
    ): Flow<ScanEvent> = flow {
        collectScan(request, batchSize) { emit(it) }
    }.flowOn(Dispatchers.IO)

    /**
     * 扫描主流程。两级流水线：
     *
     * ```
     * walkTopDown()  ──▶  Channel  ──▶  N × worker (stat)  ──▶  batch emit
     *  (串行枚举)                      (Semaphore 限流)
     * ```
     *
     * 第一级只做 `listFiles()`，便宜；第二级是慢的 `stat`，并发做。
     *
     * 唯一的可变状态（`buffer` / `seenPaths` / `errors`）只在**单线程**的
     * 收集循环里读写 —— worker 只把结果投回 Channel，不碰共享状态。
     *
     * 注意：本方法**不自己切线程**。`emit` 必须发生在调用方（`flow` 构建器）
     * 的上下文里，否则会触发 "Flow invariant is violated"。线程切换由
     * [scan] / [scanWithOutcome] 上的 `flowOn` 负责。
     */
    private suspend fun collectScan(
        request: ScanRequest,
        batchSize: Int,
        emit: suspend (ScanEvent) -> Unit,
    ) {
        val root = request.root

        // ① 根不存在 —— 卷未挂载或库根被删。一条 location 都不要动。
        if (!root.exists()) {
            emit(ScanEvent.Done(ScanOutcome.rootUnavailable(root)))
            return
        }
        if (!root.isDirectory) {
            emit(
                ScanEvent.Done(
                    ScanOutcome.Failed("Scan root is not a directory: ${root.absolutePath}"),
                ),
            )
            return
        }

        val errors = ArrayList<PathError>()
        val seenPaths = HashSet<String>()
        var emitted = 0L
        val buffer = ArrayList<FileEntry>(batchSize.coerceAtLeast(1))

        suspend fun flush() {
            if (buffer.isEmpty()) return
            emitted += buffer.size
            emit(ScanEvent.Batch(buffer.toList()))
            buffer.clear()
        }

        val scanned: Channel<File> = Channel(Channel.UNLIMITED)
        val results: Channel<StatResult> = Channel(Channel.UNLIMITED)

        // 注意：这里不能用 try/catch 包住 emit —— 从 catch 块 emit 是禁止的。
        // 所以先跑完流水线拿到「结果」，再把结果 emit 出去。
        var failure: Throwable? = null
        coroutineScope {
            try {
                runPipeline(root, scanned, results, errors)
                // 单线程消费 worker 结果，攒批 emit
                for (result in results) {
                    when (result) {
                        is StatResult.Ok -> {
                            if (seenPaths.add(result.entry.path)) {
                                buffer.add(result.entry)
                                if (buffer.size >= batchSize) flush()
                            }
                        }

                        is StatResult.Error -> errors.add(result.error)

                        StatResult.Skip -> Unit
                    }
                }
                flush()
            } catch (e: Throwable) {
                failure = e
            }
        }

        if (failure != null) {
            emit(
                ScanEvent.Done(
                    ScanOutcome.Failed("scan failed: ${failure!!.message}", failure),
                ),
            )
            return
        }

        emit(ScanEvent.Done(ScanOutcome.Completed(emitted = emitted, errors = errors.toList())))
    }

    /** 启动生产者与消费者协程，直到它们都结束。 */
    private suspend fun runPipeline(
        root: File,
        scanned: Channel<File>,
        results: Channel<StatResult>,
        errors: MutableList<PathError>,
    ) = coroutineScope {
        // 生产者：串行枚举，按 IgnorePolicy 剪枝
        val producer = async {
            try {
                root.walkTopDown()
                    .onEnter { dir -> !isSkippedDirectory(dir, root) }
                    .forEach { file -> scanned.send(file) }
            } catch (e: SecurityException) {
                results.send(
                    StatResult.Error(
                        PathError(
                            root.absolutePath,
                            PathError.ErrorReason.PermissionDenied,
                            e.message ?: "",
                        ),
                    ),
                )
            } catch (e: IOException) {
                results.send(
                    StatResult.Error(
                        PathError(root.absolutePath, PathError.ErrorReason.Io, e.message ?: ""),
                    ),
                )
            } finally {
                scanned.close()
            }
        }

        // 消费者：并发 stat，受 semaphore 限流
        val semaphore = Semaphore(statConcurrency.coerceAtLeast(1))
        val consumers = (1..statConcurrency.coerceAtLeast(1)).map {
            async {
                for (file in scanned) {
                    val result = semaphore.withPermit { toEntry(file, root) }
                    results.send(result)
                }
            }
        }

        try {
            producer.await()
            consumers.awaitAll()
        } finally {
            results.close()
        }
    }

    /**
     * 判断目录是否该跳过：根自己永远不跳。
     *
     * **不跟随符号链接**：`walkTopDown()` / `walk()` 默认会展开软链目录，
     * 导致同一条路径被枚举两次（一次经真实目录，一次经软链）。
     * Android 上 `/sdcard` 就是指向 `/storage/emulated/0` 的软链，
     * 展开它会直接把库里的文件重复计数。
     *
     * 靠 `canonicalPath` 去重不够：不同平台/文件系统对软链的规范化行为不一致，
     * 且遍历本身的开销已经产生了。直接在这里剪枝。
     */
    private fun isSkippedDirectory(dir: File, root: File): Boolean {
        if (dir.absolutePath == root.absolutePath) return false

        // 不展开符号链接目录
        if (Files.isSymbolicLink(dir.toPath())) return true

        val name = dir.name
        // 文件级忽略也作用于目录（隐藏目录）
        return ignorePolicy.skipDirectory(name) || ignorePolicy.skipFile(name)
    }

    private sealed interface StatResult {
        data class Ok(val entry: FileEntry) : StatResult
        data object Skip : StatResult
        data class Error(val error: PathError) : StatResult
    }

    /**
     * 读一个文件的属性。
     *
     * 用 `canonicalPath` 做身份，不解引用符号链接 —— Android 上 `/sdcard`
     * 是指向 `/storage/emulated/0` 的软链，不规范化会产生重复路径。
     *
     * **根目录自己不上报**：调用方传入 root 时就知道它存在，不需要被告诉一遍。
     */
    private fun toEntry(file: File, root: File): StatResult {
        val name = file.name
        if (ignorePolicy.skipFile(name)) return StatResult.Skip

        val canonical = try {
            file.canonicalPath
        } catch (e: IOException) {
            return StatResult.Error(
                PathError(file.absolutePath, PathError.ErrorReason.Unresolvable, e.message ?: ""),
            )
        }

        // 安全兜底：软链可能把路径解析到根之外，跳过
        val canonicalRoot = try {
            root.canonicalPath
        } catch (e: IOException) {
            root.absolutePath
        }

        // 根目录自己不上报
        if (canonical == canonicalRoot) return StatResult.Skip

        if (!canonical.startsWith(canonicalRoot + File.separator)) {
            return StatResult.Skip
        }

        return try {
            val isDir = file.isDirectory
            StatResult.Ok(
                FileEntry(
                    path = canonical,
                    size = if (isDir) 0L else file.length(),
                    mtimeSeconds = file.lastModified() / 1000L,
                    isDirectory = isDir,
                ),
            )
        } catch (e: SecurityException) {
            StatResult.Error(
                PathError(canonical, PathError.ErrorReason.PermissionDenied, e.message ?: ""),
            )
        } catch (e: IOException) {
            StatResult.Error(
                PathError(canonical, PathError.ErrorReason.Io, e.message ?: ""),
            )
        }
    }

    // ---------------------------------------------------------------- move

    override suspend fun move(
        src: File,
        dst: File,
        deleteSource: Boolean,
        onProgress: Progress,
    ): MoveResult = withContext(Dispatchers.IO) {
        if (!src.exists()) {
            return@withContext MoveResult.Failed(MoveResult.FailureReason.Io)
        }
        if (dst.exists()) {
            return@withContext MoveResult.Failed(MoveResult.FailureReason.TargetExists)
        }

        dst.parentFile?.mkdirs()

        // ① 同卷：rename 是原子的，直接用它。
        //    注意 renameTo 在跨挂载点时会失败并返回 false —— 正是我们要的分支判断。
        if (src.renameTo(dst)) {
            return@withContext MoveResult.Renamed
        }

        // ② 跨卷：复制 + fsync + 校验 + 原子就位 + 可选删源
        copyAcrossVolumes(src, dst, deleteSource, onProgress)
    }

    private fun copyAcrossVolumes(
        src: File,
        dst: File,
        deleteSource: Boolean,
        onProgress: Progress,
    ): MoveResult {
        val total = src.length()
        val parent = dst.parentFile

        // 预检剩余空间
        if (parent != null && parent.usableSpace > 0 && parent.usableSpace < total) {
            return MoveResult.Failed(MoveResult.FailureReason.InsufficientSpace)
        }

        val part = File(parent, "${dst.name}.part")
        if (part.exists()) part.delete()

        try {
            src.inputStream().use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    var copied = 0L
                    onProgress.onProgress(0L, total)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        onProgress.onProgress(copied, total)
                    }
                    output.flush()
                    // fsync：确保数据落盘，否则断电后 rename 可能留下空文件
                    output.fd.sync()
                }
            }

            // 校验大小
            if (part.length() != total) {
                part.delete()
                return MoveResult.Failed(MoveResult.FailureReason.VerificationFailed)
            }

            // 原子就位
            try {
                Files.move(part.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                part.delete()
                return MoveResult.Failed(MoveResult.FailureReason.Io, e)
            }

            // 删源：只有校验通过后才做
            val removed = if (deleteSource) src.delete() else false

            return MoveResult.CopiedAndDeleted(sourceRemoved = removed)
        } catch (e: IOException) {
            part.delete()
            return MoveResult.Failed(MoveResult.FailureReason.Io, e)
        }
    }

    private companion object {
        const val DEFAULT_STAT_CONCURRENCY = 8
        const val COPY_BUFFER_SIZE = 1 shl 20 // 1 MiB
    }
}
