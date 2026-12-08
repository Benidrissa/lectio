package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.text.Words
import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared reading of a text: what an honest answer must never lose to the way it is typed (accents, formulas, figures). */
class TextKitTest {
    private val fr = "fr"

    private fun decomposed(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)

    /** The rule of matching: every key of [expected] has one of its forms among everything [typed] says. */
    private fun found(expected: String, typed: String): Boolean {
        val wanted = TextKit.keyForms(expected, fr).values
        val said = TextKit.saidForms(typed, fr)
        return wanted.isNotEmpty() && wanted.all { forms -> forms.any { it in said } }
    }

    // ---- plain ----

    @Test
    fun plainComposesAccentsWrittenAsALetterAndAMark() {
        val composed = "café à Paris"
        val taken = decomposed(composed)
        assertNotEquals(composed, taken)
        assertEquals(composed, TextKit.plain(taken))
    }

    @Test
    fun plainTurnsSuperscriptsAndSubscriptsIntoPlainFigures() {
        assertEquals("x0123456789", TextKit.plain("x⁰¹²³⁴⁵⁶⁷⁸⁹"))
        assertEquals("y0123456789", TextKit.plain("y₀₁₂₃₄₅₆₇₈₉"))
        assertEquals("CO2", TextKit.plain("CO₂"))
        assertEquals("H2O", TextKit.plain("H₂O"))
        assertEquals("m2", TextKit.plain("m²"))
    }

    @Test
    fun plainJoinsAGroupOfThousandsSetApartByAnySpace() {
        assertEquals("150000", TextKit.plain("150 000"))
        assertEquals("150000", TextKit.plain("150 000"))
        assertEquals("150000", TextKit.plain("150 000"))
        assertEquals("1000000", TextKit.plain("1 000 000"))
        assertEquals("En 1914, 150000 morts", TextKit.plain("En 1914, 150 000 morts"))
    }

    @Test
    fun plainKeepsANumberOfFourDigitsApartFromTheNumberThatFollows() {
        assertEquals("1914 150000", TextKit.plain("1914 150 000"))
    }

    @Test
    fun plainLeavesAlonePiecesThatAreNotGroupsOfThousands() {
        assertEquals("12345 678", TextKit.plain("12345 678"))
        assertEquals("1 0000", TextKit.plain("1 0000"))
        assertEquals("3 mots", TextKit.plain("3 mots"))
    }

    // ---- tokens, number, words ----

    @Test
    fun tokensOfADecomposedTextAreThoseOfTheComposedOne() {
        val composed = TextKit.tokens("à Paris")
        assertEquals(listOf("à", "paris"), composed)
        assertEquals(composed, TextKit.tokens(decomposed("à Paris")))
    }

    @Test
    fun tokensReadAGroupOfThousandsAsOneWord() {
        assertEquals(listOf("150000", "morts"), TextKit.tokens("150 000 morts"))
    }

    @Test
    fun aNumberIsTheSameWhateverItsSeparators() {
        assertEquals("1000", TextKit.number("1.000"))
        assertEquals("1000", TextKit.number("1,000"))
        assertEquals("1000", TextKit.number("1000"))
        assertEquals("1000000", TextKit.number("1.000.000"))
        assertEquals("3.5", TextKit.number("3,5"))
        assertEquals("0.54", TextKit.number("0,54"))
    }

    @Test
    fun aFigureGluedToLettersLosesItsAccents() {
        assertEquals("1ere", TextKit.number("1ère"))
        assertEquals("1ere", TextKit.number("1ere"))
        assertEquals("1ere", TextKit.number(decomposed("1ère")))
    }

    @Test
    fun wordsCutElisionsAndFoldAccents() {
        assertEquals(listOf("l", "idee"), TextKit.words("L'idée"))
        assertEquals(listOf("ete", "a", "3.5", "km"), TextKit.words("Été, à 3,5 km"))
        assertEquals(listOf("peut", "etre"), TextKit.words("peut-être"))
    }

