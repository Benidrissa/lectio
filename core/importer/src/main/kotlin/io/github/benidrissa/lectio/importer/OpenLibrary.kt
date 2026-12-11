package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.ImportError
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject

/** What the catalogue answered to a search. */
internal sealed interface CatalogueAnswer {
    /** Books that have a cover, the likeliest first. Never empty. */
    class Found(val candidates: List<CoverCandidate>) : CatalogueAnswer

    /** The catalogue answered: it knows no cover for that. */
    data object NoneFound : CatalogueAnswer

    /** No answer that can be used: no connection, an error of the catalogue, an answer that is not what it should be. */
    data object Unreachable : CatalogueAnswer
}

/**
 * Open Library, the open catalogue of the Internet Archive: the only place Lectio asks for covers. It needs no key and no account.
 * A search gives the numbers of the covers it has ([CoverCandidate.id]); a picture is then fetched by that number. Nothing is sent
 * but the ISBN, or the title and the author, and the app's neutral User-Agent.
 */
internal class OpenLibrary(private val fetcher: HttpFetcher, private val config: ImporterConfig) {
    suspend fun byIsbn(isbn: String): CatalogueAnswer = search(MAX_BY_ISBN, "q" to "isbn:$isbn")

    /** [author] narrows the search when it is known; a title alone is searched as it is. */
    suspend fun byTitle(title: String, author: String?): CatalogueAnswer =
        if (author.isNullOrBlank()) search(MAX_BY_TITLE, "title" to title) else search(MAX_BY_TITLE, "title" to title, "author" to author)

    /** The picture of a cover, small ([large] false: to choose among several) or as large as the catalogue has it. Null when it cannot be had. */
    suspend fun picture(coverId: String, large: Boolean): ByteArray? {
        // The number comes from the catalogue's own answer, but it ends up in an address: digits only.
        if (coverId.isEmpty() || coverId.length > MAX_ID_DIGITS || !coverId.all { it in '0'..'9' }) return null
        val root = config.openLibraryCoversBase.toHttpUrlOrNull() ?: return null
        val url =
            root.newBuilder()
                .addPathSegments("b/id/$coverId-${if (large) "L" else "M"}.jpg")
                // Without this the catalogue answers a missing cover with an empty picture instead of saying so.
                .addQueryParameter("default", "false")
                .build()
                .toString()
        return try {
            fetcher.bytes(url, config.maxImageBytes, HttpFetcher.ACCEPT_IMAGE, PICTURE_TIMEOUT).takeIf { it.isNotEmpty() }
        } catch (e: ImportFailure) {
            null
        }
    }

    private suspend fun search(limit: Int, vararg query: Pair<String, String>): CatalogueAnswer {
        val root = config.openLibraryBase.toHttpUrlOrNull() ?: return CatalogueAnswer.Unreachable
        val builder = root.newBuilder().addPathSegments("search.json")
        for ((name, value) in query) builder.addQueryParameter(name, value)
        builder.addQueryParameter("fields", FIELDS).addQueryParameter("limit", ASKED.toString())
        val body =
            try {
                fetcher.text(builder.build().toString(), JSON_LIMIT, HttpFetcher.ACCEPT_JSON, SEARCH_TIMEOUT)
            } catch (e: ImportFailure) {
                return if (e.error == ImportError.NOT_FOUND) CatalogueAnswer.NoneFound else CatalogueAnswer.Unreachable
            }
        val works =
            try {
                JSONObject(body).optJSONArray("docs")
            } catch (e: JSONException) {
                return CatalogueAnswer.Unreachable
            } ?: return CatalogueAnswer.Unreachable
        val candidates = ArrayList<CoverCandidate>()
        val seen = HashSet<String>()
        for (index in 0 until works.length()) {
            val work = works.optJSONObject(index) ?: continue
            // A work without a cover is of no use here; the same cover twice is one choice.
            val cover = work.optLong("cover_i", 0L).takeIf { it > 0 }?.toString() ?: continue
            if (!seen.add(cover)) continue
            val title = work.optString("title").trim().take(MAX_TEXT)
            val authors = work.optJSONArray("author_name")
            val author =
                (0 until minOf(authors?.length() ?: 0, MAX_AUTHORS))
                    .mapNotNull { authors?.optString(it)?.trim()?.takeIf(String::isNotEmpty) }
                    .joinToString(", ")
                    .take(MAX_TEXT)
                    .ifEmpty { null }
            val year = work.optInt("first_publish_year", 0).takeIf { it in 1000..2999 }
            candidates += CoverCandidate(cover, title, author, year)
            if (candidates.size == limit) break
        }
        return if (candidates.isEmpty()) CatalogueAnswer.NoneFound else CatalogueAnswer.Found(candidates)
    }

    private companion object {
        const val FIELDS = "key,title,author_name,cover_i,first_publish_year"

        /** Works asked for: more than are shown, because those without a cover are passed over. */
        const val ASKED = 20
        const val MAX_BY_ISBN = 3
        const val MAX_BY_TITLE = 6
        const val MAX_AUTHORS = 3
        const val MAX_TEXT = 200
        const val MAX_ID_DIGITS = 12
        const val JSON_LIMIT = 2L * 1024 * 1024
        const val SEARCH_TIMEOUT = 25L
        const val PICTURE_TIMEOUT = 30L
    }
}
