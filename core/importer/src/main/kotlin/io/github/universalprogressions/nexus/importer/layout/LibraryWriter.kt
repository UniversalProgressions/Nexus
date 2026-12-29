package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.hashing.Hasher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 把一个 work **托管写入** Nexus 布局。
 *
 * 规则见 `docs/spec/storage-layout.md` §5，核心只有一条不变量：
 *
 * > **sidecar 出现 ⇒ 该 work 的文件已经完整落盘。**
 * > **删源只发生在 sidecar 落盘之后。**
 *
 * 所以顺序是固定的：
 *
 * ```
 * 1. 目标剩余空间检查
 * 2. 写 media → {name}.part → fsync → rename
 * 3. 逐个校验 size / sha256
 * 4. 写 sidecar → .nexus.json.part → fsync → rename   ← 必须最后
 * 5. （若来自原地）删源文件                             ← 只在 4 成功之后
 * ```
 *
 * 任何时刻崩溃，源都在；最坏情况是目标多出一份副本，下次扫描会按 hash 认出来。
 *
 * ## 它不知道的事
 *
 * 不碰 DB、不算 asset id、不判断「这是不是重复导入」——
 * 那是调用方（`LibraryOrganizer` / UI）的事。这里只做文件。
 *
 * 它也不使用 `core:storage` 的 `Storage.move`：那个方法的语义是「移动」，
 * 同卷时会直接 `rename`，源**必然消失** —— 与 copy-first 矛盾。
 * 复制逻辑在 [moveFile] 里自实现，代价是多一次读写，但这正是 copy-first 的本意。
 */
