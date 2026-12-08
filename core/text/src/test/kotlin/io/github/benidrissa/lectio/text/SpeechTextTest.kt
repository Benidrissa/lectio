package io.github.benidrissa.lectio.text

import io.github.benidrissa.lectio.model.PronunciationEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    private fun fr(text: String, dictionary: List<PronunciationEntry> = emptyList()) = SpeechText.spoken(text, "fr", dictionary)

    private fun en(text: String, dictionary: List<PronunciationEntry> = emptyList()) = SpeechText.spoken(text, "en", dictionary)

    @Test fun bracketedReferencesAreDropped() {
        assertEquals("Le survol aide à retenir.", fr("Le survol aide à retenir [12]."))
        assertEquals("Les études montrent un effet.", fr("Les études montrent un effet [3–5]."))
        assertEquals("Un effet modéré apparaît.", fr("Un effet modéré [1, 2] apparaît."))
        assertEquals("Un effet apparaît.", fr("Un effet [1-3, 7] apparaît."))
        assertEquals("See the results.", en("See the results [12][13]."))
    }

    @Test fun superscriptNotesAreDropped() {
        assertEquals("Un résultat important.", fr("Un résultat¹ important²."))
    }

    @Test fun etAlIsSpelledOutInTheRightLanguage() {
        assertEquals("Selon Duggan et collaborateurs (2009), le survol aide.", fr("Selon Duggan et al. (2009), le survol aide."))
        assertEquals("According to Duggan and colleagues (2009), skimming helps.", en("According to Duggan et al. (2009), skimming helps."))
    }

    @Test fun etAlAtTheEndOfASentenceKeepsItsStop() {
        assertEquals("Ce résultat vient de Pan et collaborateurs. Il est récent.", fr("Ce résultat vient de Pan et al. Il est récent."))
        assertEquals("Il a cité Pan et collaborateurs.", fr("Il a cité Pan et al."))
    }

    @Test fun pagesAndFigures() {
        assertEquals("Voir page 12 et pages 15–18, figure 3, tableau 2, chapitre 4, volume 2.", fr("Voir p. 12 et pp. 15–18, fig. 3, tab. 2, chap. 4, vol. 2."))
        assertEquals("See page 12 and pages 15–18, figure 3, table 2, chapter 4, volume 2.", en("See p. 12 and pp. 15–18, fig. 3, tab. 2, chap. 4, vol. 2."))
    }

    @Test fun otherFrenchAbbreviations() {
        assertEquals("voir le rapport, c'est-à-dire la synthèse, par exemple celle-ci, et cetera.", fr("cf. le rapport, i.e. la synthèse, p. ex. celle-ci, etc."))
        assertEquals("Le dossier numéro 5 est ouvert.", fr("Le dossier n° 5 est ouvert."))
        assertEquals("Le dossier numéro 5 est ouvert.", fr("Le dossier N° 5 est ouvert."))
        assertEquals("monsieur Dupont et madame Curie, docteur Martin, professeur Durand", fr("M. Dupont et Mme Curie, Dr Martin, Pr Durand"))
        assertEquals("Chine contre Inde.", fr("Chine vs Inde."))
    }

    @Test fun initialsAreNotTakenForMonsieur() {
        assertEquals("J. M. Dupont a écrit.", fr("J. M. Dupont a écrit."))
    }

    @Test fun otherEnglishAbbreviations() {
        assertEquals("that is, for example the first one, versus the second, et cetera.", en("i.e., e.g. the first one, vs. the second, etc."))
        assertEquals("Doctor Smith and Mister Jones", en("Dr. Smith and Mr. Jones"))
        assertEquals("compare the section", en("cf. the section"))
    }

    @Test fun abbreviationsInsideWordsAreLeftAlone() {
        assertEquals("Le cap. est loin", fr("Le cap. est loin"))
        assertEquals("Le stop et le top", fr("Le stop et le top"))
        assertEquals("L'adoption", fr("L'adoption"))
    }

    @Test fun symbolsBecomeWords() {
        assertEquals("Un effet de 5 pour cent.", fr("Un effet de 5 %."))
        assertEquals("Pierre et Marie", fr("Pierre & Marie"))
        assertEquals("A mène à B", fr("A → B"))
        assertEquals("x supérieur ou égal à 3 et y inférieur ou égal à 4", fr("x ≥ 3 et y ≤ 4"))
        assertEquals("12 plus ou moins 2", fr("12 ± 2"))
        assertEquals("3 fois 4", fr("3 × 4"))
        assertEquals("g égale 0,54", fr("g = 0,54"))
        assertEquals("a environ égal à b", fr("a ≈ b"))
        assertEquals("Il fait 20 degrés Celsius.", fr("Il fait 20 °C."))
        assertEquals("It is 68 degrees Fahrenheit.", en("It is 68 °F."))
        assertEquals("5 percent and 3 times 4", en("5% & 3 × 4"))
    }

    @Test fun englishSymbols() {
        assertEquals("g equals 0.54 and x greater than or equal to 3", en("g = 0.54 and x ≥ 3"))
        assertEquals("section 3", en("§ 3"))
        assertEquals("paragraphe 3", fr("§ 3"))
    }

    @Test fun addressesAreShortened() {
        assertEquals("Voir lien vers example.com pour plus.", fr("Voir https://www.example.com/a/b?c=d#e pour plus."))
        assertEquals("Visit link to example.org.", en("Visit http://example.org/page."))
        assertEquals("Écrire à adresse électronique.", fr("Écrire à jean.dupont@example.com."))
        assertEquals("Voir lien DOI.", fr("Voir https://doi.org/10.1037/a0016995."))
        assertEquals("Source : DOI", fr("Source : doi:10.3758/s13423-023-02353-8"))
    }

    @Test fun theSignOfAFormulaShownAsAPieceOfThePageIsNotSpoken() {
        // The reader shows the formula; the voice goes on with the sentence around it.
        assertEquals("La valeur de reste positive.", SpeechText.spoken("La valeur de […] reste positive.", "fr", emptyList()))
        assertEquals("The result is or.", SpeechText.spoken("The result is […] or […].", "en", emptyList()))
    }

    @Test fun repeatedPunctuationIsCalmed() {
        assertEquals("Vraiment ?", fr("Vraiment ???"))
        assertEquals("Non !", fr("Non !!!"))
        assertEquals("Attends... et puis", fr("Attends.......... et puis"))
        assertEquals("Oui, non", fr("Oui,, non"))
        assertEquals("Fin.", fr("Fin.."))
        assertEquals("Un test", fr("Un   test"))
    }

    @Test fun dialogueDashAndTypographicMarksAreSimplified() {
        assertEquals("Tu viens ? demanda-t-il.", fr("— Tu viens ? demanda-t-il."))
        assertEquals("Il dit \"oui\" et l'idée.", fr("Il dit « oui » et l’idée."))
        assertEquals("Une pause, puis la suite", fr("Une pause — puis la suite"))
    }

    @Test fun lineBreakHyphenationIsRepaired() {
        assertEquals("une internationalisation réussie", fr("une inter-\nnationalisation réussie"))
        assertEquals("deux lignes jointes", fr("deux\nlignes\njointes"))
    }

    @Test fun dictionaryAppliesToWholeWordsIgnoringCase() {
        val dictionary = listOf(PronunciationEntry(written = "ADN", spoken = "a dé enne"))
        assertEquals("L'a dé enne et a dé enne. ADNc reste.", fr("L'ADN et adn. ADNc reste.", dictionary))
    }

    @Test fun dictionaryLongestEntryFirstAndLanguageFilter() {
        val dictionary =
            listOf(
                PronunciationEntry(written = "Pan", spoken = "pane"),
                PronunciationEntry(written = "Pan Sana", spoken = "pane saina"),
                PronunciationEntry(written = "Duggan", spoken = "Dougane", language = "en"),
                PronunciationEntry(written = "Payne", spoken = "Paine", language = "fr"),
                PronunciationEntry(written = "  ", spoken = "rien"),
            )
        assertEquals("pane saina et pane. Duggan et Paine.", fr("Pan Sana et Pan. Duggan et Payne.", dictionary))
        assertEquals("Dougane and Payne.", en("Duggan and Payne.", dictionary))
    }

    @Test fun dictionaryReplacementIsNotRewrittenBySymbolRules() {
        val dictionary = listOf(PronunciationEntry(written = "R&D", spoken = "recherche & développement p. ex."))
        assertEquals("La recherche & développement p. ex. avance.", fr("La R&D avance.", dictionary))
    }

    @Test fun dictionaryMatchesTheTypographicApostrophe() {
        val dictionary = listOf(PronunciationEntry(written = "l'IA", spoken = "l'intelligence artificielle"))
        assertEquals("Avec l'intelligence artificielle.", fr("Avec l’IA.", dictionary))
    }

    @Test fun textThatIsOnlyPunctuationBecomesEmpty() {
        assertEquals("", fr("***"))
        assertEquals("", fr("..."))
        assertEquals("", fr(" — "))
        assertEquals("", fr("[12]"))
        assertEquals("", fr("!?"))
        assertEquals("", fr(""))
        assertEquals("", en("(  )"))
    }

    @Test fun otherLanguagesOnlyGetTheGenericCleaning() {
        assertEquals("El gato [ok] y el perro.", SpeechText.spoken("El gato [ok] y el perro [3].", "es", emptyList()))
    }

    @Test fun speakableBlocks() {
        assertTrue(SpeechText.isSpeakable("Le survol aide à retenir."))
        assertTrue(SpeechText.isSpeakable("Chapitre 3"))
        assertTrue(SpeechText.isSpeakable("Résumé"))
        assertTrue(SpeechText.isSpeakable("Fig. 3 : évolution des taux"))
        assertTrue(SpeechText.isSpeakable("OK"))
    }

    @Test fun pageNumbersLoneDigitsAndDecorationsAreNotSpeakable() {
        for (text in listOf("", "   ", "12", "3", "Page 12", "page 12 sur 40", "12 / 40", "- 12 -", "— 7 —", "p. 12", "iv", "XIV", "* * *", "-----", "=====", "___", "• • •", "…", "A")) {
            assertFalse("'$text'", SpeechText.isSpeakable(text))
        }
    }

    @Test fun softHyphensAreRemovedNotTurnedIntoPauses() {
        assertEquals("une internationalisation réussie", fr("une inter\u00ADnationalisation réussie"))
        assertEquals("retenir", fr("rete\u00ADnir"))
    }

    @Test fun privateUseGlyphsAndControlCharactersAreDropped() {
        val dictionary = listOf(PronunciationEntry(written = "ADN", spoken = "a dé enne"))
        assertEquals("Le a dé enne code.", fr("Le \uE000ADN\uE001 code.", dictionary))
        assertEquals("Un mot", fr("Un\u0000 mot\u0007"))
        assertEquals("Fin", fr("\uF0B7 Fin"))
    }

    @Test fun exponentsAreSpokenNotDropped() {
        assertEquals("E égale mc au carré", fr("E = mc²"))
        assertEquals("Une surface de 12 m au carré.", fr("Une surface de 12 m²."))
        assertEquals("10 au cube mètres", fr("10³ mètres"))
        assertEquals("A surface of 3 km squared.", en("A surface of 3 km²."))
        assertEquals("x à la puissance 4", fr("x⁴"))
        // After a long word or a year it is a footnote call.
        assertEquals("Une idée importante. En 2019, tout change.", fr("Une idée importante¹. En 2019², tout change."))
    }

    @Test fun etAlWithoutItsStopIsSpelledOutToo() {
        assertEquals("Smith et collaborateurs (2010) ont montré", fr("Smith et al (2010) ont montré"))
        assertEquals("Smith and colleagues (2010) showed", en("Smith et al (2010) showed"))
    }

    @Test fun aLargeDictionaryIsFastOnManySentences() {
        val dictionary = (1..400).map { PronunciationEntry(written = "terme$it", spoken = "mot $it") }
        val start = System.nanoTime()
        var last = ""
        repeat(1_500) { last = fr("La notion de terme${it % 400 + 1} apparaît ici, voir p. 12 et fig. 3.", dictionary) }
        val elapsed = (System.nanoTime() - start) / 1_000_000
        assertEquals("La notion de mot 300 apparaît ici, voir page 12 et figure 3.", last)
        assertTrue("took $elapsed ms", elapsed < 60_000)
    }

    @Test fun wordsMadeOfRomanLettersAreNotPageNumbers() {
        assertTrue(SpeechText.isSpeakable("Dix"))
        assertTrue(SpeechText.isSpeakable("Mix"))
        assertFalse(SpeechText.isSpeakable("xiv"))
    }
}
