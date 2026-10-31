package io.github.universalprogressions.nexus.model

import java.nio.ByteBuffer
import java.util.UUID

/**
 * 所有实体 ID 的统一表示。
 *
 * 用 16 字节（UUID 长度）而不是 `String`：
 * - `BLOB` 主键在 SQLite 里比 36 字符的文本快得多，索引也小；
 * - 没有格式歧义（大小写、连字符）。
 *
 * ## 为什么是普通 class 而不是 value class
 *
 * 包着 `ByteArray` 就必须自定义 `equals`/`hashCode`（数组是引用相等），
 * 而 Kotlin 的 `value class` **禁止**手写这两个成员（保留给未来版本）。
 * 所以退一步用普通 class，代价是一次对象分配 —— 对 ID 这种短命对象可以接受。
 *
 * 注意：**`.sq` 里必须写 `BLOB`，不能写 `BLOB(16)`** ——
 * SQLDelight 2.4.1 的解析器不接受带长度的 BLOB（见 ADR-AND-021 的 spike 结果）。
 * 长度约束靠构造器的 `require` 保证。
 *
 * @param bytes 16 字节。**构造后会防御性拷贝**，外部修改原数组不影响本对象。
 */
class Id(bytes: ByteArray) {

    private val value: ByteArray = bytes.copyOf()

    init {
        require(bytes.size == SIZE) { "Id must be $SIZE bytes, got ${bytes.size}" }
    }

    /** 内部字节的防御性拷贝。热路径请缓存结果，不要反复调用。 */
    fun toByteArray(): ByteArray = value.copyOf()

    /** 人类可读形式，用于日志与 UI 调试。**不要**拿它当数据库键。 */
    fun asUuidString(): String {
        val bb = ByteBuffer.wrap(value)
        return UUID(bb.long, bb.long).toString()
    }

    private var cachedHash: Int = 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Id) return false
        return value.contentEquals(other.value)
    }

    override fun hashCode(): Int {
        if (cachedHash == 0) cachedHash = value.contentHashCode()
        return cachedHash
    }

    override fun toString(): String = asUuidString()

    companion object {
        const val SIZE = 16

        /** 从不含敏感信息的十六进制字符串构造。 */
        fun fromUuidString(text: String): Id? = runCatching {
            val uuid = UUID.fromString(text)
            Id(
                ByteBuffer.allocate(SIZE)
                    .putLong(uuid.mostSignificantBits)
                    .putLong(uuid.leastSignificantBits)
                    .array(),
            )
        }.getOrNull()
    }
}

/**
 * 内容哈希。SHA-256 = 32 字节。见 ADR-AND-014。
 *
 * 与 [Id] 同样用普通 class 包装 `ByteArray`，理由见上。
 */
class ContentHash(bytes: ByteArray) {

    private val value: ByteArray = bytes.copyOf()

    init {
        require(bytes.size == SIZE) { "ContentHash must be $SIZE bytes, got ${bytes.size}" }
    }

    fun toByteArray(): ByteArray = value.copyOf()

    /** 小写十六进制，用于日志与备份 manifest 的文件名。 */
    fun toHex(): String = value.joinToString("") { "%02x".format(it) }

    private var cachedHash: Int = 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContentHash) return false
        return value.contentEquals(other.value)
    }

    override fun hashCode(): Int {
        if (cachedHash == 0) cachedHash = value.contentHashCode()
        return cachedHash
    }

    override fun toString(): String = toHex()

    companion object {
        const val SIZE = 32

        /** 从十六进制字符串还原。长度或字符非法时返回 null。 */
        fun fromHex(hex: String): ContentHash? {
            if (hex.length != SIZE * 2) return null
            val out = ByteArray(SIZE)
            for (i in 0 until SIZE) {
                val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
                val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return ContentHash(out)
        }
    }
}