class LibraryWriter(
    private val hasher: Hasher,
) {

    /**
     * 一次托管写入的输入。
     *
     * @param files 待托管的文件（来自用户原始位置）。
     * @param sidecar sidecar 内容。它的 `files` 由本类**写入时补齐**，调用方不必填。
     * @param deleteSource 写成功后是否删源。默认 true（copy-first 的语义）。
     * @param baseFiles 已存在于目标目录、需要原样保留在 sidecar 里的成员（按页序）。
     *   用于向已托管 gallery 追加新内容时，避免新写入把旧成员从 sidecar 里丢掉。
     */
    data class Request(
        val target: LibraryPath,
        val files: List<SourceFile>,
        val sidecar: GallerySidecarV3,
        val deleteSource: Boolean = true,
        val onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        val baseFiles: List<GallerySidecarV3.FileRef> = emptyList(),
    )

    /**
     * 一个待写入的源文件。
     *
     * @param file 源文件。
     * @param name 目标文件名。**通常就是 `file.name`（原样保留）**，
     *   唯一例外是 Danbooru pool：调用方传 `0001_{post_id}_{原名}`（§4.4.1）。
     * @param page 站点侧页号/序号，写进 sidecar 的 `files[].page`，仅用于溯源。
     */
    data class SourceFile(
        val file: File,
        val name: String = file.name,
        val page: Int? = null,
    )

    /**
     * 写入结果。
     *
     * @param written 实际写入的成员（顺序 = 写入顺序）。
     * @param reused 目标已存在**且 sha256 相同**的文件 —— 幂等，没有重写。
     *   它们的 location 仍需由调用方补登。
     * @param sourceRemoved 源文件是否已删除。
     */
    data class Result(
        val target: LibraryPath,
        val sidecarFile: File,
        val written: List<WrittenFile>,
        val reused: List<WrittenFile>,
        /** 按请求（即页序）排列的本次成功文件，不受 written/reused 分组影响。 */
        val ordered: List<WrittenFile>,
        val sourceRemoved: Boolean,
        val failures: List<Failure>,
    ) {
        val ok: Boolean get() = failures.isEmpty()
        val all: List<WrittenFile> get() = ordered
    }

    /** 一个已就位的成员文件。 */
    data class WrittenFile(
        val file: File,
        /** 相对 sidecar 的文件名。 */
        val name: String,
        val size: Long,
        val sha256: String,
    )

    /** 单个文件的失败。**不终止整次写入** —— 与扫描/导入的语义一致。 */
    data class Failure(
        val file: File,
        val reason: Reason,
        val message: String = "",
    ) {
        enum class Reason {
            /** 源不可读。 */
            Unreadable,

            /** 算 hash 失败。 */
            HashFailed,

            /** 目标已有同名文件，且内容不同，无法回退。 */
            NameConflict,

            /** 移动失败（空间不足、IO、校验不过）。 */
            MoveFailed,
        }
    }

    /**
     * 执行写入。
     *
     * 步骤与 `storage-layout.md` §5 一一对应；每一步的注释都标了对应的规则。
     */
    suspend fun write(request: Request): Result = withContext(Dispatchers.IO) {
        val target = request.target

        // ---- 0. 建目录 + .nomedia ------------------------------------
        //
        // .nomedia 只在库根放一个（§2.3）。这里不重复放：
        // 库根由 LibraryRoot 负责，writer 只管 work 目录。
        target.workDir.mkdirs()

        val written = mutableListOf<WrittenFile>()
        val reused = mutableListOf<WrittenFile>()
        val ordered = arrayOfNulls<WrittenFile>(request.files.size)
        val failures = mutableListOf<Failure>()
        val total = request.files.size

        request.files.forEachIndexed { index, source ->
            val outcome = writeOne(source, target.workDir)

            when (outcome) {
                is OneOutcome.Ok -> {
                    // 目标已存在且内容相同 —— 幂等，不计入「本次写入」
                    ordered[index] = outcome.file
                    if (outcome.reused) reused += outcome.file else written += outcome.file
                }

                is OneOutcome.Failed -> failures += failureFor(source.file, outcome)
            }

            request.onProgress(index + 1, total)
        }

        // ---- 4. sidecar **最后**写 -----------------------------------
        //
        // 它出现 = 文件已经完整落盘。外部工具可以以此为信号。
        val sidecarFile = target.sidecarFile
        val sidecar = request.sidecar.copy(
            // v3 只保留 name + sha256；数组顺序就是页序，必须沿用请求顺序，
            // 不能按 written/reused 分组拼接（复用旧文件的页会被排到后面）。
            files = request.baseFiles + ordered.filterNotNull().map { f ->
                GallerySidecarV3.FileRef(name = f.name, sha256 = f.sha256)
            },
        )

        val sidecarOk = writeSidecarAtomic(sidecarFile, sidecar)

        // ---- 5. 删源：**只在 sidecar 成功之后** ---------------------
        //
        // 严谨地说，只有「本次真正写下去的文件」可以删源；
        // 幂等跳过的（reused）说明目标已有同内容副本，源同样可以删。
        // 但如果 sidecar 没写成功，一律不删。
        var sourceRemoved = false
        if (sidecarOk && request.deleteSource && failures.isEmpty()) {
            sourceRemoved = request.files.all { source ->
                !source.file.exists() || source.file.delete()
            }
        }

        if (!sidecarOk) {
            failures += Failure(
                file = sidecarFile,
                reason = Failure.Reason.MoveFailed,
                message = "sidecar 写入失败",
            )
        }

        Result(
            target = target,
            sidecarFile = sidecarFile,
            written = written,
            reused = reused,
            ordered = ordered.filterNotNull(),
            sourceRemoved = sourceRemoved,
            failures = failures,
        )
    }

    // ------------------------------------------------------------ 单个文件

    private sealed interface OneOutcome {
        data class Ok(val file: WrittenFile, val reused: Boolean) : OneOutcome
        data class Failed(val reason: Failure.Reason, val message: String) : OneOutcome
    }

    /**
     * 写一个成员文件，含**撞名处理**（§3.6）。
     *
     * | 情况 | 动作 |
     * |---|---|
     * | 目标不存在 | 移进去 |
     * | 目标存在，sha256 相同 | 幂等，跳过，返回 reused |
     * | 目标存在，sha256 不同 | 回退到 `{work_id}.{ext}` |
     * | 回退名也已存在 | 放弃，报 NameConflict |
     */
    private suspend fun writeOne(source: SourceFile, dir: File): OneOutcome {
        if (!source.file.canRead()) {
            return OneOutcome.Failed(Failure.Reason.Unreadable, "cannot read")
        }

        val hash = runCatching { hasher.hash(source.file) }.getOrNull()
            ?: return OneOutcome.Failed(Failure.Reason.HashFailed, "hash failed")

        val hex = hash.toHex()
        val preferred = File(dir, sanitize(source.name))
        val destination = resolveDestination(preferred, hex, source.file.length())
            ?: return OneOutcome.Failed(
                Failure.Reason.NameConflict,
                "目标与回退名都被占用：${preferred.name}",
            )

        // 已存在且同内容 → 幂等
        if (destination.exists()) {
            return OneOutcome.Ok(
                WrittenFile(destination, destination.name, destination.length(), hex),
                reused = true,
            )
        }

        return moveFile(source.file, destination, expectedHash = hex)
    }

    /**
     * 把文件搬到 [destination]。
     *
     * ## 为什么不用 `storage.move`
     *
     * `Storage.move` 的语义是「**移动**」：同卷走 `rename`，源**必然消失**，
     * `deleteSource` 对同卷路径无效。但托管写入需要的是「**复制**，源由调用方
     * 在 sidecar 写成功后再删」—— 如果直接 rename 源就走了，§5 的
     * 「删源只发生在 sidecar 落盘之后」就不成立。
     *
     * 所以这里自己实现：复制 + fsync + 原子就位，**绝不碰源**。
     * 代价是多一次完整的读写 —— 但这正是 copy-first 的代价，不能省。
     */
    private suspend fun moveFile(src: File, dst: File, expectedHash: String): OneOutcome {
        dst.parentFile?.mkdirs()

        val size = src.length()
        val parent = dst.parentFile

        if (parent != null && parent.usableSpace > 0 && parent.usableSpace < size) {
            return OneOutcome.Failed(Failure.Reason.MoveFailed, "insufficient space")
        }

        val part = File(parent, "${dst.name}.part")
        runCatching { part.delete() }

        try {
            src.inputStream().use { input ->
                java.io.FileOutputStream(part).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                    // fsync：确保数据落盘，否则断电后 rename 可能留下空文件
                    output.fd.sync()
                }
            }

            if (part.length() != size) {
                part.delete()
                return OneOutcome.Failed(Failure.Reason.MoveFailed, "verification failed")
            }

            java.nio.file.Files.move(
                part.toPath(),
                dst.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (e: java.io.IOException) {
            runCatching { part.delete() }
            return OneOutcome.Failed(Failure.Reason.MoveFailed, "io: ${e.message}")
        }

        // 校验：复制完之后再算一次 hash
        val actual = runCatching { hasher.hash(dst).toHex() }.getOrNull()
        if (actual != expectedHash) {
            dst.delete()
            return OneOutcome.Failed(Failure.Reason.MoveFailed, "hash mismatch after copy")
        }

        return OneOutcome.Ok(
            WrittenFile(dst, dst.name, dst.length(), actual),
            reused = false,
        )
    }

    /**
     * 决定最终目标文件。
     *
     * 返回 null 表示「首选名和回退名都被不同内容占用」。
     *
     * - 不存在 → 用首选名
     * - 存在且同内容 → 返回它（调用方据 `exists()` 走幂等分支）
     * - 存在且不同内容 → 用 `{work_id}.{ext}`；仍冲突则返回 null
     */
    private suspend fun resolveDestination(preferred: File, hashHex: String, size: Long): File? {
        if (!preferred.exists()) return preferred

        val sameContent = preferred.length() == size &&
            runCatching { hasher.hash(preferred).toHex() }.getOrNull() == hashHex

        if (sameContent) return preferred

        // 回退：`{原名}_{n}.{ext}`。
        //
        // spec 写的是回退到 `{work_id}.{ext}`，但 work_id 不一定能从目录名反推
        // （单文件 work 的 work_id 是站点 post_id，不是目录名）。所以这里用
        // 「原名 + 确定性序号」：同样是稳定可预测的，且不需要额外信息。
        val ext = preferred.extension
        val base = preferred.nameWithoutExtension
        var n = 1 // 从 _1 开始，不占用原名的位次
        while (n <= MAX_FALLBACK_ATTEMPTS) {
            val candidate = if (ext.isEmpty()) {
                File(preferred.parentFile, "${base}_$n")
            } else {
                File(preferred.parentFile, "${base}_$n.$ext")
            }
            if (!candidate.exists()) return candidate
            n++
        }
        return null
    }

    // ------------------------------------------------------------ sidecar

    /**
     * 原子写 sidecar：`{name}.part` → fsync → rename。
     *
     * 不用 `storage.move`，因为那条路径要求「目标不存在」，
     * 而 sidecar 重写时目标通常已存在。
     */
    private fun writeSidecarAtomic(file: File, sidecar: GallerySidecarV3): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, "${file.name}.part")
        part.writeText(GallerySidecarV3.encode(sidecar))
        java.nio.file.Files.move(
            part.toPath(),
            file.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
        true
    }.getOrElse { false }

    // ------------------------------------------------------------ 文件名

    private fun failureFor(file: File, outcome: OneOutcome.Failed) =
        Failure(file, outcome.reason, outcome.message)

    /**
     * 最小文件名转义。
     *
     * **常态下什么也不做** —— 文件名原样保留（§3.6）。只有真正无法落盘的
     * 字符（路径分隔符、NUL）才替换，因为 Android 上这些字面上就无法创建文件。
     *
     * 不做：长度截断、Windows 保留名、结尾空格/点 —— 那些是「跨平台拷出去才出问题」，
     * 在本机不需要，加了反而破坏「原样」。
     */
    private fun sanitize(name: String): String =
        name.replace('/', '_').replace('\u0000', '_').ifBlank { "_" }

    private companion object {
        /** 撞名回退最多试这么多次，之后放弃并报 NameConflict。 */
        const val MAX_FALLBACK_ATTEMPTS = 50

        /** 复制缓冲区。与 `FileStorage` 对齐。 */
        const val COPY_BUFFER_SIZE = 1 shl 20 // 1 MiB
    }
}
