package io.github.benidrissa.lectio.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyTest {
    private val text =
        "Les études montrent que le survol aide à retenir les idées principales, mais pas les détails. Duggan et Payne (2009) ont testé " +
            "trois expériences avec environ 32 étudiants chacune. Dans la deuxième, le survol n'a montré aucune différence avec une " +
            "condition où l'on lisait seulement la moitié de chaque paragraphe."

    private fun found(quote: String, minShare: Float = 0.8f): String? = Fuzzy.locate(quote, text, minShare)?.let { text.substring(it) }

    @Test fun exactQuoteIsFoundWhereItIs() {
        val quote = "le survol aide à retenir les idées principales"
        val range = Fuzzy.locate(quote, text)
        assertNotNull(range)
        assertEquals(quote, text.substring(range!!))
        assertEquals(text.indexOf(quote), range.first)
    }

    @Test fun caseAndAccentsDoNotMatter() {
        assertEquals("le survol aide à retenir les idées principales", found("LE SURVOL aide a retenir les idees principales"))
    }

    @Test fun punctuationAndSpacingDoNotMatter() {
        assertEquals("Duggan et Payne (2009) ont testé", found("duggan   et payne, 2009 : ont  testé"))
        assertEquals("le survol aide à retenir", found("« le survol — aide à retenir. »"))
    }

    @Test fun typographicQuotesAndApostrophes() {
        assertEquals("le survol n'a montré aucune différence", found("le survol n’a montré aucune différence"))
        assertEquals("où l'on lisait seulement la moitié", found("où l’on lisait seulement la moitié"))
    }

    @Test fun hyphenationAtTheEndOfALine() {
        val broken = "La reconnaissance de l'inter-\nnationalisation des échanges progresse. Suite du texte ici."
        val range = Fuzzy.locate("l'internationalisation des échanges progresse", broken)
        assertNotNull(range)
        assertTrue(broken.substring(range!!).startsWith("l'inter-"))
        assertTrue(broken.substring(range).endsWith("progresse"))
        assertEquals("peut-être demain", broken.let { Fuzzy.locate("peut être demain", "On verra peut-être demain matin")?.let { r -> "On verra peut-être demain matin".substring(r) } })
        assertNotNull(Fuzzy.locate("la reconnaissance de linternationalisation des échanges", broken))
    }

    @Test fun softHyphensAreIgnored() {
        val soft = "Le survol aide à rete­nir les idées principales."
        assertNotNull(Fuzzy.locate("aide à retenir les idées", soft))
    }

    @Test fun aFewChangedWordsAreTolerated() {
        assertEquals(
            "Duggan et Payne (2009) ont testé trois expériences",
            found("Duggan et Payne (2009) ont testé quatre expériences"),
        )
        assertEquals(
            "le survol aide à retenir les idées principales, mais pas les détails",
            found("le survol aiderait à retenir les idées principales mais pas les détails"),
        )
        assertEquals(
            "le survol n'a montré aucune différence avec une condition",
            found("le survol n'a montré aucune différence entre une condition"),
        )
    }

    @Test fun missingAndExtraWordsAreTolerated() {
        assertEquals("Duggan et Payne (2009) ont testé trois expériences avec environ 32 étudiants chacune", found("Duggan et Payne ont testé trois expériences avec environ 32 étudiants chacune"))
        assertNotNull(found("Duggan et Payne (2009) ont aussi testé trois expériences avec environ 32 étudiants chacune"))
    }

    @Test fun anInventedQuoteIsNotFound() {
        assertNull(found("la lecture audio est équivalente à la lecture visuelle"))
        assertNull(found("Les pré-questions améliorent la rétention de toute l'information du document"))
        assertNull(found("le rappel libre est la technique la plus efficace pour mémoriser"))
    }

    @Test fun aQuoteMadeOnlyOfCommonWordsInTheRightOrderIsNotFound() {
        assertNull(found("les que le à les mais pas les de ont avec"))
    }

    @Test fun aQuoteWithTheRightWordsInTheWrongOrderIsNotFound() {
        assertNull(found("principales idées les retenir à aide survol le que montrent études les"))
    }

    @Test fun halfOfTheWordsIsNotEnough() {
        val quote = "le survol aide à retenir les idées pourtant aucun chiffre récent"
        assertNull(found(quote))
        assertNotNull(found(quote, minShare = 0.5f))
    }

    @Test fun shortQuotesMustMatchWhole() {
        assertNotNull(Fuzzy.locate("les idées", text))
        assertNull(Fuzzy.locate("les idées perdues", text.substring(0, 120)))
        assertNull(found("survol rapide"))
    }

    @Test fun foldedMatchesStartAndEndOnWholeWords() {
        assertNotNull(Fuzzy.locate("ete chaud", "Un été chaud"))
        assertNull(Fuzzy.locate("tes chauds", "Les étés chauds"))
        assertNull(Fuzzy.locate("les ete", "Les étés chauds"))
    }

    @Test fun emptyInputs() {
        assertNull(Fuzzy.locate("", text))
        assertNull(Fuzzy.locate("   ", text))
        assertNull(Fuzzy.locate("survol", ""))
        assertNull(Fuzzy.locate("!!! ???", text))
    }

    @Test fun theFirstOccurrenceWins() {
        val twice = "Le survol aide beaucoup. Puis encore. Le survol aide beaucoup. Fin."
        assertEquals(0, Fuzzy.locate("le survol aide beaucoup", twice)!!.first)
    }

    @Test fun rangesAreInTheOriginalText() {
        val padded = "   Début ÉTUDES  — « Retient »  l’idée   et la suite."
        val range = Fuzzy.locate("etudes retient l'idee", padded)
        assertNotNull(range)
        assertEquals("ÉTUDES  — « Retient »  l’idée", padded.substring(range!!))
    }

    @Test fun coverageIsTheShareOfReferenceStemsFound() {
        assertEquals(1f, Fuzzy.coverage("le survol aide", "Le survol aide à retenir", "fr"), 0.001f)
        assertEquals(0.5f, Fuzzy.coverage("survol mémoire", "Le survol est utile", "fr"), 0.001f)
        assertEquals(0f, Fuzzy.coverage("survol", "rien à voir", "fr"), 0.001f)
        assertEquals(0f, Fuzzy.coverage("le la les", "survol", "fr"), 0.001f)
        assertEquals(1f, Fuzzy.coverage("Les études", "Une étude", "fr"), 0.001f)
        assertEquals(1f, Fuzzy.coverage("studies show", "The study shows", "en"), 0.001f)
    }

    @Test fun ligaturesOfPdfTextMatchTheirLetters() {
        val pdf = "Le \uFB01nal de la \uFB02uctuation e\uFB03cace est di\uFB00\u00E9rent."
        val range = Fuzzy.locate("final de la fluctuation efficace est différent", pdf)
        assertNotNull(range)
        assertTrue(pdf.substring(range!!).startsWith("\uFB01nal"))
        assertNotNull(Fuzzy.locate("Le \uFB01nal de la \uFB02uctuation", "Le final de la fluctuation est la"))
    }

    @Test fun twoThreadsSearchingDifferentTextsNeverGetEachOthersRanges() {
        val a = "Alpha beta gamma delta epsilon zeta. " + "Le survol aide à retenir les idées principales du texte."
        val b = "Un préambule bien plus long que l'autre texte, pour décaler les positions. " + "Le survol aide à retenir les idées principales du texte."
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val threads =
            listOf(a, b).map { source ->
                Thread {
                    repeat(3_000) {
                        val range = Fuzzy.locate("le SURVOL aide à retenir les idees principales", source)
                        if (range == null || !source.substring(range).equals("Le survol aide à retenir les idées principales", ignoreCase = true)) failures.incrementAndGet()
                    }
                }
            }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(0, failures.get())
    }

    @Test fun aShortQuoteInsideALongerWordIsNotThere() {
        assertNull(Fuzzy.locate("ses", "Il faut tenir compte des dépenses."))
        assertNull(Fuzzy.locate("SES", "Il faut tenir compte des dépenses."))
        assertNotNull(Fuzzy.locate("ses", "Il a perdu ses clés."))
        assertEquals(11 until 14, Fuzzy.locate("ses", "Il a perdu ses clés, ses papiers."))
        assertNotNull(Fuzzy.locate("tenir compte des dépe", "Il faut tenir compte des dépenses."))
    }
}
