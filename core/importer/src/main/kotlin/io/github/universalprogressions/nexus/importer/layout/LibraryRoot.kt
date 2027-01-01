package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 库根的初始化与识别。
 *
 * 见 `docs/spec/storage-layout.md` §2。库根是**公共存储里的一个普通目录**，
 * 我们只做三件事：
 *
 * 1. 建目录；
 * 2. 放 `.nomedia`（阻止 MediaStore 索引其中的图片，相册不显示）；
 * 3. 放 `.nexus-root.json`（让「这是不是一个 Nexus 库根」变成 O(1) 判断）。
 *
 * ## 为什么不需要用户授权
 *
 * 走 `MANAGE_EXTERNAL_STORAGE` + 真实路径（ADR-AND-027），默认根可以直接创建，
 * 用户零操作。这与 SAF 方案最大的体验差异就在这里。
 *
 * ## 卸载不丢
 *
 * 这些文件在公共存储上，App 卸载不会删。重装后只要重新授予全文件权限，
 * 就能按路径 + sidecar 全量重建（§7.1）。
 */
object LibraryRoot {

    /** `.nexus-root.json` 的内容。 */
    @Serializable
    data class Marker(
        @SerialName("schema") val schema: Int = CURRENT_SCHEMA,
        @SerialName("kind") val kind: String = KIND,
        @SerialName("created_at") val createdAt: Long = 0L,
    ) {
        companion object {
            const val CURRENT_SCHEMA = 1
            const val KIND = "nexus-root"
        }
    }

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /**
     * 默认库根：`{外部存储}/Nexus`。
     *
     * 不在这里调用 `Environment.getExternalStorageDirectory()` ——
     * 那是 Android API，本模块是纯 JVM，由调用方传入。
     *
     * @param externalStorageRoot 通常是 `Environment.getExternalStorageDirectory()`。
     */
    fun defaultRoot(externalStorageRoot: File): File =
        File(externalStorageRoot, DEFAULT_DIR_NAME)

    /** 默认目录名。 */
    const val DEFAULT_DIR_NAME = "Nexus"

    /**
     * 确保库根已初始化：目录存在、有 `.nomedia`、有库根标识。
     *
     * **幂等**，可以每次启动调用。
     *
     * ## `.nomedia` 只在根放一个 —— 已经真机验证
     *
     * 2026-11-01 在 Xiaomi 2312CRAD3C（Android 14）上做了对照实验：
     *
     * | 文件 | 位置 | 是否进 MediaStore |
     * |---|---|---|
     * | 同一个 jpg | `/Download/nexuscontrol/`（无 `.nomedia`） | ✅ 已索引 |
     * | 同一个 jpg | `/Nexus/nhentai/111111/`（祖父目录有 `.nomedia`） | ❌ 未索引 |
     *
     * 所以 **`.nomedia` 会向子树继承**，不需要在每个 work 目录里重复放。
     * 这很重要：一库几万个作品目录，每个都放一个 `.nomedia` 既丑又慢。
     *
     * 已验证 Android 14 的行为；更低版本未测（但那几版用的是同一套
     * MediaProvider 逻辑，风险低）。
     *
     * @param clock 创建时间来源，测试可注入。
     * @return 初始化结果；失败时 [Result.errors] 非空，但**不抛异常** ——
     *   库根初始化失败应该让 UI 提示，而不是让 App 崩。
     */
    suspend fun ensure(root: File, clock: () -> Long = System::currentTimeMillis): Result =
        withContext(Dispatchers.IO) {
            val errors = mutableListOf<String>()

            if (!root.exists() && !root.mkdirs()) {
                errors += "无法创建库根目录：${root.absolutePath}"
                return@withContext Result(root, created = false, errors)
            }
            if (!root.isDirectory) {
                errors += "库根不是目录：${root.absolutePath}"
                return@withContext Result(root, created = false, errors)
            }

            // 只判断“目录存在”不够：没有「所有文件访问」权限时，
            // 部分 ROM 仍能 stat 到目录和标识文件，但 listFiles() 返回 null。
            // 此时不能报“已初始化”，否则恢复会静默扫到 0 个 sidecar。
            if (!hasListingAccess(root)) {
                errors += "无法读取库根目录（需要在系统设置中开启「所有文件访问」权限）：${root.absolutePath}"
                return@withContext Result(root, created = false, errors)
            }

            val created = run {
                val marker = File(root, LibraryPath.ROOT_MARKER_NAME)
                if (marker.exists()) {
                    false
                } else {
                    runCatching {
                        marker.writeText(json.encodeToString(Marker(createdAt = clock())))
                        true
                    }.getOrElse {
                        errors += "无法写库根标识：${it.message}"
                        false
                    }
                }
            }

            val nomedia = File(root, LibraryPath.NOMEDIA_NAME)
            if (!nomedia.exists()) {
                if (!runCatching { nomedia.createNewFile() }.getOrDefault(false)) {
                    errors += "无法创建 .nomedia"
                }
            }

            Result(root, created = created, errors = errors)
        }

    data class Result(
        val root: File,
        /** 是否是本次新建的库根（之前不存在标识文件）。 */
        val created: Boolean,
        val errors: List<String> = emptyList(),
    ) {
        val ok: Boolean get() = errors.isEmpty()
    }

    /**
     * 判断一个目录看起来是不是 Nexus 库根。
     *
     * 只看标识文件，**不看内容** —— 用来在 UI 上提示「这个目录已经是 Nexus 库」，
     * 或者防止用户把库根选到某个 `artists/{id}` 子目录里。
     */
    fun looksLikeRoot(dir: File): Boolean =
        File(dir, LibraryPath.ROOT_MARKER_NAME).isFile

    /**
     * 应用进程是否真的能列出这个目录。
     *
     * 不能只用 [File.isDirectory]：授权被撤销 / 重装后，文件路径和标识
     * 仍可能被 stat 到，但读取目录会 EACCES。恢复扫描必须把这种情况
     * 当作“没有权限”，而不是“空库”。
     */
    fun hasListingAccess(dir: File): Boolean =
        dir.isDirectory && dir.listFiles() != null

    /** 读取库根标识；不存在或无法解析返回 null。 */
    fun readMarker(dir: File): Marker? {
        val file = File(dir, LibraryPath.ROOT_MARKER_NAME)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<Marker>(file.readText()) }.getOrNull()
    }

    /**
     * 找出根下所有 work 容器目录（`gallery/`、旧 `nhentai/`、`danbooru/`、`pixiv/`）。
     *
     * 恢复流程用来决定从哪里开始遍历；不存在就返回空列表，不报错。
     */
    fun siteDirs(root: File): List<File> =
        listOf(
            LibraryPath.DIR_GALLERY,
            LibraryPath.SITE_NHENTAI,
            LibraryPath.SITE_DANBOORU,
            LibraryPath.SITE_PIXIV,
            LocalHashStore.DIR_LOCAL,
        )
            .map { File(root, it) }
            .filter { it.isDirectory }
}
