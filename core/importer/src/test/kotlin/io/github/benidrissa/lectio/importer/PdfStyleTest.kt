package io.github.benidrissa.lectio.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfStyleTest {
    @Test
    fun boldIsToldFromTheFontName() {
        assertTrue(FontStyle.isBold("ABCDEF+Arial-BoldMT", 0f, false))
        assertTrue(FontStyle.isBold("Helvetica-Bold", 0f, false))
        assertTrue(FontStyle.isBold("Myriad-Semibold", 0f, false))
        assertTrue(FontStyle.isBold("Helvetica-Black", 0f, false))
        assertTrue(FontStyle.isBold("TimesNewRomanPS-BoldItalicMT", 0f, false))
        assertTrue(FontStyle.isBold("CMBX12", 0f, false))
        assertFalse(FontStyle.isBold("Times-Roman", 0f, false))
        assertFalse(FontStyle.isBold("Helvetica-Oblique", 0f, false))
        assertFalse(FontStyle.isBold(null, 0f, false))
    }

    @Test
    fun theFontsOfLatexPapersAreRecognised() {
        // Real names found in arXiv papers: Nimbus calls its bold "Medi", Linux Libertine and Biolinum end theirs with "TB".
        assertTrue(FontStyle.isBold("RCUMTF+NimbusRomNo9L-Medi", 0f, false))
        assertTrue(FontStyle.isBold("TVTMCE+NimbusRomNo9L-MediItal", 0f, false))
        assertTrue(FontStyle.isItalic("TVTMCE+NimbusRomNo9L-MediItal", 0f, false))
        assertTrue(FontStyle.isBold("TWSRCX+LinLibertineTB", 0f, false))
        assertTrue(FontStyle.isBold("BJOPBO+LinBiolinumTB", 0f, false))
        assertTrue(FontStyle.isItalic("HIUEZT+LinLibertineTI", 0f, false))
        assertTrue(FontStyle.isItalic("IDYHCE+NimbusRomNo9L-ReguItal", 0f, false))
        assertFalse(FontStyle.isBold("AECCXO+NimbusRomNo9L-Regu", 0f, false))
        assertFalse(FontStyle.isBold("DTOTPB+LinLibertineT", 0f, false))
        assertFalse(FontStyle.isItalic("DTOTPB+LinLibertineT", 0f, false))
        assertFalse(FontStyle.isItalic("AECCXO+NimbusRomNo9L-Regu", 0f, false))
        // "Medium" is a weight between regular and bold, "Digital" is not a slant.
        assertFalse(FontStyle.isBold("Roboto-Medium", 500f, false))
        assertFalse(FontStyle.isItalic("Digital", 0f, false))
    }

    @Test
    fun fixedWidthFontsOfListingsAreRecognised() {
        // Fixed-width faces as PDF files name them, with and without the six-letter tag of an embedded subset.
        assertTrue(FontStyle.isMonospace("ABCDEF+UbuntuMono-Regular", false))
        assertTrue(FontStyle.isMonospace("ABCDEF+UbuntuMono-Bold", false))
        assertTrue(FontStyle.isMonospace("ABCDEF+TheSansMonoConSemiLight", false))
        assertTrue(FontStyle.isMonospace("ABCDEF+SFTT1000", false))
        assertTrue(FontStyle.isMonospace("CourierNewPSMT", false))
        assertTrue(FontStyle.isMonospace("CMTT10", false))
        assertTrue(FontStyle.isMonospace("LMMono10-Regular", false))
        // The Courier of older LaTeX books.
        assertTrue(FontStyle.isMonospace("ABCDEF+NimbusMonL-Regu", false))
        assertFalse(FontStyle.isMonospace("AECCXO+NimbusRomNo9L-Regu", false))
        assertFalse(FontStyle.isMonospace("NimbusSanL-Regu", false))
        assertTrue(FontStyle.isMonospace("Consolas", false))
        assertTrue(FontStyle.isMonospace("ABCDEF+Menlo-Regular", false))
        assertTrue(FontStyle.isMonospace("DejaVu Sans Mono", false))
        // The font says it itself, whatever it is called.
        assertTrue(FontStyle.isMonospace("F12", true))
        assertFalse(FontStyle.isMonospace("ABCDEF+MinionPro-Regular", false))
        assertFalse(FontStyle.isMonospace("ABCDEF+URWPalladioL-Roma", false))
        // CM-Super and EC call their italic typewriter "it" and their text italic "ti".
        assertTrue(FontStyle.isMonospace("ABCDEF+SFIT1000", false))
        assertTrue(FontStyle.isMonospace("CMSLTT10", false))
        assertFalse(FontStyle.isMonospace("ABCDEF+SFTI1000", false))
        assertFalse(FontStyle.isMonospace("ABCDEF+SFRM1000", false))
        // "TT2" is the name some programs give any embedded font: it says nothing about its width.
        assertFalse(FontStyle.isMonospace("TT2", false))
        assertFalse(FontStyle.isMonospace("ABCDEF+TT1", false))
        assertFalse(FontStyle.isMonospace("F1TT3", false))
        // The invisible text an OCR tool lays over a scan claims a fixed pitch; it is the text of the page.
        assertFalse(FontStyle.isMonospace("GlyphLessFont", true))
        assertFalse(FontStyle.isMonospace("ABCDEF+GlyphLessFont", true))
        assertFalse(FontStyle.isMonospace("HiddenHorzOCR", true))
        assertFalse(FontStyle.isMonospace("CMR10", false))
        assertFalse(FontStyle.isMonospace("CMTI10", false))
        // "Monotype" is a foundry, not a width.
        assertFalse(FontStyle.isMonospace("MonotypeCorsiva", false))
        assertFalse(FontStyle.isMonospace("ArialMT", false))
        assertFalse(FontStyle.isMonospace(null, false))
    }

    @Test
    fun boldIsToldFromTheDescriptor() {
        assertTrue(FontStyle.isBold("Unknown", 700f, false))
        assertTrue(FontStyle.isBold("Unknown", 600f, false))
        assertFalse(FontStyle.isBold("Unknown", 400f, false))
        assertTrue(FontStyle.isBold("Unknown", 0f, true))
    }

    @Test
    fun italicIsToldFromTheFontName() {
        assertTrue(FontStyle.isItalic("Times-Italic", 0f, false))
        assertTrue(FontStyle.isItalic("Helvetica-Oblique", 0f, false))
        assertTrue(FontStyle.isItalic("ABCDEF+Garamond-Italic", 0f, false))
        assertTrue(FontStyle.isItalic("CMTI10", 0f, false))
        assertTrue(FontStyle.isItalic("MinionPro-It", 0f, false))
        assertFalse(FontStyle.isItalic("Times-Roman", 0f, false))
        assertFalse(FontStyle.isItalic("DigitalSans", 0f, false))
        assertFalse(FontStyle.isItalic(null, 0f, false))
    }

    @Test
    fun italicIsToldFromTheDescriptor() {
        assertTrue(FontStyle.isItalic("Unknown", -12f, false))
        assertTrue(FontStyle.isItalic("Unknown", 0f, true))
        assertFalse(FontStyle.isItalic("Unknown", 0f, false))
    }

    @Test
    fun aLineIsCleaned() {
        assertEquals("ofﬁce".replace("ﬁ", "fi"), LineText.clean("ofﬁce"))
        assertEquals("difficile", LineText.clean("diﬃcile"))
        assertEquals("deux mots", LineText.clean("  deux \t  mots \n"))
        assertEquals("a b", LineText.clean("a\u0000b"))
        assertEquals("pro-", LineText.clean("pro­"))
        assertEquals("inutile", LineText.clean("inu­tile"))
        assertEquals("", LineText.clean("  \n "))
    }
}
