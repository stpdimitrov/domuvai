package zues.app.law

import java.nio.charset.Charset

/** Reads a page listing bills in progress: its entries, and those that name one of the configured keywords. */
object Bills {
    // the end of a list item, row, cell, paragraph, heading or link ends an entry; other markup is inside one
    private val BREAK = Regex("""<(?:br|/(?:li|tr|td|p|div|a|h[1-6]))\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val HIDDEN = Regex("""<(script|style)\b.*?</\1\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val MARKUP = Regex("""<[^>]*>""")
    private val SPACE = Regex("""[\s\u00A0]+""")
    private val NUMERIC = Regex("""&#(x[0-9a-fA-F]{1,6}|\d{1,7});""")
    private val CHARSET = Regex("""charset=["']?([\w.:-]+)""", RegexOption.IGNORE_CASE)

    // Rule: PM-LAW-010
    fun matching(page: ByteArray, mediaType: String?, keywords: List<String>): List<String> {
        val charset = mediaType?.let { CHARSET.find(it) }?.let { runCatching { Charset.forName(it.groupValues[1]) }.getOrNull() } ?: Charsets.UTF_8
        val wanted = keywords.map { plain(it) }
        return page.toString(charset).replace(HIDDEN, " ").replace(SPACE, " ").replace(BREAK, "\n").replace(MARKUP, " ")
            .lineSequence().map { unescape(it).replace(SPACE, " ").trim() }
            .filter { entry -> wanted.any { entry.contains(it, ignoreCase = true) } }
            .distinctBy { it.lowercase() }.toList()
    }

    private fun plain(keyword: String): String = keyword.replace(SPACE, " ").trim()

    private fun unescape(text: String): String = text
        .replace(NUMERIC) { m ->
            val code = m.groupValues[1].let { if (it.startsWith("x")) it.drop(1).toInt(16) else it.toInt() }
            if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
        }
        .replace("&nbsp;", " ").replace("&quot;", "\"").replace("&amp;", "&")
}
