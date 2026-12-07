package io.github.benidrissa.lectio.importer

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.parser.Parser

/**
 * The `<meta>` tags of a web page, read with regular expressions: the scholarly ones (`citation_pdf_url`, `citation_title`...) and the
 * descriptions that publishers use for the abstract. Only the first part of the page is looked at.
 */
internal class MetaTags private constructor(private val entries: List<Pair<String, String>>) {
    fun first(vararg names: String): String? {
        for (name in names) {
            entries.firstOrNull { it.first == name && it.second.isNotBlank() }?.let { return it.second }
        }
        return null
    }

    fun all(name: String): List<String> = entries.filter { it.first == name && it.second.isNotBlank() }.map { it.second }

    /** The address a meta refresh sends the browser to (`<meta http-equiv="refresh" content="2; url=...">`), resolved against [base]. */
    fun refreshTarget(base: String?): String? {
        val content = first("refresh") ?: return null
        val target = Regex("url\\s*=\\s*['\"]?([^'\"\\s]+)", RegexOption.IGNORE_CASE).find(content)?.groupValues?.get(1) ?: return null
        return resolve(base, target)
    }

    companion object {
        private val metaTag = Regex("<meta\\b(?:[^>\"']|\"[^\"]*\"|'[^']*')*>", RegexOption.IGNORE_CASE)
        private val attribute = Regex("([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))")
        private const val SCAN_LIMIT = 600_000

        fun parse(html: String): MetaTags {
            val found = ArrayList<Pair<String, String>>()
            for (tag in metaTag.findAll(html.take(SCAN_LIMIT))) {
                var key: String? = null
                var content: String? = null
                for (attr in attribute.findAll(tag.value)) {
                    val name = attr.groupValues[1].lowercase()
                    val value = attr.groupValues[2].ifEmpty { attr.groupValues[3].ifEmpty { attr.groupValues[4] } }
                    when (name) {
                        "name", "property", "http-equiv" -> if (key == null) key = value.trim().lowercase()
                        "content" -> content = value
                    }
                }
                if (key != null && content != null) found.add(key to Parser.unescapeEntities(content, false).trim())
            }
            return MetaTags(found)
        }

        /** [link] resolved against [base] when it is relative; null when the result is not an http(s) address. */
        fun resolve(base: String?, link: String): String? {
            val trimmed = link.trim()
            if (trimmed.isEmpty()) return null
            val absolute = trimmed.toHttpUrlOrNull() ?: base?.toHttpUrlOrNull()?.resolve(trimmed)
            return absolute?.toString()
        }
    }
}
