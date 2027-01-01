package io.github.universalprogressions.nexus

import io.github.universalprogressions.nexus.gallerydl.TreeScope
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 一屏。
 *
 * ## 为什么用 sealed class + 手写序列化
 *
 * 屏幕只有四个，引入 Navigation 3 要处理 graph、序列化、deep link，
 * 收益不足。手写序列化的代价是每个路由要一个编码和解析，
 * 换来的是完全可控、易调试。
 *
 * ## 序列化的必要性
 *
 * `rememberSaveable` 只认 `Parcelable`/`Serializable`/`Bundle`。
 * 不用 Parcelable（要多一个插件），所以路由编码成字符串。
 * 格式：`<type>` 或 `<type>:<payload>`。
 */
sealed interface Route {

    /**
     * 库列表。
     *
     * @param tagFilters 从详情页带过来的标签筛选（AND 语义，空列表 = 不筛）。
     *   放在路由里而不是只存 ViewModel —— 否则进程回收后筛选会丢。
     * @param sourceFilters 来源筛选 key（`source.site`，无来源用 `nexus:manual`）。
     *   多选为 OR；空列表 = 全部来源。同样放在路由里跟随 tagFilters 持久化。
     */
    data class Library(
        val tagFilters: List<String> = emptyList(),
        val sourceFilters: List<String> = emptyList(),
    ) : Route

    /** 库的 Pool 搜索子页。 */
    data object Pools : Route

    /** 库的 Asset 展示/管理子页。 */
    data object Assets : Route

    /** 单个 Pool 详情。 */
    data class PoolDetail(val poolId: String) : Route

    /**
     * Pool 成员大图查看器。
     *
     * 按 Pool 成员顺序左右滑动查看，不跨 Pool、也不落库；index 是进入时的
     * 成员下标（0-based）。
     */
    data class PoolViewer(val poolId: String, val index: Int) : Route

    data class Detail(val workId: String) : Route

    /**
     * Danbooru 虚拟系列详情。
     *
     * 一棵 parent/child 树在库页面是一张卡；点进去后看全部成员（DFS 先序）。
     * key 用当前根 work 的 id：补全 parent 后根会变，系列卡和详情都要重新定位。
     */
    data class Series(val rootWorkId: String) : Route

    /**
     * 大图查看器。
     *
     * @param workId 看的是哪个作品。
     *   **带上它是为了解耦**：以前依赖「进 Viewer 之前肯定已经
     *   `openWork()` 过」，从库列表直接跳进来时这个前提不成立。
     * @param page 起始页（0-based）。
     */
    data class Viewer(val workId: String, val page: Int) : Route

    data object Import : Route

    /** 无来源本地媒体导入（Nexus/local hash store）。 */
    data object LocalImport : Route

    /** nhentai 直接下载：粘贴 gallery 链接，pages 下载到 staging 后进入统一 gallery。 */
    data class NhentaiDirect(val presetUrl: String = "") : Route

    /** e-hentai / exhentai 页面直链下载：gallery HTML → 每页 #img → staging → gallery。 */
    data object EhentaiDirect : Route

    /** Pixiv 单作品：下载或检查更新（presetUrl 来自采集页当前作品地址）。 */
    data class PixivDirect(val presetUrl: String = "") : Route

    /** 所有来源共用的下载队列页面。 */
    data object DownloadQueue : Route

    /** 作者中心：关注名单与作者入口。 */
    data object Authors : Route

    /** 单个 Danbooru 作者页：资料、账号和作品列表。 */
    data class Author(val artistId: Long) : Route

    /** 选中 Pixiv 作品重新匹配作者。 */
    data class AuthorMatch(val workId: String) : Route

    /**
     * 导入首页：先选「本地文件夹登记」还是「Danbooru 链接导入」。
     *
     * 两条流程差别太大（一个选目录 + 贴链接，一个贴链接 + 拉整棵树），
     * 合成一个界面只会让所有字段可选、所有分支都要判空；但作为**底部导航
     * 的一个入口**，它们应该是同一件事——所以中间加这一层，只做分流。
     */
    data object ImportHome : Route