    @Test
    fun wordsOfAFormulaGiveItsPlainFigures() {
        assertEquals(listOf("co2"), TextKit.words("CO₂"))
        assertEquals(listOf("co2"), TextKit.words("CO2"))
    }

    @Test
    fun wordsOfADecomposedTextAreThoseOfTheComposedOne() {
        assertEquals(TextKit.words("après la guerre"), TextKit.words(decomposed("après la guerre")))
        assertEquals(listOf("apres", "la", "guerre"), TextKit.words(decomposed("après la guerre")))
    }

    // ---- keys ----

    @Test
    fun keysKeepContentWordsOnceAndNumbersInOrderOfFirstAppearance() {
        val keys = TextKit.keys("Le Chat et la souris. À 1914, 150 000 chat et chat", fr)
        assertEquals(listOf(Words.stem("chat", fr), Words.stem("souris", fr), "1914", "150000"), keys)
    }

    @Test
    fun keysDropStopWordsAndSingleLetters() {
        assertTrue(TextKit.keys("le la de et", fr).isEmpty())
        assertTrue(TextKit.keys("B x y", fr).isEmpty())
        // "L'ete" is a little word and a letter: nothing to look for.
        assertTrue(TextKit.keys("L'été", fr).isEmpty())
    }

    @Test
    fun aDecomposedAccentedLetterIsNoKey() {
        assertEquals(listOf(Words.stem("paris", fr)), TextKit.keys(decomposed("à Paris"), fr))
        assertEquals(listOf(Words.stem("guerre", fr)), TextKit.keys(decomposed("après la guerre"), fr))
    }

    @Test
    fun aNumberGluedToLettersIsOneKeyWithoutAccents() {
        assertEquals(listOf("1ere", Words.stem("guerre", fr)), TextKit.keys("1ère guerre", fr))
    }

    // ---- keyForms ----

    @Test
    fun aKeyAnswersToTheStemOfTheWordAsWrittenAndWithoutItsAccents() {
        val forms = TextKit.keyForms("durée", fr)
        assertEquals(listOf(Words.stem("durée", fr)), forms.keys.toList())
        val all = forms.values.single()
        assertTrue(Words.stem("durée", fr) in all)
        assertTrue(Words.stem("duree", fr) in all)
    }

    @Test
    fun aFeminineOrPluralWithoutAccentsMeetsItsMasculine() {
        assertTrue(Words.stem("dernier", fr) in TextKit.keyForms("derniere", fr).values.single())
        assertTrue(Words.stem("fonde", fr) in TextKit.keyForms("fondees", fr).values.single())
        assertTrue(Words.stem("fonde", fr) in TextKit.keyForms("fondées", fr).values.single())
    }

    @Test
    fun aWordOfThreeLettersHasNoBareForm() {
        // "bus" without its "s" would be "bu": a word that short has no ending to take off.
        assertEquals(mapOf("bus" to setOf("bus", "=bus")), TextKit.keyForms("bus", fr))
    }

    @Test
    fun aNumberHasOneForm() {
        assertEquals(mapOf("1914" to setOf("1914")), TextKit.keyForms("1914", fr))
        assertEquals(mapOf("1ere" to setOf("1ere")), TextKit.keyForms("1ère", fr))
        assertEquals(mapOf("150000" to setOf("150000")), TextKit.keyForms("150 000", fr))
    }

    // ---- saidForms ----

    @Test
    fun saidFormsKeepTheLittleWordsToo() {
        // A little word speaks under its exact spelling only, never through a stem; the content word says its stem.
        assertEquals(setOf("=sur"), TextKit.saidForms("sur", fr))
        assertTrue("sur" in TextKit.saidForms("sûr", fr))
        assertEquals(emptySet<String>(), TextKit.saidForms("sur", fr, littleWords = false))
        assertEquals(setOf("=le"), TextKit.saidForms("le", fr))
    }

    @Test
    fun aFigureGluedToLettersSaysBothPieces() {
        val said = TextKit.saidForms("10km", fr)
        assertTrue("10km" in said)
        assertTrue("10" in said)
        assertTrue("km" in said)
    }

