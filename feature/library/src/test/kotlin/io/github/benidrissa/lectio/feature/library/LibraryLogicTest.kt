package io.github.benidrissa.lectio.feature.library

import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.testing.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLogicTest {
    private val article = Samples.article().copy(addedAt = 100, source = SourceKind.FILE)
    private val novel = Samples.novel().copy(addedAt = 300, source = SourceKind.DRIVE)
    private val report = Samples.report().copy(addedAt = 200, source = SourceKind.WEB_PAGE)
    private val all = listOf(article, novel, report)

    @Test
    fun `most recent first, using the opening date when there is one`() {
        assertEquals(listOf(novel.id, report.id, article.id), all.visibleIn(LibraryFilters()).map { it.id })
        val reopened = article.copy(lastOpenedAt = 1_000)
        assertEquals(reopened.id, listOf(reopened, novel, report).visibleIn(LibraryFilters()).first().id)
    }

    @Test
    fun `filters by type and by source`() {
        assertEquals(listOf(novel.id), all.visibleIn(LibraryFilters(type = DocType.NARRATIVE)).map { it.id })
        assertEquals(listOf(report.id), all.visibleIn(LibraryFilters(source = SourceKind.WEB_PAGE)).map { it.id })
        assertTrue(all.visibleIn(LibraryFilters(type = DocType.NARRATIVE, source = SourceKind.FILE)).isEmpty())
        assertEquals(1, LibraryFilters(type = DocType.NARRATIVE).activeCount)
        assertEquals(2, LibraryFilters(type = DocType.NARRATIVE, source = SourceKind.FILE).activeCount)
        assertEquals(0, LibraryFilters(query = "route").activeCount)
    }

    @Test
    fun `search ignores accents, case and looks at the author too`() {
        assertEquals(listOf(report.id), all.visibleIn(LibraryFilters(query = "QUALITE DE L'AIR")).map { it.id })
        assertEquals(listOf(novel.id), all.visibleIn(LibraryFilters(query = "  route ")).map { it.id })
        assertEquals(listOf(novel.id), all.visibleIn(LibraryFilters(query = "lemaire")).map { it.id })
        assertTrue(all.visibleIn(LibraryFilters(query = "introuvable")).isEmpty())
        assertEquals(foldForSearch("École"), foldForSearch("ecole"))
    }

    @Test
    fun `cover letters are the initials of the first two meaningful words`() {
        assertEquals("RS", coverInitials("La Route sous la pluie"))
        assertEquals("ST", coverInitials("Survoler un texte : ce que montrent les expériences"))
        assertEquals("ÉT", coverInitials("L'Étranger"))
        assertEquals("RA", coverInitials("Rapport annuel"))
        assertEquals("L", coverInitials("..."))
        assertEquals("LE", coverInitials("Le"))
    }

    @Test
    fun `links are cleaned up and anything else is refused`() {
        assertEquals("https://exemple.org/a.pdf", normalizeLink("  https://exemple.org/a.pdf  "))
        assertEquals("https://exemple.org/a.pdf", normalizeLink("<https://exemple.org/a.pdf>"))
        assertEquals("https://www.exemple.org/article", normalizeLink("www.exemple.org/article"))
        assertEquals("10.1037/a0016995", normalizeLink("10.1037/a0016995"))
        assertEquals("10.1037/a0016995", normalizeLink("doi: 10.1037/a0016995"))
        assertEquals("https://doi.org/10.1037/a0016995", normalizeLink("https://doi.org/10.1037/a0016995"))
        assertEquals("https://doi.org/10.1037/a0016995", normalizeLink("doi.org/10.1037/a0016995"))
        assertNull(normalizeLink(""))
        assertNull(normalizeLink("   "))
        assertNull(normalizeLink("deux mots"))
        assertNull(normalizeLink("bonjour"))
        assertNull(normalizeLink("ftp://exemple.org/a.pdf"))
        assertNull(normalizeLink("file:///sdcard/a.pdf"))
        assertNull(normalizeLink("https://"))
    }

    @Test
    fun `a cover is read at the size it is shown at`() {
        // A line of the list, whatever the screen: the smallest size.
        assertEquals(240, coverDecodeWidth(128))
        assertEquals(240, coverDecodeWidth(240))
        // A column of the grid on a phone, from the least to the most dense screen.
        assertEquals(360, coverDecodeWidth(300))
        assertEquals(480, coverDecodeWidth(430))
        // Never more than what the import stored.
        assertEquals(600, coverDecodeWidth(601))
        assertEquals(600, coverDecodeWidth(Int.MAX_VALUE))
    }

    @Test
    fun `only the types that have documents are offered, and the one chosen`() {
        val counts = mapOf(DocType.TEXTBOOK to 5, DocType.SCIENTIFIC_ARTICLE to 2, DocType.REPORT to 0)
        assertEquals(listOf(DocType.SCIENTIFIC_ARTICLE, DocType.TEXTBOOK), typesToOffer(counts, chosen = null))
        // The last récit was just deleted while "Récit" was chosen: the choice stays written, so that it can be undone.
        assertEquals(listOf(DocType.SCIENTIFIC_ARTICLE, DocType.TEXTBOOK, DocType.NARRATIVE), typesToOffer(counts, chosen = DocType.NARRATIVE))
        assertEquals(emptyList<DocType>(), typesToOffer(emptyMap(), chosen = null))
    }

    @Test
    fun `the answer of the catalogue is kept as plain texts and read back as it was`() {
        val found =
            CoverSearch.Found(
                listOf(CoverCandidate("2341462", "Introduction to Algorithms", "Thomas H. Cormen", 1989), CoverCandidate("7", "Sans auteur, sans année")),
                byIsbn = true,
            )
        for (answer in listOf(found, found.copy(byIsbn = false), CoverSearch.NoneFound, CoverSearch.Unreachable)) {
            assertEquals(answer, decodeCoverSearch(encodeCoverSearch(answer)!!))
        }
        assertNull("no answer yet is nothing to keep", encodeCoverSearch(null))
        // What is not one of its own lists is no answer: the catalogue is asked again.
        assertNull(decodeCoverSearch(emptyList()))
        assertNull(decodeCoverSearch(listOf("autre chose")))
        assertNull(decodeCoverSearch(listOf("found", "true")))
        assertNull(decodeCoverSearch(listOf("found", "true", "1", "Un titre")))
    }

    @Test
    fun `retry is offered only where it can help`() {
        val url = ImportRequest.FromUrl("https://exemple.org")
        val file = ImportRequest.FromUri("content://x/1")
        assertTrue(isRetryable(ImportError.NETWORK, url))
        assertTrue(isRetryable(ImportError.UNKNOWN, file))
        assertTrue(isRetryable(ImportError.STORAGE_FULL, file))
        assertTrue(isRetryable(ImportError.CORRUPTED, url))
        assertFalse(isRetryable(ImportError.CORRUPTED, file))
        assertFalse(isRetryable(ImportError.DRM_PROTECTED, file))
        assertFalse(isRetryable(ImportError.PASSWORD_PROTECTED, file))
        assertFalse(isRetryable(ImportError.UNSUPPORTED_FORMAT, url))
        assertFalse(isRetryable(ImportError.NO_OPEN_ACCESS, url))
    }

    @Test
    fun `a file picked in Google Drive is recorded as coming from Drive`() {
        assertEquals(SourceKind.DRIVE, sourceOfPickedUri("com.google.android.apps.docs.storage"))
        assertEquals(SourceKind.DRIVE, sourceOfPickedUri("com.google.android.apps.docs.storage.legacy"))
        assertEquals(SourceKind.FILE, sourceOfPickedUri("com.android.providers.downloads.documents"))
        assertEquals(SourceKind.FILE, sourceOfPickedUri(null))
    }

    @Test
    fun `the picker lists the formats and ends with the catch-all`() {
        assertEquals("*/*", PickerMimeTypes.last())
        assertTrue("application/pdf" in PickerMimeTypes)
        assertTrue("application/epub+zip" in PickerMimeTypes)
        assertTrue("text/html" in PickerMimeTypes)
        assertTrue("text/plain" in PickerMimeTypes)
        assertTrue("text/markdown" in PickerMimeTypes)
    }
}
