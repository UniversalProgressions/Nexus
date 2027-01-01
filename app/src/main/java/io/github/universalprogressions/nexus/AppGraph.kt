package io.github.universalprogressions.nexus

import android.util.Log
import android.content.Context
import android.os.Environment
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.github.universalprogressions.nexus.account.DanbooruAccountStore
import io.github.universalprogressions.nexus.account.EhentaiAccountStore
import io.github.universalprogressions.nexus.ehentai.EhentaiClient
import io.github.universalprogressions.nexus.nhentai.NhentaiClient
import io.github.universalprogressions.nexus.browse.DirectoryBrowser
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.PresetDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruTreeFetcher
import io.github.universalprogressions.nexus.importer.DanbooruMetadataBackfill
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.GalleryImporter
import io.github.universalprogressions.nexus.importer.WorkDeleter
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.importer.layout.GalleryDirectoryMigration
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3MigrationService
import io.github.universalprogressions.nexus.database.WorkMemberPositionBackfill
import io.github.universalprogressions.nexus.database.WorkSourceTagBackfill
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryRecovery
import io.github.universalprogressions.nexus.importer.layout.LibraryRoot
import io.github.universalprogressions.nexus.importer.layout.LibraryWriter
import io.github.universalprogressions.nexus.importer.layout.WorkPoolShadowMigrationGate
import io.github.universalprogressions.nexus.library.WorkRefresher
import io.github.universalprogressions.nexus.library.DanbooruPoolAuditEngine
import io.github.universalprogressions.nexus.sqlite.NexusDb
import io.github.universalprogressions.nexus.storage.DoctorChecker
import okhttp3.OkHttpClient
import io.github.universalprogressions.nexus.pixiv.PixivClient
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

                // 只有**降级安装**（库比代码新）才重建。
                // 正常的 schema 变更交给 SQLDelight 的 `.sqm` 迁移，
                // 用户数据不会丢。见 docs/spec/schema-migration.md。
                //
                // 必须在 installIfNeeded **之前**判断：它只在文件不存在时拷贝。
                if (SchemaGuard.isStale(dbFile, NexusDb.Schema.version)) {
                    PresetDatabase.delete(app.filesDir)
                }

                PresetDatabase.installIfNeeded(
                    assetOpener = { app.assets.open(PresetDatabase.ASSET_NAME) },
                    assetSize = assetSize,
                    targetDir = app.filesDir,
                )

                // 迁移可能把词表 DROP 掉了（见 VocabularyInstaller）。
                // 必须在 driver 创建**之前**修：它要独占库文件做 ATTACH。
                repairVocabularyIfNeeded(app, dbFile)

                // driver 会自动根据 user_version 跑 `.sqm` 迁移，
                // 不需要我们手动调度，也不需要再记录什么指纹。
                val driver = AndroidSqliteDriver(
                    schema = NexusDb.Schema,
                    context = app,
                    name = dbFile.absolutePath,
                )

                NexusDatabase(driver).also { db ->
                    database = db
                    // ADR-AND-038：旧 /Nexus/nhentai/... 一次性迁到来源中立的 gallery/<workId>/。
                    // 幂等；失败不阻止启动（下次启动或 Storage 刷新仍可重试）。
                    runCatching {
                        GalleryDirectoryMigration(db).migrateLegacyNhentaiDirectories(libraryRoot(app))
                    }.onFailure { Log.w("NexusMigration", "gallery directory migration failed", it) }
                    // 已处于 gallery/<uuid>/ 的一层目录迁到两级 UUID 桶。
                    runCatching {
                        GalleryDirectoryMigration(db).migrateOneLevelGalleries(libraryRoot(app))
                    }.onFailure { Log.w("NexusMigration", "gallery bucket migration failed", it) }
                    // 旧多成员 work：按自然序把 position 固化，并启用 work_asset_order 唯一索引。
                    runCatching { WorkMemberPositionBackfill.run(db) }
                        .onFailure { Log.w("NexusMigration", "member position backfill failed", it) }
                    // 旧 nhentai work 的 Import 标签补成 work_source_tag；新导入由 importer 写原始标签。
                    runCatching { WorkSourceTagBackfill.run(db) }
                        .onFailure { Log.w("NexusMigration", "work source tag backfill failed", it) }
                    // Phase 1B：用旧 DB 补出 UUID/手工标签/来源标签，升级旧 v2 gallery sidecar。
                    // 必须在目录迁移和来源标签回填之后；失败不阻止启动，运行时仍可读 v2。
                    runCatching {
                        val report = GallerySidecarV3MigrationService(db)
                            .migrateAll()
                        if (report.problems.isNotEmpty()) {
                            Log.w(
                                "NexusMigration",
                                "sidecar v3 migration: ${report.migrated} migrated, " +
                                    "${report.alreadyCurrent} current, " +
                                    "${report.problems.size} problems: " +
                                    report.problems.joinToString("; "),
                            )
                        }
                    }.onFailure { Log.w("NexusMigration", "sidecar v3 migration failed", it) }
                }
            }
        }
    }

    /**
     * 词表自愈（见 [VocabularyInstaller]）。
     *
     * 只在版本标记缺失时执行一次；补完写回标记，之后每次启动只是一条 SELECT。
     * 失败时保持原状并留待下次重试 —— 不因为补词表失败而让整个应用起不来。
     */
    private fun repairVocabularyIfNeeded(app: Context, dbFile: File) {
        if (!VocabularyInstaller.needsRepair(dbFile)) return

        // ATTACH 只认文件路径；assets 是流，先落到缓存（补完即删）。
        val presetCopy = File(app.cacheDir, "nexus-preset-repair.db")
        runCatching {
            app.assets.open(PresetDatabase.ASSET_NAME).use { input ->
                presetCopy.outputStream().use { output -> input.copyTo(output) }
            }
            VocabularyInstaller.repair(dbFile, presetCopy)
        }
        presetCopy.delete()
    }

    /** 导入器：需要 device / root 标识，目前用固定值。 */    fun importer(context: Context): GalleryImporter {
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

    @Volatile
    private var deleter: WorkDeleter? = null

    /**
     * 删除 Work 的执行器。
     *
     * 删什么由 Work 的 `layout` 决定，不由全局开关决定：
     * nhentai（folder_per_work）删目录，danbooru（flat）删文件，
     * 用户手动（indexed_only）只删 DB。
     */
    fun workDeleter(context: Context): WorkDeleter {
        deleter?.let { return it }

        return synchronized(this) {
            deleter ?: WorkDeleter(database(context)).also { deleter = it }
        }
    }

    @Volatile
    private var organizer: LibraryOrganizer? = null

    /**
     * 「整理」执行器：把就地 work 托管到 Nexus 布局。
     *
     * 规则见 `docs/spec/storage-layout.md` §6。注意它**默认不删源文件** ——
     * 用户点整理是让我们纳管，不是让我们删他原来的东西。
     */
    fun libraryOrganizer(context: Context): LibraryOrganizer {
        organizer?.let { return it }

        return synchronized(this) {
            organizer ?: LibraryOrganizer(
                database = database(context),
                writer = LibraryWriter(Sha256Hasher()),
            ).also { organizer = it }
        }
    }

    /**
     * 默认库根：`{外部存储}/Nexus`。
     *
     * 走真实路径 + `MANAGE_EXTERNAL_STORAGE`（ADR-AND-027），
     * 不需要用户选目录，可以直接创建。
     */
    fun libraryRoot(@Suppress("UNUSED_PARAMETER") context: Context): File =
        LibraryRoot.defaultRoot(Environment.getExternalStorageDirectory())

    /**
     * 后台启动时最多运行一次的 Work/Pool 迁移。
     *
     * 第一阶段只写新 Pool/Work 记录和 v4 sidecar；第二阶段删除已迁成 Pool 的旧 Work
     * 投影并验证约束。两个阶段各有持久化完成标记；阻塞或错误不会标记完成，下次启动可重试。
     */
    fun runWorkPoolShadowMigrationIfNeeded(context: Context): String {
        val db = database(context)
        if (!WorkPoolShadowMigrationGate.isDone(db)) {
            val shadowStatus = runCatching {
                WorkPoolShadowMigrationGate.runIfNeeded(db, libraryRoot(context))
            }.fold(
                onSuccess = { outcome ->
                    when {
                        outcome == null -> "done"
                        !outcome.plan.applicable -> {
                            Log.w(
                                "NexusMigration",
                                "work/pool shadow migration blocked: " +
                                    outcome.plan.blockers.take(12).joinToString("; ") {
                                        "${it.workId?.asUuidString() ?: "-"}: ${it.message}"
                                    },
                            )
                            "blocked"
                        }
                        outcome.sidecarErrors.isNotEmpty() || outcome.workSidecarErrors.isNotEmpty() -> {
                            Log.w(
                                "NexusMigration",
                                "work/pool shadow sidecar errors: " +
                                    (outcome.sidecarErrors + outcome.workSidecarErrors)
                                        .take(12).joinToString("; "),
                            )
                            "partial"
                        }
                        else -> "done"
                    }
                },
                onFailure = {
                    Log.w("NexusMigration", "work/pool shadow migration failed", it)
                    "failed"
                },
            )
            if (shadowStatus != "done") return shadowStatus
        }
        return runCatching {
            WorkPoolShadowMigrationGate.runFinalizationIfNeeded(db)
        }.fold(
            onSuccess = { report ->
                when {
                    report == null -> "done"
                    report.verified -> {
                        Log.i(
                            "NexusMigration",
                            "work/pool finalization done: removed=${report.removedWorks}, " +
                                "mergedTaggings=${report.mergedTaggings}, " +
                                "mergedUserArtists=${report.mergedUserArtists}",
                        )
                        "done"
                    }
                    else -> {
                        Log.w(
                            "NexusMigration",
                            "work/pool finalization blocked: " +
                                report.blockers.take(12).joinToString("; "),
                        )
                        "partial"
                    }
                }
            },
            onFailure = {
                Log.w("NexusMigration", "work/pool finalization failed", it)
                "failed"
            },
        )
    }

    @Volatile
    private var recovery: LibraryRecovery? = null

    /**
     * 恢复执行器：从磁盘重建 DB。
     *
     * 用于「DB 损坏重建」与「重装后恢复」两个场景（storage-layout.md §7.1）。
     * 它只读磁盘、只往 DB 里补，**不删任何东西**。
     */
    fun libraryRecovery(context: Context): LibraryRecovery {
        recovery?.let { return it }

        return synchronized(this) {
            recovery ?: LibraryRecovery(
                database = database(context),
                hasher = Sha256Hasher(),
                deviceId = DEVICE_ID,
                rootId = ROOT_ID,
            ).also { recovery = it }
        }
    }

    /**
     * Doctor：检查库的一致性（孤儿、丢失、悬空标签等）。
     *
     * 无状态，不缓存 —— 每次都要看最新快照。
     */
    fun doctorChecker(context: Context): DoctorChecker =
        DoctorChecker(database(context))

    /**
     * Danbooru 关系树拉取器。
     *
     * 无状态，每次新建 —— 它只是包了一层 [DanbooruClient]。
     */
    fun danbooruTreeFetcher(): DanbooruTreeFetcher = DanbooruTreeFetcher(danbooruClient())

    /**
     * Danbooru API 客户端。
     *
     * 每次新建（共享 OkHttp 连接池）。限流靠它自己的 [Mutex]，
     * 同一实例内串行；不同实例之间不共享节流。
     */
    fun danbooruClient(): DanbooruClient = DanbooruClient(
        httpClient = SharedHttpClient.instance,
        // Login state is read per request, so existing ViewModels pick up
        // the new credentials immediately after the user signs in.
        authorizationProvider = { url -> DanbooruAccountStore.authorizationFor(url) },
    )

    /** Danbooru pool 的只读全量核对；每次新建，不常驻。 */
    fun danbooruPoolAuditEngine(context: Context): DanbooruPoolAuditEngine {
        val db = database(context)
        return DanbooruPoolAuditEngine(
            database = db,
            client = danbooruClient(),
            postImporter = DanbooruPostImporter(
                database = db,
                deviceId = DEVICE_ID,
                rootId = ROOT_ID,
            ),
        )
    }

    /** e-hentai / exhentai 元数据客户端；cookie 每次请求动态读取。 */
    fun ehentaiClient(): EhentaiClient = EhentaiClient(
        httpClient = SharedHttpClient.instance,
        cookieProvider = { EhentaiAccountStore.cookieHeader() },
    )

    fun nhentaiClient(): NhentaiClient = NhentaiClient(httpClient = SharedHttpClient.instance)

    /**
     * Pixiv 网页 Ajax 客户端。Cookie 由执行器从 WebView 当场读取后传入，
     * 这里只注入请求头，不持久化；cookieProvider 每次请求调用。
     */
    fun pixivClient(cookieProvider: () -> String?): PixivClient =
        PixivClient(
            httpClient = SharedHttpClient.instance,
            cookieProvider = cookieProvider,
        )

    /** 登录页测试凭据用：候选凭据只对这个临时 client 生效，验证通过后才保存。 */
    fun danbooruClientForCredentials(login: String, apiKey: String): DanbooruClient =
        DanbooruClient(
            httpClient = SharedHttpClient.instance,
            authorization = DanbooruClient.basicAuth(login, apiKey),
        )

    fun browser(): DirectoryBrowser = DirectoryBrowser(DirectoryBrowser.sharedRoot())

    /**
     * Danbooru 元数据回填（sidecar raw/md5 + asset.md5）。
     *
     * 每次新建：它是一个一次性的维护任务，不需要常驻单例。
     */
    fun danbooruMetadataBackfill(context: Context): DanbooruMetadataBackfill =
        DanbooruMetadataBackfill(
            database = database(context),
            client = danbooruClient(),
            writer = DanbooruLibraryWriter(Sha256Hasher()),
            hasher = Sha256Hasher(),
        )

    // 目前单设备单根。以后做多库根时这里要变成真正的标识。
    const val DEVICE_ID = "local"
    const val ROOT_ID = "shared"
}

/**
 * 共享的 OkHttp 实例。
 *
 * 不要每次 `OkHttpClient()` —— 那会各自建连接池与线程池。
 * 单例让它复用连接，尤其对 Danbooru 这种需要多次请求的场景。
 */
private object SharedHttpClient {
    val instance: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
}
