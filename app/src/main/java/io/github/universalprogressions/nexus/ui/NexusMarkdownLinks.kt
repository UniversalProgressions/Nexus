package io.github.universalprogressions.nexus.ui

import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Markdown 链接的解析结果。 */
sealed interface NexusMarkdownLink {
    /** `nexus://collect/danbooru?tags=...`：打开 Danbooru 标签搜索的采集页。 */
    data class CollectSearch(val tags: String, val url: String) : NexusMarkdownLink

    /** 普通 http/https 链接：交给系统浏览器。 */
    data class External(val url: String) : NexusMarkdownLink

    /** 不在白名单里或格式错误：不执行。 */
    data class Blocked(val reason: String) : NexusMarkdownLink
}

/**
 * 解析 Markdown 里的链接。
 *
 * 白名单：
 * - 内部只接受 `nexus://collect/danbooru?tags=...`，tags 是 URL 编码后的完整 Danbooru 查询；
 * - 外部只接受 http/https，交给系统；
 * - javascript: / file: / intent: / mailto: 等其它 scheme，以及未知 nexus 路径全部拒绝。
 */
fun resolveNexusMarkdownLink(raw: String): NexusMarkdownLink {
    val text = raw.trim()
    if (text.isEmpty()) return NexusMarkdownLink.Blocked("链接为空")
    val uri = try {
        URI(text)
    } catch (_: Exception) {
        return NexusMarkdownLink.Blocked("链接格式不正确")
    }
    val scheme = uri.scheme?.lowercase()
    if (scheme == "http" || scheme == "https") {
        if (uri.host.isNullOrBlank()) {
            return NexusMarkdownLink.Blocked("外部链接缺少主机名")
        }
        return NexusMarkdownLink.External(text)
    }
    if (scheme != "nexus") {
        return NexusMarkdownLink.Blocked("不支持的链接协议：${uri.scheme ?: "无"}")
    }
    if (uri.host?.lowercase() != "collect" || uri.rawAuthority?.lowercase() != "collect") {
        return NexusMarkdownLink.Blocked("不支持的 Nexus 链接")
    }
    if (uri.path != "/danbooru") {
        return NexusMarkdownLink.Blocked("不支持的 Nexus 采集链接")
    }
    val tags = try {
        uri.rawQuery
            ?.split('&')
            ?.mapNotNull { part ->
                val equal = part.indexOf('=')
                if (equal <= 0) return@mapNotNull null
                val key = URLDecoder.decode(part.substring(0, equal), "UTF-8")
                if (key != "tags") return@mapNotNull null
                URLDecoder.decode(part.substring(equal + 1), "UTF-8")
            }
            ?.joinToString(" ")
            ?.trim()
    } catch (_: Exception) {
        return NexusMarkdownLink.Blocked("采集链接的 tags 编码不正确")
    }
    if (tags.isNullOrBlank() || tags.any { it.isISOControl() }) {
        return NexusMarkdownLink.Blocked("采集链接缺少 tags 参数")
    }
    val url = DanbooruClient.DEFAULT_SITE_ROOT.trimEnd('/') +
        "/posts?tags=" + URLEncoder.encode(tags, "UTF-8")
    return NexusMarkdownLink.CollectSearch(tags = tags, url = url)
}

/** 生成规范内部链接；tags 会整体 URL 编码，& / 空格 / 括号等不会被拆成别的参数。 */
fun buildNexusCollectSearchLink(tags: String): String {
    val value = tags.trim()
    require(value.isNotEmpty()) { "tags must not be blank" }
    return "nexus://collect/danbooru?tags=" + URLEncoder.encode(value, "UTF-8")
}