    /** 收藏查询列表（favorites/<uuid>/meta.json + note.md）。 */
    data object Favorites : Route

    /**
     * 收藏编辑；`id == null` 表示新建。
     *
     * @param presetQuery 从标签筛选或 Danbooru 搜索链接预填的查询；仅新建时使用。
     */
    data class FavoriteEdit(
        val id: String? = null,
        val presetQuery: String = "",
    ) : Route

    /**
     * Danbooru 导入：贴链接 → 拉整棵关系树 → 下载。
     *
     * @param presetUrl 预填的链接。从悬浮窗进来时会带上剪贴板里的 URL，
     *   用户不用再粘一次。
     * @param scope 拉多少。采集页的「导入」菜单会把它先选好再跳过来。
     * @param autoStart 到了就**直接开始**，不再等用户点「查找」。
     *   从采集页菜单进来时为 true —— 那边的选择已经替代了这一屏的表单。
     */
    data class DanbooruImport(
        val presetUrl: String = "",
        val scope: TreeScope = TreeScope.Single,
        val autoStart: Boolean = false,
    ) : Route

    /** 存储管理：库根、整理、恢复。 */
    data object Storage : Route

    /**
     * 采集入口：在应用内浏览第三方站点，把内容收进库。
     *
     * ## 为什么要有它
     *
     * Share sheet 只能拿到 URL，拿不到页面上下文；而用户真实流程是
     * 「逛着看到想要的，直接收」。这是 ADR-AND-019 补记里那个**唯一**的
     * WebView 例外，见 `docs/decisions.md`。
     *
     * @param presetUrl 预填的网址（从分享/悬浮窗进来）。空串表示让用户自己输。
     */
    data class Collect(val presetUrl: String = "") : Route

    /** 编码成字符串，供 `rememberSaveable` 存。 */
    fun encode(): String = when (this) {
        is Library ->
            if (sourceFilters.isEmpty()) {
                // 旧编码格式保持兼容（没选来源时不改变已有 saved state 的形态）。
                "library:${tagFilters.joinToString(TAG_SEPARATOR)}"
            } else {
                // 新格式：library!<sources>\u0002<tags>；分支内各自用 \u0001 分隔。
                "library!" +
                    sourceFilters.joinToString(TAG_SEPARATOR) +
                    LIBRARY_SOURCE_SEPARATOR +
                    tagFilters.joinToString(TAG_SEPARATOR)
            }
        Pools -> "pools"
        Assets -> "assets"
        is PoolDetail -> "pool-detail:$poolId"
        is PoolViewer -> "pool-viewer:$poolId:$index"
        is Detail -> "detail:$workId"
        is Series -> "series:$rootWorkId"
        is Viewer -> "viewer:$workId:$page"
        Import -> "import"
        LocalImport -> "local-import"
        is NhentaiDirect ->
            if (presetUrl.isBlank()) "nhentai-download" else "nhentai-download:$presetUrl"
        EhentaiDirect -> "ehentai-download"
        is PixivDirect ->
            if (presetUrl.isBlank()) "pixiv-download" else "pixiv-download:$presetUrl"
        DownloadQueue -> "download-queue"
        Authors -> "authors"
        is Author -> "author:$artistId"
        is AuthorMatch -> "author-match:$workId"
        ImportHome -> "import-home"
        Favorites -> "favorites"
        is FavoriteEdit -> when {
            id != null -> "favorite-edit:$id"
            presetQuery.isNotBlank() ->
                "favorite-new:" + URLEncoder.encode(presetQuery.trim(), "UTF-8")
            else -> "favorite-edit"
        }
        is DanbooruImport ->
            // 默认值（单张 + 不自动开始）保持旧格式，别让老编码失效。
            if (scope == TreeScope.Single && !autoStart) {
                "danbooru-import:$presetUrl"
            } else {
                "danbooru-import!" +
                    (if (scope == TreeScope.WholeTree) "whole" else "single") +
                    ":" + (if (autoStart) "1" else "0") +
                    ":$presetUrl"
            }
        Storage -> "storage"
        is Collect -> "collect:$presetUrl"
    }

