package io.github.universalprogressions.nexus.ehentai

/** e-hentai gallery HTML 解析（结构按 2026-12 线上页面观察）。 */
object EhentaiHtml {
    data class Snapshot(
        val title: String,
        val titleJapanese: String?,
        val pageCount: Int,
        val pages: List<EhentaiPage>,
        val tags: List<EhentaiTag>,
        val fileSize: String?,
        val category: String?,
        val uploader: String?,
    )

    private val titlePattern = Regex(
        """<h1[^>]*id=["']gn["'][^>]*>(.*?)</h1>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val titleJapanesePattern = Regex(
        """<h1[^>]*id=["']gj["'][^>]*>(.*?)</h1>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val tagListPattern = Regex(
        """id=["']taglist["'][^>]*>(.*?)</table>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val rowPattern = Regex("""<tr[^>]*>(.*?)</tr>""", RegexOption.DOT_MATCHES_ALL)
    private val tdPattern = Regex("""<td[^>]*>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
    private val tcClassPattern = Regex("""class=["'][^"']*\btc\b[^"']*["']""")
    private val anchorPattern = Regex("""<a\b[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val tagPattern = Regex("""<[^>]+>""")
    private val entityPattern = Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z]+);""")
    private val pageLinkPattern = Regex(
        """https?://(?:e-hentai|exhentai)\.org/s/([A-Za-z0-9]+)/(\d+)-(\d+)""",
    )
    private val lengthPattern = Regex(
        """Length:\s*</td>\s*<td[^>]*class=["']gdt2["'][^>]*>\s*([\d,]+)\s+pages?""",
        RegexOption.IGNORE_CASE,
    )
    private val showingPattern = Regex("""Showing\s+[\d,]+\s*-\s*[\d,]+\s+of\s+([\d,]+)\s+images""")
    private val fileSizePattern = Regex(
        """File Size:\s*</td>\s*<td[^>]*class=["']gdt2["'][^>]*>(.*?)</td>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val categoryPattern = Regex(
        """id=["']gdc["'][^>]*>.*?<div[^>]*class=["'][^"']*\bcs\b[^"']*["'][^>]*>(.*?)</div>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val uploaderPattern = Regex(
        """id=["']gdn["'][^>]*>.*?<a[^>]*>(.*?)</a>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val imgTagPattern = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val anchorTagPattern = Regex("""<a\b[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val idAttrPattern = Regex("""\bid\s*=\s*["']img["']""", RegexOption.IGNORE_CASE)
    private val hrefAttrPattern = Regex("""\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val widthStylePattern = Regex("""\bwidth\s*:\s*(\d+)px""", RegexOption.IGNORE_CASE)
    private val heightStylePattern = Regex("""\bheight\s*:\s*(\d+)px""", RegexOption.IGNORE_CASE)

    fun parse(html: String, ref: EhentaiRef): Snapshot {
        val title = text(titlePattern.find(html)?.groupValues?.get(1).orEmpty())
        if (title.isBlank()) {
            throw EhentaiException.BadResponse("missing gallery title (login required or page changed)")
        }
        val titleJapanese = text(titleJapanesePattern.find(html)?.groupValues?.get(1).orEmpty())
            .takeIf { it.isNotBlank() }
        val tags = parseTags(tagListPattern.find(html)?.groupValues?.get(1).orEmpty())
        val pages = pageLinkPattern.findAll(html).mapNotNull { match ->
            val gid = match.groupValues[2].toLongOrNull()
            val index = match.groupValues[3].toIntOrNull()
            if (gid != ref.gid || index == null) null
            else EhentaiPage(index = index, pageToken = match.groupValues[1], url = match.value)
        }.distinctBy { it.index }.sortedBy { it.index }.toList()
        val fromLength = lengthPattern.find(html)?.groupValues?.get(1)
            ?.replace(",", "")?.toIntOrNull()
        val fromShowing = showingPattern.find(html)?.groupValues?.get(1)
            ?.replace(",", "")?.toIntOrNull()
        val total = fromLength ?: fromShowing ?: pages.size
        return Snapshot(
            title = title,
            titleJapanese = titleJapanese,
            pageCount = total,
            pages = pages,
            tags = tags,
            fileSize = text(fileSizePattern.find(html)?.groupValues?.get(1).orEmpty())
                .takeIf { it.isNotBlank() },
            category = text(categoryPattern.find(html)?.groupValues?.get(1).orEmpty())
                .takeIf { it.isNotBlank() },
            uploader = text(uploaderPattern.find(html)?.groupValues?.get(1).orEmpty())
                .takeIf { it.isNotBlank() },
        )
    }


    /** 解析 `/s/<pageToken>/<gid>-<index>` 单页。 */
    fun parsePage(html: String, page: EhentaiPage): EhentaiPageImage {
        val imgTag = imgTagPattern.findAll(html)
            .map { it.value }
            .firstOrNull { idAttrPattern.containsMatchIn(it) }
            ?: throw EhentaiException.BadResponse("missing page image (page ${page.index})")
        val src = attrValue(imgTag, "src")
            ?.let { decodeEntities(it) }
            ?.takeIf { it.isNotBlank() }
            ?: throw EhentaiException.BadResponse("missing page image src (page ${page.index})")
        val style = attrValue(imgTag, "style").orEmpty()
        val originalUrl = anchorTagPattern.findAll(html).firstNotNullOfOrNull { anchor ->
            val text = text(anchor.groupValues[1])
            if (!text.startsWith("Download original", ignoreCase = true)) null
            else hrefAttrPattern.find(anchor.value)?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }
                ?.let(::decodeEntities)
        }
        return EhentaiPageImage(
            pageIndex = page.index,
            url = src,
            originalUrl = originalUrl,
            width = widthStylePattern.find(style)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            height = heightStylePattern.find(style)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
        )
    }

    private fun attrValue(tag: String, name: String): String? {
        val attr = Regex("""\b${Regex.escape(name)}\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
            .find(tag) ?: return null
        return attr.groupValues[1].ifBlank { attr.groupValues[2] }
    }

    private fun parseTags(block: String): List<EhentaiTag> {
        if (block.isBlank()) return emptyList()
        val result = mutableListOf<EhentaiTag>()
        for (row in rowPattern.findAll(block)) {
            val rowHtml = row.groupValues[1]
            val cells = tdPattern.findAll(rowHtml).toList()
            val nsCell = cells.firstOrNull { tcClassPattern.containsMatchIn(it.value) }
                ?: continue
            val namespace = text(nsCell.groupValues[1]).removeSuffix(":").trim()
            if (namespace.isEmpty()) continue
            val after = rowHtml.substringAfter("</td>", "")
            for (anchor in anchorPattern.findAll(after)) {
                val name = text(anchor.groupValues[1])
                if (name.isNotBlank()) result += EhentaiTag(namespace = namespace, name = name)
            }
        }
        return result.distinct()
    }

    private fun text(fragment: String): String {
        val withoutTags = tagPattern.replace(fragment, " ")
        return decodeEntities(withoutTags).replace(Regex("\\s+"), " ").trim()
    }

    private fun decodeEntities(input: String): String = entityPattern.replace(input) { match ->
        val body = match.groupValues[1]
        val code = when {
            body.startsWith("#x", ignoreCase = true) -> body.substring(2).toIntOrNull(16)
            body.startsWith("#") -> body.substring(1).toIntOrNull()
            else -> null
        }
        if (code != null) {
            runCatching { String(Character.toChars(code)) }.getOrDefault(match.value)
        } else {
            when (body.lowercase()) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                else -> match.value
            }
        }
    }
}
