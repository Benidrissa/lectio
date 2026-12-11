package io.github.benidrissa.lectio.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The search for covers against a catalogue played by a local server: what is asked, in what order, and above all what is sent.
 * The books and their numbers are those of well-known books; the answers have the shape Open Library gives.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CoverCatalogueTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val routes = Routes()

    @Before
    fun start() {
        server.dispatcher = routes
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
    }

    /** One document, whose text is given page by page (a null page: a format without pages), and the covers it was given. */
    private class Library(var info: DocumentInfo, private val text: List<Pair<Int?, String>>) : DocumentRepository by FakeDocuments() {
        val stored = ArrayList<ByteArray>()

        override suspend fun get(id: String): DocumentInfo? = info.takeIf { it.id == id }

        override suspend fun content(id: String): DocumentContent =
            DocumentContent(text.mapIndexed { index, (page, words) -> Block(index, BlockKind.PARAGRAPH, words, page = page) }, emptyList())

        override suspend fun setCover(id: String, picture: File): Boolean {
            stored += picture.readBytes()
            info = info.copy(coverChosen = true)
            return true
        }
    }

    private fun book(title: String = "Introduction to Algorithms", author: String? = "Thomas H. Cormen", pages: Int? = 1312, words: Int = 400_000) =
        DocumentInfo(
            id = BOOK,
            title = title,
            author = author,
            format = DocFormat.PDF,
            source = SourceKind.FILE,
            docType = DocType.TEXTBOOK,
            detectedType = DocType.TEXTBOOK,
            stats = DocStats(wordCount = words),
            pageCount = pages,
            addedAt = 0,
        )

    private val copyrightPage = listOf(1 to "Introduction to Algorithms", 4 to "Third edition. ISBN 978-0-262-03384-8 (hardcover : alk. paper)", 5 to "Preface")

    private fun covers(library: Library) =
        LectioCovers(
            context,
            library,
            FakeRaster(),
            OkHttpClient(),
            ImporterConfig(upgradeHttp = false, openLibraryBase = server.url("/ol/").toString(), openLibraryCoversBase = server.url("/covers/").toString()),
        )

    private fun jpeg(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(150, 30, 40))
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bytes)
        bitmap.recycle()
        return bytes.toByteArray()
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private val algorithms = """{"numFound":1,"docs":[{"key":"/works/OL1","title":"Introduction to Algorithms","author_name":["Thomas H. Cormen","Charles E. Leiserson"],"cover_i":2341462,"first_publish_year":1989}]}"""
    private val nothing = """{"numFound":0,"docs":[]}"""

    private fun RecordedRequest.query(name: String): String? = requestUrl?.queryParameter(name)

    private fun searches(): List<RecordedRequest> = routes.requests.filter { it.path.orEmpty().startsWith("/ol/search.json") }

    @Test
    fun `a book is searched by the ISBN it prints, and nothing else is sent`() = runBlocking {
        routes.on("/ol/search.json") { json(algorithms) }
        val found = covers(Library(book(), copyrightPage)).search(BOOK) as CoverSearch.Found
        assertTrue(found.byIsbn)
        assertEquals(listOf(CoverCandidate("2341462", "Introduction to Algorithms", "Thomas H. Cormen, Charles E. Leiserson", 1989)), found.candidates)

        val request = routes.requests.single()
        assertEquals("isbn:9780262033848", request.query("q"))
        assertNull("no title", request.query("title"))
        assertNull("no author", request.query("author"))
        assertFalse(request.path.orEmpty().contains("Algorithms", ignoreCase = true))
        // Who asks: the app and its version, nothing of the person, no cookie, no address to write to.
        assertTrue(request.getHeader("User-Agent").orEmpty().startsWith("Lectio/"))
        assertNull(request.getHeader("Cookie"))
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("Referer"))
        assertFalse(request.getHeader("User-Agent").orEmpty().contains("@"))
    }

    @Test
    fun `without an ISBN the title and the author are asked, then the title alone`() = runBlocking {
        routes.on("/ol/search.json") { request ->
            if (request.query("author") != null) {
                json(nothing)
            } else {
                // A work without a cover, the same cover twice, then another: two choices.
                json(
                    """{"docs":[{"title":"Sans image"},{"title":"Le Petit Prince","author_name":["Antoine de Saint-Exupéry"],"cover_i":10708272,"first_publish_year":1943},
                    {"title":"Le Petit Prince (autre fiche)","cover_i":10708272},{"title":"The Little Prince","cover_i":966008}]}""",
                )
            }
        }
        val library = Library(book(title = "Le Petit Prince", author = "Administrateur"), listOf(1 to "Le Petit Prince", 2 to "Dépôt légal : mars 2007"))
        val found = covers(library).search(BOOK) as CoverSearch.Found
        assertFalse("found by the title: the person must look", found.byIsbn)
        assertEquals(listOf("10708272", "966008"), found.candidates.map { it.id })
        assertEquals(1943, found.candidates.first().year)
        assertNull(found.candidates.last().author)

        val asked = searches()
        assertEquals(2, asked.size)
        assertEquals("Le Petit Prince", asked[0].query("title"))
        assertEquals("Administrateur", asked[0].query("author"))
        assertEquals("Le Petit Prince", asked[1].query("title"))
        assertNull(asked[1].query("author"))
        assertTrue(asked.all { it.query("q") == null })
    }

    @Test
    fun `an ISBN the catalogue does not know leaves the title to try`() = runBlocking {
        routes.on("/ol/search.json") { request -> if (request.query("q") != null) json(nothing) else json(algorithms) }
        val found = covers(Library(book(author = null), copyrightPage)).search(BOOK) as CoverSearch.Found
        assertFalse(found.byIsbn)
        assertEquals(listOf("isbn:9780262033848", null), searches().map { it.query("q") })
        assertEquals("Introduction to Algorithms", searches().last().query("title"))
    }

    @Test
    fun `an ISBN printed further on is the one of another book`() = runBlocking {
        routes.on("/ol/search.json") { json(algorithms) }
        // The references of a book, far from its first pages.
        val library = Library(book(), listOf(1 to "Introduction to Algorithms", 900 to "Knuth, The Art of Computer Programming. ISBN 978-0-201-89683-1"))
        val found = covers(library).search(BOOK) as CoverSearch.Found
        assertFalse(found.byIsbn)
        assertNull(searches().single().query("q"))

        // The same in a format without pages: only the beginning of the text is read.
        routes.requests.clear()
        val epub = Library(book(pages = null), (0 until 400).map { null to if (it == 380) "ISBN 978-0-201-89683-1" else "Un paragraphe." })
        covers(epub).search(BOOK)
        assertNull(searches().first().query("q"))
    }

    @Test
    fun `the name of a file is asked as the title it stands for, and a title that says nothing is not asked`() = runBlocking {
        routes.on("/ol/search.json") { json(nothing) }
        covers(Library(book(title = "Statistiques_pour_la_gestion.pdf", author = null), emptyList())).search(BOOK)
        assertEquals("Statistiques pour la gestion", searches().single().query("title"))

        routes.requests.clear()
        assertEquals(CoverSearch.NoneFound, covers(Library(book(title = "2024-01", author = null), emptyList())).search(BOOK))
        assertTrue(routes.requests.isEmpty())
        assertEquals(CoverSearch.NoneFound, covers(Library(book(), emptyList())).search("absent"))
    }

    @Test
    fun `a catalogue that does not answer is told apart from one that has nothing`() = runBlocking {
        routes.on("/ol/search.json") { json(nothing) }
        assertEquals(CoverSearch.NoneFound, covers(Library(book(author = null), emptyList())).search(BOOK))

        routes.on("/ol/search.json") { MockResponse().setResponseCode(503) }
        assertEquals(CoverSearch.Unreachable, covers(Library(book(author = null), emptyList())).search(BOOK))
        // With an ISBN too, and the title is then not tried: the catalogue is down, not ignorant.
        routes.requests.clear()
        assertEquals(CoverSearch.Unreachable, covers(Library(book(), copyrightPage)).search(BOOK))
        assertEquals(1, routes.requests.size)

        routes.on("/ol/search.json") { json("<html>maintenance</html>") }
        assertEquals(CoverSearch.Unreachable, covers(Library(book(author = null), emptyList())).search(BOOK))

        val library = Library(book(author = null), emptyList())
        val offline = covers(library)
        server.shutdown()
        assertEquals(CoverSearch.Unreachable, offline.search(BOOK))
    }

    @Test
    fun `a cover of the catalogue is shown small, then fetched large and stored as the cover`() = runBlocking {
        routes.serve("/covers/b/id/2341462-M.jpg", jpeg(180, 202), "image/jpeg")
        routes.serve("/covers/b/id/2341462-L.jpg", jpeg(445, 500), "image/jpeg")
        val library = Library(book(), copyrightPage)
        val candidate = CoverCandidate("2341462", "Introduction to Algorithms")

        val small = covers(library).candidatePicture(candidate)!!
        assertEquals(180, BitmapFactory.decodeByteArray(small, 0, small.size).width)
        assertTrue(covers(library).useCandidate(BOOK, candidate))
        val cover = BitmapFactory.decodeByteArray(library.stored.single(), 0, library.stored.single().size)
        // As large as the catalogue has it, not blown up.
        assertEquals(445, cover.width)
        assertEquals(500, cover.height)
        // A cover that is missing is asked for as such, so that the catalogue says so instead of sending an empty picture.
        assertTrue(routes.requests.all { it.query("default") == "false" })
        assertTrue(File(context.cacheDir, "covers").list().orEmpty().isEmpty())

        // A cover the catalogue no longer has, a picture that is none, a number that is not one.
        assertFalse(covers(library).useCandidate(BOOK, CoverCandidate("77", "Disparue")))
        assertNull(covers(library).candidatePicture(CoverCandidate("77", "Disparue")))
        routes.serve("/covers/b/id/88-L.jpg", "pas une image", "image/jpeg")
        assertFalse(covers(library).useCandidate(BOOK, CoverCandidate("88", "Abîmée")))
        val before = routes.requests.size
        assertFalse(covers(library).useCandidate(BOOK, CoverCandidate("../../etc", "Étrange")))
        assertEquals("nothing is asked for a number that is not one", before, routes.requests.size)
        assertEquals(1, library.stored.size)
    }

    @Test
    fun `after an import a book is looked up by its ISBN, and its cover taken`() = runBlocking {
        routes.on("/ol/search.json") { json(algorithms) }
        routes.serve("/covers/b/id/2341462-L.jpg", jpeg(445, 500), "image/jpeg")
        val library = Library(book(), copyrightPage)
        assertTrue(covers(library).fetchByIsbn(BOOK))
        assertNotNull(library.stored.single())
        assertEquals(listOf("/ol/search.json", "/covers/b/id/2341462-L.jpg"), routes.requests.map { it.path.orEmpty().substringBefore('?') })
        assertEquals("isbn:9780262033848", routes.requests.first().query("q"))
    }

    @Test
    fun `after an import nothing is asked for what is not a book, has no ISBN, or has a cover the person chose`() = runBlocking {
        routes.on("/ol/search.json") { json(algorithms) }
        routes.serve("/covers/b/id/2341462-L.jpg", jpeg(445, 500), "image/jpeg")

        // An article of twelve pages that cites the book on its first page.
        val article = Library(book(title = "Une note", pages = 12, words = 4_000), copyrightPage)
        assertFalse(covers(article).fetchByIsbn(BOOK))
        // A book without an ISBN: its title is never sent without being asked.
        val unnumbered = Library(book(), listOf(1 to "Introduction to Algorithms", 2 to "Tous droits réservés."))
        assertFalse(covers(unnumbered).fetchByIsbn(BOOK))
        // A cover the person chose is theirs.
        val chosen = Library(book().copy(coverChosen = true), copyrightPage)
        assertFalse(covers(chosen).fetchByIsbn(BOOK))
        assertFalse(covers(Library(book(), copyrightPage)).fetchByIsbn("absent"))
        assertTrue("none of these sent anything", routes.requests.isEmpty())
        assertTrue(article.stored.isEmpty() && unnumbered.stored.isEmpty() && chosen.stored.isEmpty())
    }

    @Test
    fun `after an import a cover too small to be one, or none, leaves the page of the import`() = runBlocking {
        routes.on("/ol/search.json") { json(algorithms) }
        routes.serve("/covers/b/id/2341462-L.jpg", jpeg(120, 160), "image/jpeg")
        val small = Library(book(), copyrightPage)
        assertFalse(covers(small).fetchByIsbn(BOOK))
        assertTrue(small.stored.isEmpty())
        // Asked for by the person, the same small cover is theirs to take.
        assertTrue(covers(small).useCandidate(BOOK, CoverCandidate("2341462", "Introduction to Algorithms")))

        routes.on("/ol/search.json") { json(nothing) }
        val unknown = Library(book(), copyrightPage)
        assertFalse(covers(unknown).fetchByIsbn(BOOK))
        routes.on("/ol/search.json") { MockResponse().setResponseCode(500) }
        assertFalse(covers(unknown).fetchByIsbn(BOOK))
        assertTrue(unknown.stored.isEmpty())
    }

    private companion object {
        const val BOOK = "livre"
    }
}
