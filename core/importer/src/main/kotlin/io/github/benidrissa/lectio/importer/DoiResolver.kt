package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.DocumentParsers
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.SniffedFormat
import io.github.benidrissa.lectio.model.countWords
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File

/** What a DOI led to. */
internal sealed interface Resolved {
    /** A PDF or an EPUB, checked on its bytes, in a temporary file the caller now owns. */
    class Binary(
        val file: File,
        val format: SniffedFormat,
        val finalUrl: String,
        val contentType: String?,
        val fileName: String?,
    ) : Resolved

    /** A full-text web article; [parsed] is what the parser made of [html]. */
    class Article(val html: String, val baseUrl: String?, val parsed: ParsedDocument) : Resolved

    /** No full text was found, only the abstract. */
    class AbstractOnly(val text: String) : Resolved
}

/** What is known about a paper, gathered from every page and service looked at on the way. */
internal class PaperMeta {
    var title: String? = null
        private set
    var authors: String? = null
        private set
    var summary: String? = null
        private set

    fun addTitle(value: String?) {
        if (title == null) title = value?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun addAuthors(value: String?) {
        if (authors == null) authors = value?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Keeps the longest of the abstracts offered, as long as it is a real one (a few sentences, not a site slogan). */
    fun addAbstract(value: String?) {
        var text = value?.replace(Regex("\\s+"), " ")?.trim() ?: return
        text = text.replace(Regex("^(abstract|résumé|resume|summary)\\s*[:.\\-–—]?\\s*", RegexOption.IGNORE_CASE), "")
        if (countWords(text) < MIN_ABSTRACT_WORDS) return
        if (summary == null || text.length > summary.orEmpty().length) summary = text
    }

    companion object {
        const val MIN_ABSTRACT_WORDS = 25
    }
}

/**
 * Finds the open-access version of a paper from its DOI, trying in turn: the arXiv PDF for arXiv DOIs; the landing page behind
 * doi.org and the PDF it announces in its `citation_pdf_url` tag; then the open-access look-up services that answer without a key or an
 * e-mail address (OpenAlex, Semantic Scholar, Europe PMC, Crossref). It stops at the first real PDF or full-text article.
 * Nothing but the DOI is ever sent.
 */
internal class DoiResolver(
    private val fetcher: HttpFetcher,
    private val parsers: DocumentParsers,
    private val config: ImporterConfig,
    private val messages: Messages,
) {
    class Outcome(val resolved: Resolved, val meta: PaperMeta)

    private class State(val workspace: Workspace, val progress: Progress) {
        val meta = PaperMeta()
        val tried = HashSet<String>()
        var fetches = 0

        /** Requests that got an answer from a server, whatever the answer. */
        var answered = 0

        /** The landing page said 404 or 410: the DOI itself may not exist. */
        var landingMissing = false

        fun note(failure: ImportFailure) {
            if (failure.status != null) answered++
        }
    }

    private class Hit(val pdfUrls: List<String> = emptyList(), val pageUrls: List<String> = emptyList(), val pmcid: String? = null)

    suspend fun resolve(doi: String, workspace: Workspace, progress: Progress): Outcome {
        val state = State(workspace, progress)

        LinkParser.arxivId(doi)?.let { id ->
            apiUrl(config.arxivBase, "pdf/$id")?.let { url ->
                candidate(state, url, 0, landing = false)?.let { return Outcome(it, state.meta) }
            }
        }
        apiUrl(config.doiBase, doi)?.let { url ->
            candidate(state, url, 0, landing = true)?.let { return Outcome(it, state.meta) }
        }

        val lookups: List<suspend () -> Hit?> =
            listOf(
                { openAlex(state, doi) },
                { semanticScholar(state, doi) },
                { europePmc(state, doi) },
                { crossref(state, doi) },
            )
        for (lookup in lookups) {
            currentCoroutineContext().ensureActive()
            val hit = lookup() ?: continue
            for (url in hit.pdfUrls) candidate(state, url, 1, landing = false)?.let { return Outcome(it, state.meta) }
            hit.pmcid?.let { id -> europePmcArticle(state, id)?.let { return Outcome(it, state.meta) } }
            for (url in hit.pageUrls) candidate(state, url, 1, landing = false)?.let { return Outcome(it, state.meta) }
        }

        state.meta.summary?.let { return Outcome(Resolved.AbstractOnly(it), state.meta) }
        throw when {
            state.landingMissing && state.meta.title == null -> ImportFailure(ImportError.NOT_FOUND)
            state.answered == 0 -> ImportFailure(ImportError.NETWORK)
            else -> ImportFailure(ImportError.NO_OPEN_ACCESS)
        }
    }

    // --- Downloading a candidate address -------------------------------------------------------------------------------------------

    /** Downloads [url] and decides from the bytes what it is. Null when it is neither a PDF/EPUB nor a full-text article. */
    private suspend fun candidate(state: State, url: String, depth: Int, landing: Boolean): Resolved? {
        currentCoroutineContext().ensureActive()
        if (state.fetches >= MAX_FETCHES || !state.tried.add(triedKey(url))) return null
        state.fetches++
        val dest = state.workspace.temp("candidate")
        val fetched =
            try {
                fetcher.download(url, dest) { state.progress.report(ImportStage.DOWNLOADING, it) }
            } catch (e: ImportFailure) {
                dest.delete()
                state.note(e)
                if (landing && (e.status == 404 || e.status == 410)) state.landingMissing = true
                return null
            }
        state.answered++
        val format =
            try {
                parsers.sniff(readHead(dest), fetched.fileName, fetched.contentType)
            } catch (e: Exception) {
                SniffedFormat.UNKNOWN
            }
        return when (format) {
            SniffedFormat.PDF, SniffedFormat.EPUB -> Resolved.Binary(dest, format, fetched.finalUrl, fetched.contentType, fetched.fileName)
            SniffedFormat.HTML -> {
                val html =
                    try {
                        TextDecoding.readFile(dest, config.maxTextBytes, fetched.contentType, messages)
                    } catch (e: ImportFailure) {
                        null
                    } finally {
                        dest.delete()
                    }
                if (html == null) null else fromHtml(state, html, fetched.finalUrl, depth)
            }
            else -> {
                dest.delete()
                null
            }
        }
    }

    /** A page: the PDF it announces, else itself when it is the whole article, else a trace of its abstract. */
    private suspend fun fromHtml(state: State, html: String, pageUrl: String, depth: Int): Resolved? {
        val metas = MetaTags.parse(html)
        collect(state.meta, metas)

        if (depth < 2) {
            metas.first("citation_pdf_url")?.let { MetaTags.resolve(pageUrl, it) }?.let { pdfUrl ->
                candidate(state, pdfUrl, depth + 1, landing = false)?.let { return it }
            }
        }
        val parsed =
            try {
                parsers.parseHtml(html, pageUrl)
            } catch (e: Exception) {
                null
            }
        if (parsed != null && proseWords(parsed.blocks) >= config.fullTextMinWords) return Resolved.Article(html, pageUrl, parsed)

        if (depth < 3) {
            metas.refreshTarget(pageUrl)?.let { target -> candidate(state, target, depth + 1, landing = false)?.let { return it } }
        }
        return null
    }

    private fun collect(meta: PaperMeta, metas: MetaTags) {
        meta.addTitle(metas.first("citation_title", "dc.title"))
        meta.addAuthors(authorsOf(metas.all("citation_author")) ?: authorsOf(metas.all("dc.creator")))
        for (name in listOf("citation_abstract", "dc.description", "og:description", "description")) meta.addAbstract(metas.first(name))
    }

    private fun authorsOf(names: List<String>): String? {
        if (names.isEmpty()) return null
        val shown =
            names.take(MAX_AUTHORS).map { name ->
                val parts = name.split(',')
                if (parts.size == 2) "${parts[1].trim()} ${parts[0].trim()}".trim() else name.trim()
            }
        return shown.joinToString(", ") + if (names.size > MAX_AUTHORS) " et al." else ""
    }

    // --- The look-up services ------------------------------------------------------------------------------------------------------

    /** OpenAlex: no key and no e-mail needed. Lists every known copy of the paper, with the direct PDF address when there is one. */
    private suspend fun openAlex(state: State, doi: String): Hit? {
        val url =
            apiUrl(
                config.openAlexBase,
                "works/doi:$doi",
                "select" to "title,display_name,open_access,best_oa_location,locations,abstract_inverted_index",
            ) ?: return null
        val root = json(state, url, SERVICE_TIMEOUT) ?: return null
        state.meta.addTitle(root.str("title") ?: root.str("display_name"))
        root.obj("abstract_inverted_index")?.let { state.meta.addAbstract(invertedIndexToText(it)) }

        val pdfs = ArrayList<String>()
        val pages = ArrayList<String>()

        fun add(location: JSONObject?) {
            if (location == null || !location.optBoolean("is_oa", false)) return
            location.str("pdf_url")?.let { pdfs.add(it) }
            location.str("landing_page_url")?.let { pages.add(it) }
        }
        add(root.obj("best_oa_location"))
        root.arr("locations")?.let { for (i in 0 until it.length()) add(it.optJSONObject(i)) }
        return Hit(pdfs.distinct().take(5), pages.distinct().take(3))
    }

    /** Semantic Scholar Graph API: its `openAccessPdf` field, no key needed for light use. */
    private suspend fun semanticScholar(state: State, doi: String): Hit? {
        val url =
            apiUrl(
                config.semanticScholarBase,
                "paper/DOI:$doi",
                "fields" to "title,abstract,isOpenAccess,openAccessPdf",
            ) ?: return null
        val root = json(state, url, SERVICE_TIMEOUT) ?: return null
        state.meta.addTitle(root.str("title"))
        state.meta.addAbstract(root.str("abstract"))
        return Hit(pdfUrls = listOfNotNull(root.obj("openAccessPdf")?.str("url")))
    }

    /** Europe PMC REST search: open-access flag, PubMed Central id and links. It can be slow, hence the longer wait. */
    private suspend fun europePmc(state: State, doi: String): Hit? {
        val url =
            apiUrl(
                config.europePmcBase,
                "search",
                "query" to "DOI:\"$doi\"",
                "format" to "json",
                "resultType" to "core",
                "pageSize" to "1",
            ) ?: return null
        val root = json(state, url, SLOW_SERVICE_TIMEOUT) ?: return null
        val first = root.obj("resultList")?.arr("result")?.optJSONObject(0) ?: return null
        state.meta.addTitle(first.str("title")?.trimEnd('.'))
        state.meta.addAuthors(first.str("authorString")?.trimEnd('.'))
        first.str("abstractText")?.let { state.meta.addAbstract(plainText(it)) }

        val pdfs = ArrayList<String>()
        val pages = ArrayList<String>()
        first.obj("fullTextUrlList")?.arr("fullTextUrl")?.let { list ->
            for (i in 0 until list.length()) {
                val entry = list.optJSONObject(i) ?: continue
                val free = entry.str("availability")?.lowercase() in setOf("open access", "free")
                val link = entry.str("url") ?: continue
                if (!free) continue
                when (entry.str("documentStyle")?.lowercase()) {
                    "pdf" -> pdfs.add(link)
                    "html" -> pages.add(link)
                }
            }
        }
        val inEuropePmc = first.str("isOpenAccess") == "Y" || first.str("inEPMC") == "Y"
        return Hit(pdfs.take(3), pages.take(2), first.str("pmcid")?.takeIf { inEuropePmc })
    }

    /** The full text of a PubMed Central article, which Europe PMC serves as XML, turned into a web article. */
    private suspend fun europePmcArticle(state: State, pmcid: String): Resolved.Article? {
        val url = apiUrl(config.europePmcBase, "$pmcid/fullTextXML") ?: return null
        val xml =
            try {
                fetcher.text(url, config.maxTextBytes, HttpFetcher.ACCEPT_XML, SLOW_SERVICE_TIMEOUT)
            } catch (e: ImportFailure) {
                state.note(e)
                return null
            }
        state.answered++
        val html = Jats.toHtml(xml, messages.abstractHeading()) ?: return null
        val parsed =
            try {
                parsers.parseHtml(html, null)
            } catch (e: Exception) {
                return null
            }
        return if (proseWords(parsed.blocks) >= config.fullTextMinWords) Resolved.Article(html, null, parsed) else null
    }

    /** Crossref works: the links publishers register for their PDFs, the title and sometimes the abstract. */
    private suspend fun crossref(state: State, doi: String): Hit? {
        val url = apiUrl(config.crossrefBase, "works/$doi") ?: return null
        val message = json(state, url, SERVICE_TIMEOUT)?.obj("message") ?: return null
        state.meta.addTitle(message.arr("title")?.optString(0))
        message.str("abstract")?.let { state.meta.addAbstract(plainText(it)) }
        message.arr("author")?.let { list ->
            val names =
                (0 until list.length()).mapNotNull { i ->
                    val author = list.optJSONObject(i) ?: return@mapNotNull null
                    listOfNotNull(author.str("given"), author.str("family")).joinToString(" ").takeIf { it.isNotBlank() }
                }
            state.meta.addAuthors(authorsOf(names))
        }
        val pdfs = ArrayList<String>()
        message.arr("link")?.let { links ->
            for (i in 0 until links.length()) {
                val link = links.optJSONObject(i) ?: continue
                val address = link.str("URL") ?: continue
                // The Elsevier text-mining endpoint wants an API key: skip it rather than try.
                if (link.str("content-type") == "application/pdf" && address.toHttpUrlOrNull()?.host != "api.elsevier.com") pdfs.add(address)
            }
        }
        return Hit(pdfs.distinct().take(3))
    }

    private suspend fun json(state: State, url: String, timeoutSeconds: Long): JSONObject? =
        try {
            val body = fetcher.text(url, JSON_LIMIT, HttpFetcher.ACCEPT_JSON, timeoutSeconds)
            state.answered++
            JSONObject(body)
        } catch (e: ImportFailure) {
            state.note(e)
            null
        } catch (e: JSONException) {
            null
        }

    // --- Small helpers ---------------------------------------------------------------------------------------------------------------

    /** [base] followed by [path] and the query, every part encoded as it must be (a DOI may hold brackets, semicolons, a hash...). */
    private fun apiUrl(base: String, path: String, vararg query: Pair<String, String>): String? {
        val root = base.toHttpUrlOrNull() ?: return null
        val builder = root.newBuilder().addPathSegments(path)
        for ((name, value) in query) builder.addQueryParameter(name, value)
        return builder.build().toString()
    }

    private fun triedKey(url: String): String =
        (url.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString() ?: url).trimEnd('/')

    private fun invertedIndexToText(index: JSONObject): String {
        val words = HashMap<Int, String>()
        var last = -1
        for (word in index.keys()) {
            val positions = index.optJSONArray(word) ?: continue
            for (i in 0 until positions.length()) {
                val position = positions.optInt(i, -1)
                if (position < 0) continue
                words[position] = word
                if (position > last) last = position
            }
        }
        return (0..last).mapNotNull { words[it] }.joinToString(" ")
    }

    private fun plainText(markup: String): String = Jsoup.parse(markup).text()

    private fun JSONObject.str(name: String): String? = if (isNull(name)) null else optString(name).trim().takeIf { it.isNotEmpty() }

    private fun JSONObject.obj(name: String): JSONObject? = if (isNull(name)) null else optJSONObject(name)

    private fun JSONObject.arr(name: String): JSONArray? = if (isNull(name)) null else optJSONArray(name)

    private companion object {
        const val MAX_FETCHES = 12
        const val MAX_AUTHORS = 12
        const val SERVICE_TIMEOUT = 25L
        const val SLOW_SERVICE_TIMEOUT = 45L
        const val JSON_LIMIT = 5L * 1024 * 1024
    }
}
