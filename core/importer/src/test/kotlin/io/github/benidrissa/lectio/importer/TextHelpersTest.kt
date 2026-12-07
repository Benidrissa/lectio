package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.RawBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class TextHelpersTest {
    @Test
    fun aFileNameBecomesATitle() {
        assertEquals("My great report v2", Titles.fromFileName("my_great_report_v2.pdf"))
        assertEquals("Notes de cours", Titles.fromFileName("notes de cours.txt"))
        assertEquals("Le Petit Prince", Titles.fromFileName("Le Petit Prince.epub"))
        assertEquals("Cours de physique chapitre 3", Titles.fromFileName("cours-de-physique-chapitre-3.html"))
        assertEquals("Annual Report 2023", Titles.fromFileName("/storage/emulated/0/Download/Annual_Report_2023.pdf"))
    }

    @Test
    fun onlyKnownExtensionsAreDropped() {
        assertEquals("Article v2.1", Titles.fromFileName("Article v2.1"))
        assertEquals("Rapport.Final", Titles.fromFileName("Rapport.Final"))
        assertEquals("Café chaud", Titles.fromFileName("Caf%C3%A9%20chaud.pdf"))
    }

    @Test
    fun aHyphenInANameWithSpacesIsKept() {
        assertEquals("Jean-Pierre et moi", Titles.fromFileName("Jean-Pierre et moi.txt"))
    }

    @Test
    fun noNameMeansNoTitle() {
        assertNull(Titles.fromFileName(null))
        assertNull(Titles.fromFileName("   "))
        assertNull(Titles.fromFileName(".pdf"))
    }

    @Test
    fun theTitleLeftByAnAuthoringToolIsNotATitle() {
        assertNull(Titles.cleanMetadata("Microsoft Word - Chapitre 1.doc"))
        assertNull(Titles.cleanMetadata("untitled"))
        assertNull(Titles.cleanMetadata("Document1"))
        assertNull(Titles.cleanMetadata("rapport_final.docx"))
        assertNull(Titles.cleanMetadata("  "))
        assertNull(Titles.cleanMetadata("ab"))
        assertEquals("L'attention et la mémoire", Titles.cleanMetadata("  L'attention   et la mémoire "))
    }

    @Test
    fun theFirstLineOfASharedTextMakesItsTitle() {
        assertEquals("Un titre", Titles.firstLine("\n\n# Un titre\nLe texte."))
        val long = "Un très long début de texte qui ne finit jamais et qui continue encore et encore sans aucun point final pour s'arrêter"
        val cut = Titles.firstLine(long)
        assertTrue(cut, cut != null && cut.length <= 82 && cut.endsWith("…"))
        assertNull(Titles.firstLine("   \n  "))
    }

    @Test
    fun aLanguageCodeIsNormalised() {
        assertEquals("fr", normalizeLanguage("fr-FR"))
        assertEquals("en", normalizeLanguage("EN"))
        assertEquals("fr", normalizeLanguage("fre"))
        assertEquals("fr", normalizeLanguage("fra"))
        assertEquals("en", normalizeLanguage("en_GB"))
        assertNull(normalizeLanguage("und"))
        assertNull(normalizeLanguage("zxx"))
        assertNull(normalizeLanguage(""))
        assertNull(normalizeLanguage(null))
    }

    @Test
    fun bytesAreDecodedLikeABrowserWould() {
        val text = "Élève à l'école : été"
        assertEquals(text, TextDecoding.decode(text.toByteArray(Charsets.UTF_8), null))
        assertEquals(text, TextDecoding.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8), null))
        assertEquals(text, TextDecoding.decode(text.toByteArray(Charset.forName("windows-1252")), null))
        assertEquals(text, TextDecoding.decode(text.toByteArray(Charsets.ISO_8859_1), Charsets.ISO_8859_1))
        assertEquals(text, TextDecoding.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE), null))
        val page = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=iso-8859-1\"></head><body>$text</body></html>"
        assertTrue(TextDecoding.decode(page.toByteArray(Charsets.ISO_8859_1), null).contains(text))
    }

    @Test
    fun theCharsetOfAContentTypeIsRead() {
        assertEquals(Charsets.ISO_8859_1, TextDecoding.charsetOf("text/html; charset=ISO-8859-1"))
        assertNull(TextDecoding.charsetOf("text/html"))
        assertNull(TextDecoding.charsetOf(null))
    }

    @Test
    fun proseWordsCountsRunningTextOnly() {
        val blocks =
            listOf(
                RawBlock(BlockKind.HEADING, "Un titre assez long"),
                RawBlock(BlockKind.PARAGRAPH, "trois mots ici"),
                RawBlock(BlockKind.LIST_ITEM, "deux mots"),
                RawBlock(BlockKind.CAPTION, "pas compté du tout"),
            )
        assertEquals(5, proseWords(blocks))
    }

    @Test
    fun theSpaceCheckKeepsAMarginAndNeverRefusesWhenThereIsRoom() {
        val full = SpaceGuard(ImporterConfig(minFreeBytes = 1000, freeSpace = { 1_500 }))
        val empty = SpaceGuard(ImporterConfig(minFreeBytes = 1000, freeSpace = { 1_000_000 }))
        val dir = java.io.File(".")
        assertFalse(runCatching { empty.require(dir, 500_000) }.isFailure)
        assertTrue(runCatching { full.require(dir, 1_000) }.isFailure)
        // A tenth of the file is the margin when that is more than the minimum: 10 000 bytes need 11 000 free.
        val tight = SpaceGuard(ImporterConfig(minFreeBytes = 100, freeSpace = { 10_500 }))
        assertTrue(runCatching { tight.require(dir, 10_000) }.isFailure)
        val enough = SpaceGuard(ImporterConfig(minFreeBytes = 100, freeSpace = { 11_001 }))
        assertFalse(runCatching { enough.require(dir, 10_000) }.isFailure)
    }
}
