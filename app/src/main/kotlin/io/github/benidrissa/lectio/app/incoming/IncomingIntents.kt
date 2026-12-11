package io.github.benidrissa.lectio.app.incoming

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import io.github.benidrissa.lectio.feature.library.ImportRequest
import io.github.benidrissa.lectio.model.SourceKind

/**
 * Turns what other apps hand to Lectio ("Open with", "Share") into an [ImportRequest] for the library
 * (design 2.3: « Ouvrir avec Lectio » depuis une autre application).
 *
 * Nothing is read here: a document stays a URI until the importer, which works off the main thread, opens it.
 */
internal object IncomingIntents {
    /** Extra of the reminder notification: the route of the tab to bring to the front. */
    const val EXTRA_TAB = "io.github.benidrissa.lectio.app.TAB"

    private val documentTypes =
        setOf("application/pdf", "application/epub+zip", "text/plain", "text/html", "text/markdown", "text/x-markdown")

    /** Types that say nothing about the content: the importer looks at the bytes. */
    private val vagueTypes = setOf("", "*/*", "application/octet-stream")

    private val urlPattern = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val doiPattern = Regex("""(?:doi:\s*)?\b(10\.\d{4,9}/[^\s<>"]+)""", RegexOption.IGNORE_CASE)

    /**
     * True for the address the browser is sent to at the end of linking a Google account (see SyncLinkingService.returnUrl): its
     * scheme is the application's own identifier, and it is the only address of that kind the app opens.
     */
    fun isReturnFromSignIn(intent: Intent?, applicationId: String): Boolean =
        intent?.action == Intent.ACTION_VIEW && intent.data?.scheme == applicationId

    /** The tab the notification asks for, if any. */
    fun tab(intent: Intent?): String? = intent?.getStringExtra(EXTRA_TAB)?.takeIf { it.isNotBlank() }

    /** What to import for this intent, or null when it carries no document. */
    fun importRequest(intent: Intent?): ImportRequest? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> viewRequest(intent)
            Intent.ACTION_SEND -> sendRequest(intent)
            else -> null
        }
    }

    private fun viewRequest(intent: Intent): ImportRequest? {
        val data = intent.data ?: return null
        if (data.scheme != "content" && data.scheme != "file") return null
        if (!acceptsType(intent.type)) return null
        return ImportRequest.FromUri(data.toString(), SourceKind.FILE)
    }

    private fun sendRequest(intent: Intent): ImportRequest? {
        val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (stream != null) {
            // A file shared from a file manager, Drive or a mail. Something else (a picture) is left to say "format non pris en charge".
            if (stream.scheme != "content" && stream.scheme != "file") return null
            if (!acceptsType(intent.type)) return null
            return ImportRequest.FromUri(stream.toString(), SourceKind.SHARED)
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: return null
        return requestFromText(text, intent.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    private fun acceptsType(type: String?): Boolean {
        val mime = type?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return mime in documentTypes || mime in vagueTypes
    }

    /**
     * Text shared from another app. When it is a link or a DOI, possibly with a few words around it ("Un article à lire : https://…"),
     * the page or the paper is imported; otherwise the text itself is, with the subject as title.
     */
    fun requestFromText(text: String, subject: String?): ImportRequest? {
        val body = text.trim()
        if (body.isEmpty()) return null
        val link = singleLink(body)
        if (link != null) return ImportRequest.FromUrl(link)
        return ImportRequest.FromText(subject?.trim()?.takeIf { it.isNotEmpty() }, body)
    }

    /** The link or DOI when [body] is only that, give or take a short line around it. Null with no link, several links or a long text. */
    private fun singleLink(body: String): String? {
        val urls = urlPattern.findAll(body).toList()
        // A DOI inside a doi.org link is the link: look for bare DOIs only outside the URLs.
        var masked = body
        for (match in urls.sortedByDescending { it.range.first }) {
            masked = masked.replaceRange(match.range, " ".repeat(match.value.length))
        }
        val dois = doiPattern.findAll(masked).toList()
        val found = urls.size + dois.size
        if (found != 1) return null
        val range: IntRange
        val value: String
        if (urls.size == 1) {
            range = urls[0].range
            value = trimTail(urls[0].value)
        } else {
            val group = dois[0].groups[1] ?: return null
            range = dois[0].range
            value = trimTail(group.value)
        }
        val around = body.removeRange(range).trim()
        return value.takeIf { around.length <= MAX_CHARS_AROUND_LINK }
    }

    /** Punctuation that ends a sentence rather than a link, and a closing bracket that was never opened. */
    private fun trimTail(raw: String): String {
        var value = raw
        while (value.isNotEmpty()) {
            val last = value.last()
            val strip =
                last in ".,;:!?'\"»" ||
                    (last == ')' && value.count { it == '(' } < value.count { it == ')' }) ||
                    (last == ']' && value.count { it == '[' } < value.count { it == ']' })
            if (!strip) break
            value = value.dropLast(1)
        }
        return value
    }

    /** Characters of other text allowed around a link for the share to still count as "a link". */
    private const val MAX_CHARS_AROUND_LINK = 120
}
