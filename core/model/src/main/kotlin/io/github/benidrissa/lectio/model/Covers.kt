package io.github.benidrissa.lectio.model

/**
 * Some pages of the original of a document, drawn small, to choose a cover among them. [total] is how many pages the original has;
 * [pictures] are the pages asked for, in order, each an encoded picture (JPEG) or null when that page could not be drawn.
 */
class CoverPages(val total: Int, val firstPage: Int, val pictures: List<ByteArray?>)

/** A cover a catalogue proposes: its number there, and what tells the person which book and which edition it is. */
data class CoverCandidate(val id: String, val title: String, val author: String? = null, val year: Int? = null)

/** What a search for the cover of a document gave. */
sealed interface CoverSearch {
    /**
     * Covers to choose among, the likeliest first; never empty. [byIsbn] is true when the book was found by the ISBN printed in
     * it, which names one book; false when it was searched by its title, which may bring other books and other editions.
     */
    data class Found(val candidates: List<CoverCandidate>, val byIsbn: Boolean) : CoverSearch

    /** The catalogue answered, and has no cover for this document. */
    data object NoneFound : CoverSearch

    /** The catalogue could not be asked, or did not answer: no connection, most often. */
    data object Unreachable : CoverSearch
}

/**
 * Changes the cover of a document, which until then is the one the import made (the first printed page of a PDF, the cover of an
 * EPUB, none for a web page or a text). Implemented in `:core:importer`. Nothing here ever fails loudly: a cover that cannot be
 * changed stays what it was, and the answer says so.
 */
interface CoverService {
    /**
     * [count] pages of the stored original from page [firstPage] (1 based), each about [widthPx] wide. A document that keeps no
     * original (an EPUB, a web page, a text) has no pages: [CoverPages.total] is 0.
     */
    suspend fun pages(documentId: String, firstPage: Int, count: Int, widthPx: Int): CoverPages

    /** Makes page [page] (1 based) of the stored original the cover. False when it could not be drawn or stored. */
    suspend fun usePage(documentId: String, page: Int): Boolean

    /** Makes a picture of the phone the cover. [uri] is what the system's picker returned. False when it is not a picture that can be read. */
    suspend fun usePicture(documentId: String, uri: String): Boolean

    /** Puts back the cover the import made, or none when the import made none. */
    suspend fun useOriginal(documentId: String)

    /**
     * Asks the catalogue (Open Library) for covers of the document: by the ISBN printed in it, then, when it prints none or the
     * catalogue does not know it, by its title and its author. This is what leaves the phone here, and only that: an ISBN, a
     * title and an author.
     */
    suspend fun search(documentId: String): CoverSearch

    /** The small picture of a candidate, encoded, to show among the others; null when it could not be fetched. */
    suspend fun candidatePicture(candidate: CoverCandidate): ByteArray?

    /** Fetches the candidate's picture and makes it the cover. False when it could not be fetched or stored. */
    suspend fun useCandidate(documentId: String, candidate: CoverCandidate): Boolean

    /**
     * What « chercher les couvertures à l'import » does once a document is in: if an ISBN is printed in it, asks the catalogue for
     * that ISBN and takes its cover. A document without an ISBN is left alone and nothing is asked. True when the cover changed.
     */
    suspend fun fetchByIsbn(documentId: String): Boolean
}

/** Until the app wires a real one: no page to offer, and no cover is ever changed. */
object NoCovers : CoverService {
    override suspend fun pages(documentId: String, firstPage: Int, count: Int, widthPx: Int): CoverPages = CoverPages(0, firstPage, emptyList())

    override suspend fun usePage(documentId: String, page: Int): Boolean = false

    override suspend fun usePicture(documentId: String, uri: String): Boolean = false

    override suspend fun useOriginal(documentId: String) = Unit

    override suspend fun search(documentId: String): CoverSearch = CoverSearch.Unreachable

    override suspend fun candidatePicture(candidate: CoverCandidate): ByteArray? = null

    override suspend fun useCandidate(documentId: String, candidate: CoverCandidate): Boolean = false

    override suspend fun fetchByIsbn(documentId: String): Boolean = false
}
