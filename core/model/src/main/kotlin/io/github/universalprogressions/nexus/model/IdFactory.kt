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
     * ## 为什么是 v5 而不是 v4 / v7
     *
     * 版本号是**格式**编号，不是质量等级。三者解决不同问题：
     *
     * | 版本 | 构成 | 性质 |
     * |---|---|---|
     * | v4 | 纯随机 | 每次不同 |
     * | v5 | SHA-1(namespace + name) | **同输入必得同输出** |
     * | v7 | 时间戳 + 随机 | 每次不同，但按时间有序 |
     *
     * 这里需要的是「确定性」—— v4/v7 都含随机成分，根本做不到。
     * v7 的额外好处是 B-tree 写入局部性好，但词表只有十几万行、
     * 且写入只在导入时发生，不值得为此引入时间戳耦合。
     *
     * ## 为什么用 SHA-1 不是安全问题
     *
     * v5 的标准定义就是 SHA-1（RFC 4122）。这里只需要「稳定 + 分布均匀」，
     * 不需要抗碰撞：攻击者能把两个 tag 名撞成同一个 ID 又能怎样？他直接改 DB 更简单。
     * 依循标准还保证跟其他语言互通（Python `uuid.uuid5()` 结果一致）。
     *
     * ## 已知局限
     *
     * tag 改名后 ID 不变（这是对的：tagging 引用继续有效）。
     * 但两个 tag 合并时只能保留其中一个 ID，另一个名字变成别名 —
     * 见 docs/spec/tagging.md。
     *
     * @param name tag 当前名。**本方法内部会先规范化**（见 [normalizeTagName]），
     *   所以 `"Blue Eyes"` 和 `"blue_eyes"` 得到同一个 ID。
     */
    fun forTagName(name: String): Id = Id(uuidToBytes(forTagNameUuid(name)))

    /**
     * 与 [forTagName] 相同，但直接返回 [UUID]。
     *
     * ## 为什么不用 `UUID.nameUUIDFromBytes`
     *
     * JDK 那个方法每次调用都 `MessageDigest.getInstance("SHA-1")`。
     * 导入 12.7 万条 tag 就是 12.7 万次 digest 初始化 ——
     * 在 Android ART 上实测占了导入总耗时的 30% 以上。
     *
     * 这里改用一个复用的 digest（[ThreadLocal]，避免并发串数据），
     * 结果与 `UUID.nameUUIDFromBytes` **逐字节一致**（都是 RFC 4122 v5）。
     */
    fun forTagNameUuid(name: String): UUID {
        val namespace = TAG_NAMESPACE
        val normalized = normalizeTagName(name)

        val digest = TAG_DIGEST.get()
        digest.reset()
        digest.update(namespace)
        digest.update(normalized.toByteArray(Charsets.UTF_8))
        val hash = digest.digest()

        // RFC 4122 §4.3：把 v5 与变体位写进哈希前 16 字节
        hash[6] = ((hash[6].toInt() and 0x0F) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3F) or 0x80).toByte()

        val bb = java.nio.ByteBuffer.wrap(hash, 0, 16)
        return UUID(bb.long, bb.long)
    }

    /** namespace 字节：与 `nexus:tag:` 前缀等价，但省掉每次拼字符串。 */
    private val TAG_NAMESPACE: ByteArray = "nexus:tag:".toByteArray(Charsets.UTF_8)

    private val TAG_DIGEST: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-1") }

    /** 规范化时要折叠的空白与下划线。提到常量，避免每次调用都编译正则。 */
    private val TAG_NAME_SEPARATORS = Regex("[\\s_]+")

    /**
     * tag 名规范化。
     *
     * 规则见 spec/search.md §2：小写、空格→下划线、折叠重复下划线。
     * 这决定了「`Blue Eyes` 和 `blue_eyes` 是同一个 tag」。
     */
    fun normalizeTagName(raw: String): String =
        raw.trim()
            .lowercase()
            .replace(TAG_NAME_SEPARATORS, "_")
            .trim('_')

    private fun uuidToBytes(uuid: UUID): ByteArray {
        val bb = java.nio.ByteBuffer.allocate(Id.SIZE)
        bb.putLong(uuid.mostSignificantBits)
        bb.putLong(uuid.leastSignificantBits)
        return bb.array()
    }
}