    companion object {
        /**
         * 多标签之间的分隔符。
         *
         * 用 `\u0001` 而不是逗号 —— 标签名里可能出现逗号
         * （比如从 nhentai 来的 `:}`、`don't_say_"lazy"`），
         * 用可打印字符做分隔符会有歧义。
         */
        internal const val TAG_SEPARATOR = "\u0001"

        /** `library!` 新格式里 sources 与 tags 两个列表的分隔符。 */
        internal const val LIBRARY_SOURCE_SEPARATOR = "\u0002"

        /** 从字符串还原。无法识别时返回 null，调用方决定回退到哪。 */
        fun decode(text: String): Route? = when {
            text == "pools" -> Pools
            text == "assets" -> Assets
            text.startsWith("pool-detail:") ->
                text.removePrefix("pool-detail:")
                    .takeIf { it.isNotBlank() }
                    ?.let(::PoolDetail)
            text.startsWith("pool-viewer:") -> {
                val rest = text.removePrefix("pool-viewer:")
                val sep = rest.lastIndexOf(':')
                if (sep <= 0) {
                    null
                } else {
                    rest.substring(0, sep)
                        .takeIf { it.isNotBlank() }
                        ?.let { poolId ->
                            rest.substring(sep + 1).toIntOrNull()
                                ?.takeIf { it >= 0 }
                                ?.let { PoolViewer(poolId, it) }
                        }
                }
            }
            text == "import" -> Import
            text == "local-import" -> LocalImport
            text == "nhentai-download" -> NhentaiDirect()
            text.startsWith("nhentai-download:") ->
                NhentaiDirect(text.removePrefix("nhentai-download:"))
            text == "ehentai-download" -> EhentaiDirect
            text == "pixiv-download" -> PixivDirect()
            text.startsWith("pixiv-download:") ->
                PixivDirect(text.removePrefix("pixiv-download:"))
            text == "download-queue" -> DownloadQueue
            text == "authors" -> Authors
            text.startsWith("author:") ->
                text.removePrefix("author:").toLongOrNull()?.let(::Author)
            text.startsWith("author-match:") ->
                AuthorMatch(text.removePrefix("author-match:"))
            text == "import-home" -> ImportHome
            text == "favorites" -> Favorites
            text == "favorite-edit" -> FavoriteEdit(null)
            text.startsWith("favorite-new:") -> runCatching {
                URLDecoder.decode(text.removePrefix("favorite-new:"), "UTF-8")
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                FavoriteEdit(id = null, presetQuery = it)
            }
            text.startsWith("favorite-edit:") -> FavoriteEdit(
                text.removePrefix("favorite-edit:").takeIf { it.isNotBlank() },
            )
            // 新格式：danbooru-import!{scope}:{autoStart}:{url}
            //   用 `!` 而不是再塞一个冒号，是为了和旧格式一眼分开。
            //   URL 里本来就有冒号，所以只按前两个冒号切。
            text.startsWith("danbooru-import!") -> {
                val rest = text.removePrefix("danbooru-import!")
                val scopeEnd = rest.indexOf(':')
                val autoEnd = if (scopeEnd < 0) -1 else rest.indexOf(':', scopeEnd + 1)
                if (scopeEnd <= 0 || autoEnd <= 0) {
                    null
                } else {
                    DanbooruImport(
                        presetUrl = rest.substring(autoEnd + 1),
                        scope = if (rest.substring(0, scopeEnd) == "whole") {
                            TreeScope.WholeTree
                        } else {
                            TreeScope.Single
                        },
                        autoStart = rest.substring(scopeEnd + 1, autoEnd) == "1",
                    )
                }
            }
            // 格式：danbooru-import:{url}。url 可能为空（从库列表进入）。
            // 只取第一个冒号之后的所有内容，因为 URL 里本来就有 `https:`。
            text.startsWith("danbooru-import:") ->
                DanbooruImport(text.removePrefix("danbooru-import:"))
            text == "danbooru-import" -> DanbooruImport()
            text == "storage" -> Storage
            // 与 danbooru-import 同理：URL 里带冒号，只截掉前缀。
            text.startsWith("collect:") ->
                Collect(text.removePrefix("collect:"))
            text == "collect" -> Collect()
            text.startsWith("library!") -> {
                val rest = text.removePrefix("library!")
                val sep = rest.indexOf(LIBRARY_SOURCE_SEPARATOR)
                if (sep < 0) {
                    null
                } else {
                    Library(
                        tagFilters = rest.substring(sep + 1)
                            .split(TAG_SEPARATOR)
                            .filter { it.isNotBlank() },
                        sourceFilters = rest.substring(0, sep)
                            .split(TAG_SEPARATOR)
                            .filter { it.isNotBlank() },
                    )
                }
            }
            text.startsWith("library:") -> Library(
                text.removePrefix("library:")
                    .split(TAG_SEPARATOR)
                    .filter { it.isNotBlank() },
            )
            text.startsWith("detail:") -> text.removePrefix("detail:")
                .takeIf { it.isNotBlank() }
                ?.let(::Detail)
            text.startsWith("series:") -> text.removePrefix("series:")
                .takeIf { it.isNotBlank() }
                ?.let(::Series)
            text.startsWith("viewer:") -> {
                // 格式：viewer:{workId}:{page}
                // workId 是 UUID 字符串（不含冒号），所以 split 是安全的。
                val rest = text.removePrefix("viewer:")
                val sep = rest.lastIndexOf(':')
                if (sep <= 0) null else {
                    val workId = rest.substring(0, sep)
                    rest.substring(sep + 1).toIntOrNull()
                        ?.let { Viewer(workId, it) }
                }
            }
            else -> null
        }
    }
}

