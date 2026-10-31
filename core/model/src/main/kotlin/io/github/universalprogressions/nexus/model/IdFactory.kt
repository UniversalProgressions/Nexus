package io.github.universalprogressions.nexus.model

import java.security.MessageDigest
import java.util.UUID

/**
 * 实体 ID 的生成策略。
 *
 * 分成两类，因为它们的**稳定性要求不同**：
 *
 * | 实体 | 策略 | 为什么 |
 * |---|---|---|
 * | Asset / Work / Collection | 随机 UUIDv4 | 身份由用户行为决定，不需要跨设备一致 |
 * | Tag（词表） | 确定性 UUIDv5 | 重建/跨设备要得到同一个 ID，否则 tagging 引用全断 |
 *
 * 见 data-model.md §3：「词表标签 ID 可由名字确定性生成」。
 */
object IdFactory {

    /** 生成新实体的随机 ID。 */
    fun random(): Id = Id(uuidToBytes(UUID.randomUUID()))

    /**
     * 由名字确定性生成词表标签 ID。
     *
     * 同一个 [name] 永远得到同一个 [Id] —— 这是导入幂等、
     * 以及「DB 重建后 tagging 引用仍然有效」的基础。
     *
     * 用 UUIDv5（SHA-1 + 固定 namespace）。用 SHA-1 不是安全问题：
     * 这里只需要「稳定且分布均匀」，不需要抗碰撞攻击 ——
     * 攻击者无法通过构造 tag 名造成实际危害。
     *
     * @param name tag 当前名。**调用方负责先规范化**（见 [normalizeTagName]）。
     */
    fun forTagName(name: String): Id =
        Id(uuidToBytes(UUID.nameUUIDFromBytes(("nexus:tag:" + normalizeTagName(name)).toByteArray())))

    /**
     * tag 名规范化。
     *
     * 规则见 spec/search.md §2：小写、空格→下划线、折叠重复下划线。
     * 这决定了「`Blue Eyes` 和 `blue_eyes` 是同一个 tag」。
     */
    fun normalizeTagName(raw: String): String =
        raw.trim()
            .lowercase()
            .replace(Regex("[\\s_]+"), "_")
            .trim('_')

    private fun uuidToBytes(uuid: UUID): ByteArray {
        val bb = java.nio.ByteBuffer.allocate(Id.SIZE)
        bb.putLong(uuid.mostSignificantBits)
        bb.putLong(uuid.leastSignificantBits)
        return bb.array()
    }
}
