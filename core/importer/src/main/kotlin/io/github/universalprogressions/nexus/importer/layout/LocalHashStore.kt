package io.github.universalprogressions.nexus.importer.layout

import java.io.File

/**
 * `Nexus/local` 的内容寻址存储。
 *
 * 本地域只在这里按 SHA-256 去重；绝不拿这里的 hash 去和 Danbooru / Pixiv / gallery
 * 等其他来源域比较或合并。路径与 Danbooru 的两级哈希桶同构：
 * `<root>/local/<sha[0:2]>/<sha[2:4]>/<sha>.<ext>`。
 */
object LocalHashStore {

    const val DIR_LOCAL = "local"
    private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

    fun normalizeSha256(input: String): String {
        val normalized = input.trim().lowercase()
        require(SHA256_HEX.matches(normalized)) { "invalid sha256: $input" }
        return normalized
    }

    /**
     * 相对于库根的路径；库内展示/持久化优先使用这个 POSIX 形式。
     */
    fun relativePath(sha256: String, extension: String): String {
        val hash = normalizeSha256(sha256)
        val ext = normalizeExtension(extension)
        return "$DIR_LOCAL/${hash.substring(0, 2)}/${hash.substring(2, 4)}/$hash.$ext"
    }

    fun bucketDir(root: File, sha256: String): File {
        val hash = normalizeSha256(sha256)
        return File(File(File(root, DIR_LOCAL), hash.substring(0, 2)), hash.substring(2, 4))
    }

    fun targetFile(root: File, sha256: String, extension: String): File {
        val hash = normalizeSha256(sha256)
        return File(bucketDir(root, hash), "$hash.${normalizeExtension(extension)}")
    }

    /**
     * 在 local 桶里按内容 hash 查找已有媒体。
     *
     * 不比较文件名、也不看其他来源目录。Work/Pool sidecar 不算媒体；同一个 hash
     * 即使换了扩展名也能找到。找不到时返回 null。
     */
    fun findExisting(root: File, sha256: String): File? {
        val hash = normalizeSha256(sha256)
        val dir = bucketDir(root, hash)
        if (!dir.isDirectory) return null
        return dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.filter { it.name.startsWith("$hash.") }
            ?.filterNot {
                it.name.endsWith(WorkSidecarV4.FILE_SUFFIX) ||
                    it.name.endsWith(".tmp") ||
                    it.name.endsWith(".part")
            }
            ?.sortedBy { it.name }
            ?.firstOrNull()
    }

    fun workSidecarFile(imageFile: File): File = File(
        imageFile.parentFile,
        imageFile.name + WorkSidecarV4.FILE_SUFFIX,
    )

    private fun normalizeExtension(input: String): String {
        val normalized = input.trim().removePrefix(".").lowercase()
        require(normalized.isNotEmpty() && normalized.none { it == '/' || it == '\\' }) {
            "invalid media extension: $input"
        }
        return normalized
    }
}
