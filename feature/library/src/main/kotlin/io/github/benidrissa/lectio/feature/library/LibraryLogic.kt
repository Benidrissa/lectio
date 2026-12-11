package io.github.benidrissa.lectio.feature.library

import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.SourceKind
import java.text.Normalizer
import java.util.Locale

/* Pure rules of the library screen, kept apart from Compose so that they are tested without a screen. */

/** The search field appears from this many documents on (or as soon as a search is typed). */
internal const val SearchThreshold = 6

/** Filtering is only worth showing once there is something to choose between. */
internal const val FilterThreshold = 2

internal data class LibraryFilters(
    val query: String = "",
    val type: DocType? = null,
    val source: SourceKind? = null,
) {
    val activeCount: Int get() = (if (type != null) 1 else 0) + (if (source != null) 1 else 0)
}

private val combiningMarks = Regex("\\p{M}+")
private val nonWord = Regex("[^\\p{L}\\p{N}]+")

/** Lower case without accents, so that "ecole" finds "École". */
internal fun foldForSearch(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(combiningMarks, "").lowercase(Locale.ROOT)

/** When the document was last touched: opened, else added. The library lists the most recent first. */
internal fun DocumentInfo.recency(): Long = maxOf(lastOpenedAt ?: 0L, addedAt)

/** The documents to show: filtered, then most recent first (stable, so equal dates keep the repository order). */
internal fun List<DocumentInfo>.visibleIn(filters: LibraryFilters): List<DocumentInfo> {
    val needle = foldForSearch(filters.query.trim())
    return filter { doc ->
        (filters.type == null || doc.docType == filters.type) &&
            (filters.source == null || doc.source == filters.source) &&
            (needle.isEmpty() || foldForSearch(doc.title).contains(needle) || doc.author?.let { foldForSearch(it).contains(needle) } == true)
    }.sortedByDescending { it.recency() }
}

/** The narrowest column of covers in the grid: three side by side on a phone held upright, more on a wider screen. */
internal const val CoverColumnMinWidthDp = 100

/** The widths, in pixels, a cover is read at. The import stores it about 600 wide; a line of the list shows it far smaller than the grid. */
private val coverWidths = intArrayOf(240, 360, 480, 600)

/** The width to read a cover at so that it is sharp when shown [shownPx] wide, without holding more of it in memory than that. */
internal fun coverDecodeWidth(shownPx: Int): Int = coverWidths.firstOrNull { it >= shownPx } ?: coverWidths.last()

/** The types offered at the top of the library: those that have documents, and the one chosen even if its last document just left. */
internal fun typesToOffer(counts: Map<DocType, Int>, chosen: DocType?): List<DocType> =
    DocType.entries.filter { (counts[it] ?: 0) > 0 || it == chosen }

private val stopWords =
    setOf("le", "la", "les", "l", "un", "une", "des", "du", "de", "d", "et", "à", "au", "aux", "en", "the", "a", "an", "of")

/** The letters of a generated cover: the initials of the first two meaningful words ("La Route sous la pluie" gives "RS"). */
internal fun coverInitials(title: String): String {
    val words = title.split(nonWord).filter { it.isNotEmpty() }
    val meaningful = words.filter { it.lowercase(Locale.ROOT) !in stopWords }.ifEmpty { words }
    return when {
        meaningful.size >= 2 -> meaningful.take(2).joinToString("") { it.first().toString().uppercase(Locale.ROOT) }
        meaningful.size == 1 -> meaningful.first().take(2).uppercase(Locale.ROOT)
        else -> "L"
    }
}

private val doiPattern = Regex("^10\\.\\d{4,9}/\\S+$", RegexOption.IGNORE_CASE)
private val schemePattern = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

/**
 * What the person typed in the link field, ready for the importer: a web address, or a bare DOI. Returns null when it is neither
 * (empty, with spaces, another kind of address). A host name without a scheme gets "https://".
 */
internal fun normalizeLink(raw: String): String? {
    var text = raw.trim().trim('<', '>', '"', '\'', '«', '»', ' ').trim()
    if (text.startsWith("doi:", ignoreCase = true)) text = text.substring(4).trim()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    if (doiPattern.matches(text)) return text
    if (schemePattern.containsMatchIn(text)) {
        val isWeb = text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)
        val afterScheme = text.substringAfter("://")
        return if (isWeb && afterScheme.isNotEmpty() && afterScheme.first() != '/') text else null
    }
    val host = text.substringBefore('/').substringBefore('?').substringBefore('#')
    val looksLikeHost =
        host.contains('.') && !host.startsWith('.') && !host.endsWith('.') && host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == ':' }
    return if (looksLikeHost) "https://$text" else null
}