    @Test
    fun aFigureAndAWordNextToEachOtherSayThemGlued() {
        assertTrue("10km" in TextKit.saidForms("10 km", fr))
        assertTrue("b12" in TextKit.saidForms("B 12", fr))
        assertTrue("utf8" in TextKit.saidForms("UTF 8", fr))
    }

    @Test
    fun aHyphenatedFormulaSaysItsPiecesAndItsGluedForm() {
        val said = TextKit.saidForms("UTF-8", fr)
        assertTrue("utf8" in said)
        assertTrue("utf" in said)
        assertTrue("8" in said)
    }

    @Test
    fun aFormulaSaysItsFigures() {
        val said = TextKit.saidForms("h2o", fr)
        assertTrue("h2o" in said)
        assertTrue("2" in said)
        assertEquals(setOf("h2o", "2"), said)
    }

    @Test
    fun twoWordsOrTwoFiguresAreNotGlued() {
        assertFalse("chatnoir" in TextKit.saidForms("chat noir", fr))
        assertFalse("1020" in TextKit.saidForms("10 20", fr))
    }

    @Test
    fun aGroupOfThousandsIsOneNumberInWhatIsSaid() {
        val said = TextKit.saidForms("1914 150 000", fr)
        assertTrue("1914" in said)
        assertTrue("150000" in said)
    }

    // ---- the rule of matching, on pairs ----

    @Test
    fun anAnswerWithADecomposedAccentIsFoundWithOrWithoutAccents() {
        val expected = decomposed("à Paris")
        assertTrue(found(expected, "à Paris"))
        assertTrue(found(expected, "a paris"))
        val after = decomposed("après la guerre")
        assertTrue(found(after, "après la guerre"))
        assertTrue(found(after, "apres la guerre"))
    }

    @Test
    fun anOrdinalIsFoundWithoutItsAccent() {
        assertTrue(found("1ère guerre mondiale", "1ere guerre mondiale"))
        assertTrue(found("1ère", "1ere"))
        assertTrue(found("1ere", "1ère"))
    }

    @Test
    fun aFeminineOrPluralTypedWithoutAccentsIsFound() {
        assertTrue(found("dernier", "derniere"))
        assertTrue(found("dernier", "dernière"))
        assertTrue(found("fondé", "fondee"))
        assertTrue(found("fondé", "fondees"))
    }

    @Test
    fun aContentWordWhoseUnaccentedSpellingIsALittleWordIsFound() {
        assertTrue(found("Sûr", "sur"))
        assertTrue(found("maïs", "mais"))
    }

    @Test
    fun anElidedLittleWordLeavesNothingToFindButTheSameWordsOnBothSides() {
        assertEquals(listOf("l", "ete"), TextKit.words("L'été"))
        assertEquals(listOf("l", "ete"), TextKit.words("l'ete"))
        assertEquals(listOf("ete"), TextKit.words("été"))
        assertEquals(listOf("ete"), TextKit.words("ete"))
    }

    @Test
    fun aFigureAndItsUnitAreFoundGluedOrApart() {
        assertTrue(found("10 km", "10km"))
        assertTrue(found("10km", "10 km"))
        assertTrue(found("10 km", "10 km"))
    }

    @Test
    fun aGluedFigureIsNotFoundByItsUnitOrItsFigureAlone() {
        assertFalse(found("10km", "km"))
        assertFalse(found("10km", "10"))
        assertFalse(found("10 km", "km"))
    }

    @Test
    fun aLetterAndAFigureAreFoundGluedOrApart() {
        assertTrue(found("B12", "B 12"))
        assertTrue(found("B 12", "B12"))
        assertTrue(found("vitamine B 12", "la vitamine B12"))
    }

    @Test
    fun aHyphenatedFormulaIsFoundWithAndWithoutItsHyphen() {
        assertTrue(found("UTF-8", "UTF8"))
        assertTrue(found("UTF8", "UTF-8"))
        assertTrue(found("UTF-8", "UTF 8"))
        assertFalse(found("UTF-8", "8"))
    }

