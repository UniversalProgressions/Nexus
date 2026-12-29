package io.github.universalprogressions.nexus.collect

/**
 * 采集视图认识的站点。
 *
 * ## 它是「站点导航」，不是「书签」
 *
 * 列表是**常量**：没有收藏、没有编辑、没有同步，所以不落任何存储 ——
 * 也就没有数据丢失和迁移问题。想加站点就改这里，改完自动出现在主页和浮层里。
 *
 * 一旦开始「收藏当前页」，那它就变成书签系统了，需要存储、编辑和同步策略。
 * 那是另一个决定，不在当前范围内。
 *
 * ## 和 [io.github.universalprogressions.nexus.importer.LinkAnalyzer] 的分工
 *
 * - 这里只回答「从哪儿进」；
 * - `LinkAnalyzer` 回答「当前这一页能不能导入」。
 *
 * 两者用 [CollectSite.id] 对齐，`CollectSitesTest` 钉住不许各说各话。
 */
data class CollectSite(
    /** 与 `LinkAnalysis.site` 的取值一致。 */
    val id: String,
    val title: String,
    val host: String,
    val homeUrl: String,
    /**
     * 打开首页后能不能一键导入。
     *
     * `false` 的站点在卡片上标「仅浏览」—— 点进去只是浏览，
     * **不给假的可导入承诺**（同 `LinkAnalyzer` 的立场）。
     */
    val importable: Boolean,
)

object CollectSites {

    val all: List<CollectSite> = listOf(
        CollectSite(
            id = "danbooru",
            title = "Danbooru",
            host = "danbooru.donmai.us",
            homeUrl = "https://danbooru.donmai.us",
            importable = true,
        ),
        // nhentai 现在支持 gallery 直接下载（第 3 步），也可本地文件夹 + 元数据导入。
        CollectSite(
            id = "nhentai",
            title = "nhentai",
            host = "nhentai.net",
            homeUrl = "https://nhentai.net",
            importable = true,
        ),
        // 只支持单个 artwork；作品列表/收藏/搜索/小说仍只浏览，最终由 LinkAnalyzer 判定。
        CollectSite(
            id = "pixiv",
            title = "Pixiv",
            host = "www.pixiv.net",
            homeUrl = "https://www.pixiv.net",
            importable = true,
        ),
    )
}
