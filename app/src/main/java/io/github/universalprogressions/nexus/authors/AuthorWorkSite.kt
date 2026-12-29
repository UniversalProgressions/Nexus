package io.github.universalprogressions.nexus.authors

/**
 * 作者页的作品来源分类：Danbooru 作品与本地 Pixiv 补充分开标记。
 * 一个 Work 同时有 Danbooru 和 Pixiv 来源时优先显示为 Danbooru（主来源优先）。
 */
internal fun authorWorkSite(sourceSites: Collection<String>): AuthorWorkSite = when {
    "danbooru" in sourceSites -> AuthorWorkSite.Danbooru
    "pixiv" in sourceSites -> AuthorWorkSite.Pixiv
    else -> AuthorWorkSite.Other
}
