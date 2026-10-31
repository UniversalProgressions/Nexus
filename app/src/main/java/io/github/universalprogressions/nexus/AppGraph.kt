package io.github.universalprogressions.nexus

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.github.universalprogressions.nexus.browse.DirectoryBrowser
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.PresetDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.GalleryImporter
import io.github.universalprogressions.nexus.library.WorkRefresher
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File

/**
 * 应用级依赖容器。
 *
 * ## 为什么需要它
 *
 * 数据库连接**必须是单例**：`AndroidSqliteDriver` 每次构造都会开新连接，
 * 多个连接同时写会撞 `SQLITE_BUSY`，事务语义也会变得不可预测。
 *
 * 把重对象（driver、database、importer）提到这里只建一次。
 *
 * 不是正式的 DI 方案（没引入 Hilt），但模块还少，手工装配更直观。
 */
object AppGraph {

    @Volatile
    private var database: NexusDatabase? = null

    @Volatile
    private var importer: GalleryImporter? = null

    /**
     * 拿到（必要时初始化）数据库。
     *
     * ## 首次启动的预编译库
     *
     * [PresetDatabase.installIfNeeded] 是**同步**的，实测 25–80 ms，
     * 可以在这里直接跑。它只在 `nexus.db` 不存在时真的拷贝。
     */
    fun database(context: Context): NexusDatabase {
        database?.let { return it }

        return synchronized(this) {
            database ?: run {
                val app = context.applicationContext

                // 首次启动：把预编译词表库从 assets 拷到私有目录。
                // assets.openFd 在文件被压缩时会抛异常，所以用 open() 兜底算大小。
                val assetSize = runCatching {
                    app.assets.openFd(PresetDatabase.ASSET_NAME).use { it.length }
                }.getOrElse {
                    app.assets.open(PresetDatabase.ASSET_NAME).use { input ->
                        var total = 0L
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                        }
                        total
                    }
                }

                val dbFile = File(app.filesDir, PresetDatabase.TARGET_NAME)

                // 只在「降级安装」时重建；正常升级靠 SQLDelight 迁移。
                //
                // 必须在 installIfNeeded **之前**判断：installIfNeeded 只在
                // 文件不存在时拷贝，已存在就跳过。
                if (SchemaGuard.needsRebuild(dbFile, NexusDb.Schema.version)) {
                    PresetDatabase.delete(app.filesDir)
                }

                PresetDatabase.installIfNeeded(
                    assetOpener = { app.assets.open(PresetDatabase.ASSET_NAME) },
                    assetSize = assetSize,
                    targetDir = app.filesDir,
                )

                // AndroidSqliteDriver 会自动跑 SQLDelight 的 `migrate()`：
                // 库的 user_version 低于 schema.version 时执行对应的 .sqm。
                // `callbacks = AfterVersion()` 是默认行为，这里显式写出来只是提醒。
                val driver = AndroidSqliteDriver(
                    schema = NexusDb.Schema,
                    context = app,
                    name = dbFile.absolutePath,
                )

                NexusDatabase(driver).also { database = it }
            }
        }
    }

    /** 导入器：需要 device / root 标识，目前用固定值。 */
    fun importer(context: Context): GalleryImporter {
        importer?.let { return it }

        return synchronized(this) {
            importer ?: GalleryImporter(
                database = database(context),
                hasher = Sha256Hasher(),
                // 目前单设备单根。以后做多库根时这里要变成真正的标识。
                deviceId = DEVICE_ID,
                rootId = ROOT_ID,
            ).also { importer = it }
        }
    }

    @Volatile
    private var refresher: WorkRefresher? = null

    /**
     * 「刷新这个作品」的执行器。
     *
     * 底层是 [LibraryScanner]，但只扫**单个作品的目录**。
     * 全盘扫描实测 2.5 万文件、几分钟，且产出无归属的 asset —— 不做。
     */
    fun workRefresher(context: Context): WorkRefresher {
        refresher?.let { return it }

        return synchronized(this) {
            refresher ?: WorkRefresher.default(
                database = database(context),
                deviceId = DEVICE_ID,
                rootId = ROOT_ID,
            ).also { refresher = it }
        }
    }

    fun browser(): DirectoryBrowser = DirectoryBrowser(DirectoryBrowser.sharedRoot())

    // 目前单设备单根。以后做多库根时这里要变成真正的标识。
    const val DEVICE_ID = "local"
    const val ROOT_ID = "shared"
}
