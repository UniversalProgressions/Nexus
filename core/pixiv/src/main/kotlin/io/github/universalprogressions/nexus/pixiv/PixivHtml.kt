package io.github.universalprogressions.nexus.pixiv

/** 从 Pixiv 描述 HTML 派生展示用纯文本；原文 HTML 仍单独保留。 */
object PixivHtml {

    private val lineBreak = Regex("""(?i)<br\s*/?>|</p\s*>""")
    private val tag = Regex("""<[^>]+>""")
    private val decimalEntity = Regex("""&#(\d+);""")
    private val hexEntity = Regex("""&#x([0-9a-fA-F]+);""")

    fun toPlainText(html: String): String {
        var text = html
            .replace(lineBreak, "\n")
            .replace(tag, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
        text = decimalEntity.replace(text) { match ->
            match.groupValues[1].toIntOrNull()?.let(::codePoint) ?: match.value
        }
        text = hexEntity.replace(text) { match ->
            match.groupValues[1].toIntOrNull(16)?.let(::codePoint) ?: match.value
        }
        return text.trim()
    }

    private fun codePoint(value: Int): String =
        if (value in 0..0x10FFFF && value !in 0xD800..0xDFFF) {
            String(Character.toChars(value))
        } else {
            ""
        }
}
