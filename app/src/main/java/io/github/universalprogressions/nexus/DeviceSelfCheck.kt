package io.github.universalprogressions.nexus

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
 * 真机自检：把「JVM 测试覆盖不到的部分」在真实 Android 运行时上再验证一遍。
 *
 * 这里才值得放的东西：
 * - `MessageDigest` 在 ART/Conscrypt 上的实际吞吐；
 * - assets 的存储方式与压缩标志（决定能否拿到 fd）；
 * - `AndroidSqliteDriver` 的实际建库与查询行为。
 *
 * 这不是正式功能代码，验证完可以删。
 */
object DeviceSelfCheck {

    /**
     * @param context 用 applicationContext 传入。**不能存到静态字段里** ——
     *   即便 application context 本身不泄漏 Activity，lint 也不允许，
     *   而按参数传递本来就更清楚。
     */
    suspend fun run(context: Context, report: (CheckResult) -> Unit) =
        withContext(Dispatchers.IO) {
            checkHashing(context, report)
            checkPresetDatabase(context, report)
            checkSchemaConstraints(context, report)
        }

    // ------------------------------------------------------------------ 哈希

    private suspend fun checkHashing(context: Context, report: (CheckResult) -> Unit) {
        val hasher = Sha256Hasher()
        val dir = File(context.cacheDir, "selfcheck").apply { mkdirs() }

        try {
            // 空文件的 SHA-256 是固定值，可脱离实现验证
            val empty = File(dir, "empty.bin").apply { writeBytes(ByteArray(0)) }
            val emptyHex = hasher.hash(empty).toHex()
            val expected = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
            report(
                CheckResult(
                    "SHA-256 空文件",
                    if (emptyHex == expected) emptyHex else "期望 $expected / 实得 $emptyHex",
                    emptyHex == expected,
                ),
            )

            // 大文件吞吐：真机上唯一能反映闪存性能的指标
            val sizeMb = 64
            val big = File(dir, "big.bin")
            val chunk = ByteArray(1 shl 20) { (it * 7 % 256).toByte() }
            big.outputStream().use { out -> repeat(sizeMb) { out.write(chunk) } }

            var lastRead = 0L
            var lastTotal = 0L
            val started = System.nanoTime()
            hasher.hash(big) { read, total ->
                lastRead = read
                lastTotal = total
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            val mbPerSec = if (elapsedMs > 0) sizeMb * 1000.0 / elapsedMs else 0.0

            report(
                CheckResult(
                    "SHA-256 吞吐 (${sizeMb}MB)",
                    "%.1f MB/s，耗时 %d ms，进度 %d/%d".format(
                        mbPerSec, elapsedMs, lastRead, lastTotal,
                    ),
                    lastRead == lastTotal && lastTotal == big.length(),
                ),
            )

            big.delete()
            empty.delete()
        } catch (e: Exception) {
            report(CheckResult("SHA-256", "异常 ${e.javaClass.simpleName}: ${e.message}", false))
        }
    }

    // ------------------------------------------------------------------ 预编译库

    /**
     * 首次启动真正走的路径：把预编译库从 assets 拷到私有目录。
     */
    private fun checkPresetDatabase(context: Context, report: (CheckResult) -> Unit) {
        val dir = File(context.filesDir, "selfcheck-preset")
        PresetDatabase.delete(dir)

        try {
            // 不能用 openFd()：assets 若被压缩会抛 FileNotFoundException。
            // build 里已配 noCompress += "db"，这里仍用流式读，避免配置遗漏时整个自检挂掉。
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
                    "预编译库拷贝",
                    "${assetSize / 1024 / 1024} MB，耗时 ${result.elapsedMillis} ms，" +
                        "大小校验 ${if (sizeMatches) "通过" else "失败"}",
                    result.copied && sizeMatches,
                ),
            )

            // 拷过来的库能直接打开、词表齐全吗？
            val driver = AndroidSqliteDriver(NexusDb.Schema, context, installed.absolutePath)
            val db = NexusDatabase(driver)

            val tagCount = db.tags.count()
            val aliasCount = db.tags.countAliases()
            val girl = db.tags.findByName("1girl")
            val byAlias = db.tags.resolve("sole_female")
            val suggestions = db.tags.suggestByPrefix("blue", limit = 5)

            report(
                CheckResult(
                    "词表内容",
                    "tag=$tagCount alias=$aliasCount 1girl.posts=${girl?.postCount}",
                    tagCount == 126_884L && aliasCount > 30_000L && girl?.postCount == 8_570_570L,
                ),
            )

            report(
                CheckResult(
                    "词表查询",
                    "1girl.category=${girl?.category} / " +
                        "sole_female→${byAlias?.name} / " +
                        "blue→${suggestions.joinToString(",") { it.name }}",
                    girl?.category == TagCategory.General &&
                        byAlias?.name == "1girl" &&
                        suggestions.isNotEmpty(),
                ),
            )

            val version = db.db.metaQueries
                .selectMeta(VERSION_KEY)
                .executeAsOneOrNull()
            report(
                CheckResult("词表版本标记", "version=$version", version == "2026-10-22"),
            )
        } catch (e: Exception) {
            report(CheckResult("预编译库", "异常 ${e.javaClass.simpleName}: ${e.message}", false))
        } finally {
            PresetDatabase.delete(dir)
        }
    }

    // ------------------------------------------------------------------ 约束

    /**
     * schema 层面的约束在 Android 的 SQLite 上是否真的生效。
     *
     * 用独立的临时空库，不碰预编译库。
     */
    private fun checkSchemaConstraints(context: Context, report: (CheckResult) -> Unit) {
        val dbName = "selfcheck-schema.db"
        context.deleteDatabase(dbName)

        try {
            val driver = AndroidSqliteDriver(NexusDb.Schema, context, dbName)
            val db = NexusDatabase(driver)

            report(
                CheckResult("建空库", "初始 tag 数 ${db.tags.count()}", db.tags.count() == 0L),
            )

            // 部分唯一索引：同一 asset 的第二个 primary 必须被拒
            val rejected = runCatching {
                val assetId = ByteArray(16) { 1 }
                val hash = ByteArray(32) { 2 }
                db.db.assetQueries.insertAsset(assetId, hash, System.currentTimeMillis(), 0, "image")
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
                    "部分唯一索引（两个 primary）",
                    if (rejected) "第二个 primary 被拒绝" else "未被拒绝，索引可能没生效",
                    rejected,
                ),
            )
        } catch (e: Exception) {
            report(CheckResult("schema 约束", "异常 ${e.javaClass.simpleName}: ${e.message}", false))
        } finally {
            System.gc()
            context.deleteDatabase(dbName)
        }
    }

    private const val VERSION_KEY = "tag_vocabulary_version"
}