/** Whether "Réessayer" can change anything: a network or storage problem might pass, a locked or unsupported file will not. */
internal fun isRetryable(error: ImportError, request: ImportRequest): Boolean =
    when (error) {
        ImportError.NETWORK, ImportError.UNKNOWN, ImportError.STORAGE_FULL, ImportError.OCR_FAILED -> true
        // A download cut short can be fetched again; a damaged local file stays damaged.
        ImportError.CORRUPTED -> request is ImportRequest.FromUrl
        ImportError.UNSUPPORTED_FORMAT,
        ImportError.DRM_PROTECTED,
        ImportError.PASSWORD_PROTECTED,
        ImportError.EMPTY_DOCUMENT,
        ImportError.TOO_LARGE,
        ImportError.NOT_FOUND,
        ImportError.NO_OPEN_ACCESS,
        -> false
    }

/** A file chosen in Google Drive's own provider is recorded as coming from Drive. */
internal fun sourceOfPickedUri(authority: String?): SourceKind =
    if (authority != null && authority.startsWith("com.google.android.apps.docs")) SourceKind.DRIVE else SourceKind.FILE

/**
 * What a search for covers answered, as a list of plain texts that the system can keep while the phone is turned: the kind of
 * answer, then, for covers found, whether it was by ISBN and four texts a cover (number, title, author, year; empty for none).
 * Null for no answer yet.
 */
internal fun encodeCoverSearch(search: CoverSearch?): ArrayList<String>? =
    when (search) {
        null -> null
        CoverSearch.NoneFound -> arrayListOf("none")
        CoverSearch.Unreachable -> arrayListOf("unreachable")
        is CoverSearch.Found ->
            ArrayList<String>(2 + 4 * search.candidates.size).apply {
                add("found")
                add(search.byIsbn.toString())
                for (candidate in search.candidates) {
                    add(candidate.id)
                    add(candidate.title)
                    add(candidate.author.orEmpty())
                    add(candidate.year?.toString().orEmpty())
                }
            }
    }

/** The reverse of [encodeCoverSearch]. A list that is not one of its own is no answer: the catalogue is simply asked again. */
internal fun decodeCoverSearch(saved: List<String>): CoverSearch? =
    when (saved.firstOrNull()) {
        "none" -> CoverSearch.NoneFound
        "unreachable" -> CoverSearch.Unreachable
        "found" -> {
            val candidates =
                saved.drop(2).chunked(4).filter { it.size == 4 && it[0].isNotEmpty() }.map { (id, title, author, year) ->
                    CoverCandidate(id, title, author.ifEmpty { null }, year.toIntOrNull())
                }
            if (candidates.isEmpty()) null else CoverSearch.Found(candidates, byIsbn = saved.getOrNull(1) == "true")
        }
        else -> null
    }

/** What the picker of a cover shows: pictures, of any kind the phone can read. */
internal val PictureMimeTypes: Array<String> = arrayOf("image/*")

/** The MIME types of the system picker. The last entry lets providers with vague types still show their files. */
internal val PickerMimeTypes: Array<String> =
    arrayOf("application/pdf", "application/epub+zip", "text/html", "text/plain", "text/markdown", "*/*")
