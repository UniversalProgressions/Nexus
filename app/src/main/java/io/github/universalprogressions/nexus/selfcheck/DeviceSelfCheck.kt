package io.github.universalprogressions.nexus.selfcheck

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.PresetDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 首次启动自检。
 *
 * ## 为什么要有它
 *
 * 这些是 JVM 单测覆盖不到的东西：
 * - `MessageDigest` 在 ART/Conscrypt 上的实际行为；
 * - assets 的存储方式与压缩标志（决定能否拿到 fd）；
 * - `AndroidDatabaseDriver` 的真实建库与查询。
 *
 * 第一次打开应用时跑一遍，用户如果遇到问题，截图或复制诊断信息就能定位。
 *
 * ## 阻断 vs 信息
 *
 * 见 [CheckResult.blocking]：预编译库和 schema 是阻断性的，
 * 哈希速度是信息性的 —— 慢不该阻止用户使用。
 */
object DeviceSelfCheck {

    suspend fun run(context: Context, report: (CheckResult) -> Unit) =
        withContext(Dispatchers.IO) {
            checkPresetDatabase(context, report)
            checkSchemaConstraints(context, report)
            checkHashing(context, report)
        }

    // ------------------------------------------------------------------ 预编译库

    /** **阻断性**：没有词表 App 没法用。 */
    private fun checkPresetDatabase(context: Context, report: (CheckResult) -> Unit) {
        val dir = File(context.filesDir, "selfcheck-preset")
        PresetDatabase.delete(dir)

        try {
            // 不能用 openFd()：assets 若被压缩会抛 FileNotFoundException。
            val assetSize = context.assets.open(PresetDatabase.ASSET_NAME).use { input ->
                var total = 0L
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                }
                total
            }

            val result = PresetDatabase.installIfNeeded(
                assetOpener = { context.assets.open(PresetDatabase.ASSET_NAME) },
                assetSize = assetSize,
                targetDir = dir,
            )

            val installed = File(dir, PresetDatabase.TARGET_NAME)
            val sizeMatches = installed.length() == assetSize

            report(
                CheckResult(
                    name = "词表库拷贝",
                    detail = "${assetSize / 1024 / 1024} MB，${result.elapsedMillis} ms，" +
                        "大小校验${if (sizeMatches) "通过" else "失败"}",
                    passed = result.copied && sizeMatches,
                    blocking = true,
                ),
            )

            val driver = AndroidSqliteDriver(NexusDb.Schema, context, installed.absolutePath)
            val db = NexusDatabase(driver)
            val tagCount = db.tags.count()
            val girl = db.tags.findByName("1girl")
            val byAlias = db.tags.resolve("sole_female")

            report(
                CheckResult(
                    name = "词表内容",
                    detail = "tag=$tagCount，" +
                        "1girl=${girl?.category}/${girl?.postCount}，" +
                        "别名 sole_female→${byAlias?.name}",
                    passed = tagCount == EXPECTED_TAG_COUNT &&
                        girl?.category == TagCategory.General &&
                        girl.postCount == EXPECTED_1GIRL_POSTS &&
                        byAlias?.name == "1girl",
                    blocking = true,
                ),
            )
        } catch (e: Exception) {
            report(
                CheckResult(
                    name = "词表库",
                    detail = "异常 ${e.javaClass.simpleName}: ${e.message}",
                    passed = false,
                    blocking = true,
                ),
            )
        } finally {
            PresetDatabase.delete(dir)
            // 自检用的是临时目录，删库之外把目录本身也清掉，
            // 否则 filesDir 下会留一个空的 selfcheck-preset/。
            dir.delete()
        }
    }

    // ------------------------------------------------------------------ schema

    /** **阻断性**：建库失败说明 schema 有问题。 */
    private fun checkSchemaConstraints(context: Context, report: (CheckResult) -> Unit) {
        val dbName = "selfcheck-schema.db"
        context.deleteDatabase(dbName)

        try {
            val driver = AndroidSqliteDriver(NexusDb.Schema, context, dbName)
            val db = NexusDatabase(driver)

            // 部分唯一索引：同一 asset 的第二个 primary 必须被拒
            val rejected = runCatching {
                val assetId = ByteArray(16) { 1 }
                val hash = ByteArray(32) { 2 }
                db.db.assetQueries.insertAsset(
                    assetId, hash, System.currentTimeMillis(), 0, "image", null, "unknown",
                )
                db.db.assetQueries.insertLocation(
                    ByteArray(16) { 10 }, assetId, "dev", "/a.png",
                    "root", "original", 1, 0, 1, 1, 1,
                )
                db.db.assetQueries.insertLocation(
                    ByteArray(16) { 11 }, assetId, "dev", "/b.png",
                    "root", "original", 1, 0, 1, 1, 1,
                )
            }.isFailure

            report(
                CheckResult(
                    name = "数据库 schema",
                    detail = if (rejected) {
                        "建库成功，部分唯一索引生效"
                    } else {
                        "建库成功，但第二个 primary 未被拒绝"
                    },
                    passed = rejected,
                    blocking = true,
                ),
            )
        } catch (e: Exception) {
            report(
                CheckResult(
                    name = "数据库 schema",
                    detail = "异常 ${e.javaClass.simpleName}: ${e.message}",
                    passed = false,
                    blocking = true,
                ),
            )
        } finally {
            System.gc()
            context.deleteDatabase(dbName)
        }
    }

    // ------------------------------------------------------------------ 哈希

    /** **信息性**：慢不是错误。 */
    private suspend fun checkHashing(context: Context, report: (CheckResult) -> Unit) {
        val hasher = Sha256Hasher()
        val dir = File(context.cacheDir, "selfcheck").apply { mkdirs() }

        try {
            val empty = File(dir, "empty.bin").apply { writeBytes(ByteArray(0)) }
            val emptyHex = hasher.hash(empty).toHex()
            val expected = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
            report(
                CheckResult(
                    name = "SHA-256 正确性",
                    detail = if (emptyHex == expected) "空文件哈希正确" else "期望 $expected / 实得 $emptyHex",
                    passed = emptyHex == expected,
                    blocking = false,
                ),
            )

            val sizeMb = 32
            val big = File(dir, "big.bin")
            val chunk = ByteArray(1 shl 20) { (it * 7 % 256).toByte() }
            big.outputStream().use { out -> repeat(sizeMb) { out.write(chunk) } }

            val started = System.nanoTime()
            hasher.hash(big)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            val mbPerSec = if (elapsedMs > 0) sizeMb * 1000.0 / elapsedMs else 0.0

            report(
                CheckResult(
                    name = "SHA-256 吞吐",
                    detail = "%.1f MB/s（${sizeMb}MB / ${elapsedMs}ms）".format(mbPerSec),
                    passed = true, // 只报告，不判断快慢
                    blocking = false,
                ),
            )

            big.delete()
            empty.delete()
        } catch (e: Exception) {
            report(
                CheckResult(
                    name = "SHA-256",
                    detail = "异常 ${e.javaClass.simpleName}: ${e.message}",
                    passed = false,
                    blocking = false,
                ),
            )
        }
    }

    private const val EXPECTED_TAG_COUNT = 126_884L
    private const val EXPECTED_1GIRL_POSTS = 8_570_570L
}