    @Test
    fun aFormulaIsFoundTypedWithPlainFigures() {
        assertTrue(found("CO₂", "CO2"))
        assertTrue(found("H₂O", "H2O"))
        assertTrue(found("CO2", "CO₂"))
    }

    @Test
    fun aNumberWithItsThousandsIsFoundWithOrWithoutTheSpaces() {
        assertTrue(found("En 1914, 150 000 morts", "en 1914 150 000 morts"))
        assertTrue(found("En 1914, 150 000 morts", "en 1914 150000 morts"))
        assertTrue(found("En 1914, 150 000 morts", "en 1914, 150 000 morts"))
        assertFalse(found("En 1914, 150 000 morts", "en 1914 150 morts"))
    }

    @Test
    fun theWordsOfTheQuestionDoNotPreventTheAnswerFromBeingFound() {
        assertTrue(found("Paris", "La capitale de la France est Paris, sur la Seine"))
        assertFalse(found("Paris", "Londres Rome Madrid"))
    }

    // ---- hash ----

    @Test
    fun aTextWithAndWithoutAccentsOnAFigureGivesTheSameHash() {
        assertEquals(TextKit.hash("1ère"), TextKit.hash("1ere"))
        assertNotEquals(0L, TextKit.hash("1ere"))
    }

    @Test
    fun aComposedAndADecomposedTextGiveTheSameHash() {
        assertEquals(TextKit.hash("après la guerre"), TextKit.hash(decomposed("après la guerre")))
    }

    @Test
    fun theHashIgnoresCaseAndPunctuationButNotOrder() {
        assertEquals(TextKit.hash("le chat noir"), TextKit.hash("Le chat, NOIR !"))
        assertNotEquals(TextKit.hash("le chat noir"), TextKit.hash("noir chat le"))
    }

    @Test
    fun aTextWithoutWordsHasHashZero() {
        assertEquals(0L, TextKit.hash(""))
        assertEquals(0L, TextKit.hash(" ... !"))
    }

    // ---- the small helpers ----

    @Test
    fun aKeyIsANumberWhenItHoldsAFigure() {
        assertTrue(TextKit.isNumber("1914"))
        assertTrue(TextKit.isNumber("1ere"))
        assertFalse(TextKit.isNumber("paris"))
    }

    @Test
    fun aFunctionWordIsAStopWordOfTheLanguage() {
        assertTrue(TextKit.isFunctionWord("le", fr))
        assertFalse(TextKit.isFunctionWord("chat", fr))
    }

    @Test
    fun commonInOrderIsTheLongestRunSharedInTheSameOrder() {
        assertEquals(2, TextKit.commonInOrder(listOf("a", "b", "c"), listOf("a", "c")))
        assertEquals(1, TextKit.commonInOrder(listOf("a", "b"), listOf("b", "a")))
        assertEquals(0, TextKit.commonInOrder(emptyList(), listOf("a")))
    }

    @Test
    fun roundHalfUpGoesUpOnTheHalf() {
        assertEquals(8, TextKit.roundHalfUp(7.5f))
        assertEquals(7, TextKit.roundHalfUp(7.49f))
        assertEquals(8, TextKit.roundHalfUp(7.4999995f))
        assertEquals(1, TextKit.roundHalfUp(0.5f))
    }
    // ---- found by the review of this round ----

    @Test
    fun aDecimalGluedToItsUnitKeepsItsMark() {
        assertEquals("3.5kg", TextKit.number("3,5kg"))
        assertEquals("1ere", TextKit.number("1ère"))
        assertTrue(found("3,5kg", "3,5 kg"))
        assertTrue(found("3,5kg", "3.5 kg"))
        assertTrue(found("3,5 kg", "3,5kg"))
        // The mark is not lost on the way: 35 kg is not 3,5 kg, and 25 m is not 2.5 m.
        assertFalse(found("3,5kg", "35kg"))
        assertFalse(found("2.5m", "25 m"))
    }

