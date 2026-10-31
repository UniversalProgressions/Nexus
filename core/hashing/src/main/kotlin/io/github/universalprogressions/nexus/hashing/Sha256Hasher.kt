package io.github.universalprogressions.nexus.hashing

import io.github.universalprogressions.nexus.common.Progress
import io.github.universalprogressions.nexus.model.ContentHash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * 基于 `MessageDigest` 的 SHA-256 实现。
 *
 * ## 为什么用 FileChannel + 直接缓冲
 *
 * `DigestInputStream` 每读一个字节都做一次虚方法调用，吞吐明显低于
 * 「读进 `ByteBuffer` 再一次性喂给 `MessageDigest.update`」。
 *
 * 这里用堆外直接缓冲（`allocateDirect`）配合 `FileChannel.read`，
 * 让内核能直接 DMA 到堆外内存，少一次拷贝。
 *
 * ## 为什么并发收益主要来自 IO 而不是算力
 *
 * Android 上 `MessageDigest` 走 Conscrypt/BoringSSL 的 ARMv8 SHA2 指令，
 * 单核能跑到几百 MB/s。而共享存储走 FUSE，读取通常只有几十 MB/s。
 * 所以多文件并发主要是**掩盖 FUSE 延迟**，不是并行算力。
 */
class Sha256Hasher(
    private val bufferSize: Int = DEFAULT_BUFFER_SIZE,
) : Hasher {

    override suspend fun hash(file: File, onProgress: Progress): ContentHash =
        withContext(Dispatchers.IO) {
            if (!file.exists()) {
                throw IOException("file does not exist: ${file.absolutePath}")
            }
            if (!file.canRead()) {
                throw IOException("cannot read file: ${file.absolutePath}")
            }

            val total = file.length()
            val digest = MessageDigest.getInstance(ALGORITHM)

            // 堆外直接缓冲：避免每次 read 都拷贝进堆
            val buffer = ByteBuffer.allocateDirect(bufferSize)

            RandomAccessFile(file, "r").use { raf ->
                val channel: FileChannel = raf.channel
                var read = 0L
                onProgress.onProgress(0L, total)

                while (true) {
                    // 让取消能及时生效：阻塞 read 之间没有其他挂起点
                    currentCoroutineContext().ensureActive()

                    buffer.clear()
                    val n = channel.read(buffer)
                    if (n <= 0) break

                    buffer.flip()
                    digest.update(buffer)

                    read += n
                    onProgress.onProgress(read, total)
                }
            }

            ContentHash(digest.digest())
        }

    override suspend fun hashAll(
        files: List<File>,
        concurrency: Int,
    ): BatchResult = withContext(Dispatchers.IO) {
        if (files.isEmpty()) {
            return@withContext BatchResult(emptyMap(), emptyList())
        }

        val semaphore = Semaphore(concurrency.coerceAtLeast(1))

        val results: List<Pair<File, Any>> = files.map { file ->
            async {
                semaphore.withPermit {
                    file to try {
                        hash(file)
                    } catch (e: SecurityException) {
                        HashError(file, HashError.Reason.PermissionDenied, e.message ?: "")
                    } catch (e: IOException) {
                        HashError(
                            file,
                            if (!file.exists()) HashError.Reason.NotFound else HashError.Reason.Io,
                            e.message ?: "",
                        )
                    }
                }
            }
        }.awaitAll()

        val hashes = LinkedHashMap<File, ContentHash>(results.size)
        val errors = ArrayList<HashError>()
        for ((file, outcome) in results) {
            if (outcome is ContentHash) {
                hashes[file] = outcome
            } else if (outcome is HashError) {
                errors += outcome
            }
        }

        BatchResult(hashes, errors)
    }

    companion object {
        const val ALGORITHM = "SHA-256"

        /** 1 MiB：ADR-AND-014 指定，吞吐与内存的折中。 */
        const val DEFAULT_BUFFER_SIZE = 1 shl 20
    }
}