/**
 * 路由栈。
 *
 * ## 为什么需要栈而不是单个路由
 *
 * 从详情页点标签跳到「筛选后的库列表」是**入栈**行为：用户期望返回能回到
 * 刚才那本漫画，而不是退出应用。单路由表达不了这个。
 *
 * ## 序列化
 *
 * 整个栈编成一个字符串，用换行分隔。`rememberSaveable` 存一个 String
 * 比存 `List<Parcelable>` 简单得多。
 */
data class RouteStack(val entries: List<Route>) {

    init {
        require(entries.isNotEmpty()) { "route stack must not be empty" }
    }

    val current: Route get() = entries.last()

    /** 当前是否还能返回。只有一屏时，返回该退出应用。 */
    val canGoBack: Boolean get() = entries.size > 1

    /** 入栈。 */
    fun push(route: Route): RouteStack = RouteStack(entries + route)

    /**
     * 出栈。
     *
     * 返回 `null` 表示已经在栈底 —— 调用方应该让系统处理（退出应用）。
     */
    fun pop(): RouteStack? =
        if (entries.size <= 1) null else RouteStack(entries.dropLast(1))

    /**
     * 替换栈顶。
     *
     * 用于「在库里换筛选」这种横向移动 —— 不该在栈里多留一层，
     * 否则用户要连按两次返回。
     */
    fun replaceTop(route: Route): RouteStack = RouteStack(entries.dropLast(1) + route)

    /** 回到栈底。用于导入完成后清掉中间状态。 */
    fun resetToRoot(): RouteStack = RouteStack(listOf(entries.first()))

    fun encode(): String = entries.joinToString(SEPARATOR) { it.encode() }

    companion object {
        private const val SEPARATOR = "\n"

        val ROOT = RouteStack(listOf(Route.Library()))

        /** 从字符串还原。无法解析的条目丢弃；全空则回退到 [ROOT]。 */
        fun decode(text: String): RouteStack {
            if (text.isBlank()) return ROOT

            val decoded = text.split(SEPARATOR).mapNotNull(Route::decode)
            return if (decoded.isEmpty()) ROOT else RouteStack(decoded)
        }
    }
}
