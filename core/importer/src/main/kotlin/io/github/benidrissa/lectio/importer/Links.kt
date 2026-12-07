package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.ImportError
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLDecoder

/** What a typed or shared link turned out to be. */
internal sealed interface LinkInput {
    /** A DOI such as `10.1000/xyz123`, without any prefix. */
    data class Doi(val doi: String) : LinkInput

    /** A web address, always absolute. */
    data class Web(val url: String) : LinkInput
}

/** Reads what the person typed in the "import from a link" box: a DOI in any of its usual forms, or a web address. */
internal object LinkParser {
    private val explicitScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
    private val bareDoi = Regex("^10\\.\\d{4,9}/\\S+$")
    private val doiPrefix = Regex("^doi\\s*[:=]?\\s*", RegexOption.IGNORE_CASE)
    private val doiHostPath = Regex("^(?:www\\.)?(?:dx\\.)?doi\\.org/(10\\.\\S+)$", RegexOption.IGNORE_CASE)
    private val doiHosts = setOf("doi.org", "www.doi.org", "dx.doi.org", "www.dx.doi.org")
    private val arxivHosts = setOf("arxiv.org", "www.arxiv.org")

    /** Throws [ImportFailure] when the text is not a link at all. */
    fun parse(raw: String, upgradeHttp: Boolean, messages: Messages): LinkInput {
        val text = raw.trim().trim('<', '>', '"', '\'', '«', '»', '“', '”').trim()
        if (text.isEmpty()) throw ImportFailure(ImportError.NOT_FOUND, messages.invalidLink())

        doiFromText(text)?.let { return LinkInput.Doi(it) }
        if (text.any { it.isWhitespace() }) throw ImportFailure(ImportError.NOT_FOUND, messages.invalidLink())

        val withScheme =
            when {
                explicitScheme.containsMatchIn(text) -> {
                    val scheme = text.substringBefore("://").lowercase()
                    if (scheme != "http" && scheme != "https") throw ImportFailure(ImportError.UNSUPPORTED_FORMAT, messages.unsupportedLink())
                    text
                }
                text.startsWith("//") -> "https:$text"
                else -> "https://$text"
            }
        val url = withScheme.toHttpUrlOrNull() ?: throw ImportFailure(ImportError.NOT_FOUND, messages.invalidLink())
        val host = url.host
        if (!host.contains('.') && host != "localhost" && !host.contains(':')) throw ImportFailure(ImportError.NOT_FOUND, messages.invalidLink())

        if (host.lowercase() in doiHosts) {
            val path = url.pathSegments.joinToString("/")
            if (path.startsWith("10.")) return LinkInput.Doi(cleanDoi(path))
        }
        // The abstract page of an arXiv paper is not what a reader wants: take the PDF.
        if (host.lowercase() in arxivHosts && url.pathSegments.firstOrNull() == "abs" && url.pathSegments.size >= 2) {
            val id = url.pathSegments.drop(1).joinToString("/")
            return LinkInput.Web(url.newBuilder().encodedPath("/pdf/$id").query(null).fragment(null).build().let { upgrade(it, upgradeHttp) })
        }
        return LinkInput.Web(upgrade(url, upgradeHttp))
    }

    /** The trimmed text when it is nothing but one link or one DOI (what a share from a browser looks like), else null. */
    fun singleLink(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (doiFromText(trimmed) != null) return trimmed
        if (trimmed.any { it.isWhitespace() }) return null
        if (Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(trimmed)) return trimmed
        return null
    }

    /** The DOI written in [text] (`10.…`, `doi:10.…`, `doi.org/10.…`), or null. */
    fun doiFromText(text: String): String? {
        val withoutPrefix = text.trim().replaceFirst(doiPrefix, "").trim()
        if (bareDoi.matches(withoutPrefix)) return cleanDoi(withoutPrefix)
        val bare = Regex("^https?://", RegexOption.IGNORE_CASE).replaceFirst(text.trim(), "")
        doiHostPath.matchEntire(bare)?.let { match ->
            val tail = match.groupValues[1].substringBefore('#')
            return cleanDoi(tail)
        }
        return null
    }

    /** Drops what a sentence leaves around a DOI: trailing punctuation, an unbalanced bracket, percent-encoding. */
    fun cleanDoi(raw: String): String {
        var doi = raw.trim()
        if ('%' in doi) {
            doi = try {
                URLDecoder.decode(doi.replace("+", "%2B"), "UTF-8")
            } catch (e: IllegalArgumentException) {
                doi
            }
        }
        while (doi.isNotEmpty()) {
            val last = doi.last()
            val drop =
                last in ".,;:!?\"'" ||
                    (last == ')' && doi.count { it == ')' } > doi.count { it == '(' }) ||
                    (last == ']' && doi.count { it == ']' } > doi.count { it == '[' })
            if (!drop) break
            doi = doi.dropLast(1)
        }
        return doi
    }

    /** The arXiv identifier of a DOI such as `10.48550/arXiv.1706.03762`, or null. */
    fun arxivId(doi: String): String? {
        val match = Regex("^10\\.48550/arxiv\\.(.+)$", RegexOption.IGNORE_CASE).matchEntire(doi.trim()) ?: return null
        return match.groupValues[1].takeIf { it.isNotBlank() }
    }

    private fun upgrade(url: HttpUrl, upgradeHttp: Boolean): String =
        if (upgradeHttp && url.scheme == "http") url.newBuilder().scheme("https").build().toString() else url.toString()
}

/** Tells Google Drive's document provider from the others, to record where a picked file came from. */
internal object DriveAuthority {
    fun matches(authority: String?): Boolean {
        val host = authority?.substringAfterLast('@')?.substringBefore(':')?.lowercase() ?: return false
        return host == "com.google.android.apps.docs" || host.startsWith("com.google.android.apps.docs.")
    }
}