    @Test
    fun withBothSeparatorsTheLastOneIsTheDecimalMark() {
        assertEquals("1234.56", TextKit.number("1,234.56"))
        assertEquals("1234.56", TextKit.number("1.234,56"))
        assertTrue(found("1,234.56", "1234.56"))
        assertTrue(found("1.234,56", "1234,56"))
    }

    @Test
    fun aLittleWordTypedWithoutItsAccentIsStillALittleWord() {
        // Every word named in the kit is a little word of the app's own list.
        for (word in TextKit.accentedLittleWords) assertTrue(word, Words.isStopword(word, "fr"))
        assertTrue(TextKit.isFunctionWord("après", "fr"))
        assertTrue(TextKit.isFunctionWord("apres", "fr"))
        assertTrue(TextKit.isFunctionWord("tres", "fr"))
        assertFalse(TextKit.isFunctionWord("apres", "en"))
        assertFalse(TextKit.isFunctionWord("guerre", "fr"))
        assertEquals(TextKit.keys("après la guerre", "fr"), TextKit.keys("apres la guerre", "fr"))
        assertEquals(1, TextKit.keys("apres la guerre", "fr").size)
    }
    // ---- third round ----

    @Test
    fun aLittleWordNeverSpeaksThroughAStem() {
        // "par" is a little word: it is not "Paris", whatever the stems say; nor is "entre" the word "entrée".
        assertFalse(found("Paris", "par"))
        assertFalse(found("Paris", "Lyon, par exemple"))
        assertFalse(found("entrée", "entre"))
        assertTrue(found("Paris", "paris"))
        assertTrue(found("entrée", "entree"))
    }

    @Test
    fun aRaisedFigureAfterANumberIsAPowerNotOneMoreDigit() {
        assertEquals("10^6", TextKit.plain("10⁶"))
        assertEquals("10^23", TextKit.plain("10²³"))
        assertEquals("m2", TextKit.plain("m²"))
        assertEquals("x2", TextKit.plain("x²"))
        assertEquals(listOf("10", "6"), TextKit.tokens("10⁶"))
        assertTrue(found("10⁶", "10^6"))
        assertTrue(found("10⁶", "10 puissance 6"))
        assertFalse(found("10⁶", "106"))
        assertTrue(found("6,02 × 10²³", "6,02 x 10^23"))
    }

    @Test
    fun aFigureGluedToLettersCountsAsItsPieces() {
        assertEquals(2, TextKit.termCount("10km"))
        assertEquals(2, TextKit.termCount("10 km"))
        assertEquals(2, TextKit.termCount("3,5kg"))
        assertEquals(2, TextKit.termCount("2GB"))
        assertEquals(1, TextKit.termCount("Paris"))
        assertEquals(3, TextKit.termCount("la vitamine C"))
        assertEquals(0, TextKit.termCount(" ... "))
    }

    @Test
    fun theFinalLetterOfAnEnglishWordIsNotTakenOff() {
        assertEquals(setOf(Words.stem("state", "en"), "=state"), TextKit.keyForms("state", "en").values.single())
        assertTrue(Words.stem("dernier", "fr") in TextKit.keyForms("derniere", "fr").values.single())
    }
    @Test
    fun aDocumentOfUnknownLanguageStillBringsSingularAndPluralTogether() {
        // No stemmer for a language that is not known: the form without the final e, s or es is what makes them meet.
        for (language in listOf("und", "")) {
            val wanted = TextKit.keyForms("souvenir", language).values.single()
            assertTrue(TextKit.saidForms("souvenirs", language).any { it in wanted })
            val plural = TextKit.keyForms("les grandes villes", language).values
            val said = TextKit.saidForms("grande ville", language)
            assertTrue(plural.all { forms -> forms.any { it in said } })
        }
        // English keeps its endings.
        assertEquals(setOf(Words.stem("state", "en"), "=state"), TextKit.keyForms("state", "en").values.single())
    }
}
