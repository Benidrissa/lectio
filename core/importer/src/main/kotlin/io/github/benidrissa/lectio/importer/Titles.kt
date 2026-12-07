package io.github.benidrissa.lectio.importer

import java.net.URLDecoder

/** How a document gets its title when its file does not say. */
internal object Titles {
    private val knownExtensions =
        setOf(
            "pdf", "epub", "html", "htm", "xhtml", "txt", "text", "md", "markdown", "rtf", "doc", "docx", "odt", "mobi", "azw", "azw3",
            "kfx", "xml", "php", "asp", "aspx", "jsp", "cfm", "djvu", "fb2",
        )
    private val junkTitle =
        Regex(
            "^(untitled|sans titre|document\\s*\\d*|nouveau document|new document|titre|title|unknown|inconnu|slide\\s*\\d+|powerpoint presentation|microsoft word.*)$",
            RegexOption.IGNORE_CASE,
        )
    private val junkExtension = Regex("\\.(docx?|tex|indd|pdf|qxd|pptx?|xlsx?|odt|dvi|rtf|ps|ai|psd)$", RegexOption.IGNORE_CASE)
    private val whitespace = Regex("\\s+")

    /** A readable title from a file name: no extension, no underscores, a capital letter at the start. Null when nothing is left. */
    fun fromFileName(name: String?): String? {
        var s = name?.trim().orEmpty()
        if (s.isEmpty()) return null
        s = s.substringAfterLast('/').substringAfterLast('\\').substringBefore('?').substringBefore('#')
        if ('%' in s) {
            s = try {
                URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
            } catch (e: IllegalArgumentException) {
                s
            }
        }
        val dot = s.lastIndexOf('.')
        if (dot >= 0 && s.substring(dot + 1).lowercase() in knownExtensions) s = s.substring(0, dot)
        s = s.replace('_', ' ')
        if (' ' !in s && s.count { it == '-' } >= 2) s = s.replace('-', ' ')
        s = s.replace(whitespace, " ").trim()
        if (s.isEmpty()) return null
        if (s == s.lowercase()) s = s.replaceFirstChar { it.titlecase() }
        return s
    }

    /** The title a PDF or another file carries in its metadata, or null when it is empty or only what an authoring tool left behind. */
    fun cleanMetadata(title: String?): String? {
        val s = title?.replace(whitespace, " ")?.trim().orEmpty()
        if (s.length < 3) return null
        if (junkTitle.matches(s) || junkExtension.containsMatchIn(s)) return null
        if (s.startsWith("Microsoft Word", ignoreCase = true) || Regex("^[A-Za-z]:\\\\").containsMatchIn(s)) return null
        return s.take(300)
    }

    /** The first line of a text, cut at about 80 characters on a word, for shared text that comes without a title. */
    fun firstLine(text: String): String? {
        val line = text.lineSequence().map { it.trim().trimStart('#', '>', '*', '-', ' ') }.firstOrNull { it.isNotEmpty() } ?: return null
        if (line.length <= 80) return line
        val cut = line.substring(0, 80)
        return cut.substringBeforeLast(' ', cut).trimEnd(',', ';', ':', '.', ' ') + "…"
    }
}
