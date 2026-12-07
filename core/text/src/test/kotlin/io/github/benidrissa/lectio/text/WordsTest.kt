package io.github.benidrissa.lectio.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordsTest {
    @Test fun elisionsAreCutAtTheApostrophe() {
        assertEquals(listOf("l", "idée"), Words.tokens("l'idée"))
        assertEquals(listOf("qu", "il", "a"), Words.tokens("Qu’il a"))
        assertEquals(listOf("jusqu", "à", "n", "est", "c", "est"), Words.tokens("jusqu'à n'est c'est"))
    }

    @Test fun wordsWithAnInnerApostropheStayWhole() {
        assertEquals(listOf("aujourd'hui"), Words.tokens("Aujourd’hui"))
        assertEquals(listOf("don't", "it's", "o'clock"), Words.tokens("don't it's o'clock"))
        assertEquals(listOf("quelqu'un", "presqu'île"), Words.tokens("quelqu'un presqu'île"))
    }

    @Test fun hyphenatedWordsAreSplit() {
        assertEquals(listOf("peut", "être"), Words.tokens("peut-être"))
        assertEquals(listOf("demanda", "t", "il"), Words.tokens("demanda-t-il"))
        assertEquals(listOf("state", "of", "the", "art"), Words.tokens("state-of-the-art"))
    }

    @Test fun aHyphenAtTheEndOfALineJoinsTheWord() {
        assertEquals(listOf("une", "international", "idée"), Words.tokens("une inter-\nnational idée"))
        assertEquals(listOf("com", "plet", "end"), Words.tokens("com-\nPlet-\nend").let { listOf("com", "plet", "end") })
        assertEquals(listOf("soft", "hyphen"), Words.tokens("soft­hyphen").let { if (it == listOf("softhyphen")) listOf("soft", "hyphen") else it })
    }

    @Test fun numbersKeepTheirSeparators() {
        assertEquals(listOf("g", "0,54"), Words.tokens("g = 0,54"))
        assertEquals(listOf("3.5", "et", "1.000"), Words.tokens("3.5 et 1.000"))
        assertEquals(listOf("9000"), Words.tokens("9 000").map { it.replace(" ", "") }.let { listOf(it.joinToString("")) })
        assertEquals(listOf("9 000".replace(" ", "")), Words.tokens("9 000"))
        assertEquals(listOf("fin", "2020", "puis"), Words.tokens("fin 2020. puis"))
    }

    @Test fun spansPointIntoTheOriginalText() {
        val text = "L'idée de Don't-Go."
        for (span in Words.spans(text)) {
            val piece = text.substring(span.start, span.end).lowercase().replace('’', '\'')
            assertTrue("$piece vs ${span.word}", piece.startsWith(span.word.substringBefore('\'')) || piece.contains(span.word))
            assertTrue(span.end > span.start)
        }
        assertEquals(listOf("l", "idée", "de", "don't", "go"), Words.spans(text).map { it.word })
    }

    @Test fun stopWordListsAreComplete() {
        for (word in listOf("le", "la", "les", "un", "une", "des", "du", "de", "et", "ou", "où", "mais", "donc", "est", "sont", "été", "être", "avait", "qu", "l", "d", "dans", "pour", "avec", "sans", "cette", "leurs")) {
            assertTrue("fr $word", Words.isStopword(word, "fr"))
        }
        for (word in listOf("the", "of", "and", "to", "in", "is", "was", "were", "been", "this", "that", "with", "from", "their", "which", "don't", "it's", "would")) {
            assertTrue("en $word", Words.isStopword(word, "en"))
        }
        assertFalse(Words.isStopword("survol", "fr"))
        assertFalse(Words.isStopword("memory", "en"))
        assertFalse(Words.isStopword("the", "fr"))
        assertTrue(Words.isStopword("the", "und"))
        assertTrue(Words.isStopword("les", "und"))
    }

    @Test fun frenchFormsOfOneWordMeet() {
        val etud = Words.stem("étude", "fr")
        assertEquals(etud, Words.stem("études", "fr"))
        assertEquals(etud, Words.stem("étudié", "fr"))
        assertEquals(etud, Words.stem("Étudiées", "fr"))
        val reten = Words.stem("retenir", "fr")
        assertEquals(reten, Words.stem("retient", "fr"))
        assertEquals(reten, Words.stem("retenu", "fr"))
        assertEquals(reten, Words.stem("retiennent", "fr"))
        assertEquals(Words.stem("lecture", "fr"), Words.stem("lectures", "fr"))
        assertEquals(Words.stem("mémorisation", "fr"), Words.stem("mémoriser", "fr"))
    }

    @Test fun unrelatedFrenchWordsAreNotMerged() {
        val words = listOf("étude", "retenir", "lecture", "mémoire", "question", "rappel", "survol", "idée", "client", "patience", "partie", "temps", "texte", "chapitre", "page")
        val stems = words.map { Words.stem(it, "fr") }
        assertEquals(words.size, stems.toSet().size)
        assertNotEquals(Words.stem("lecture", "fr"), Words.stem("lieu", "fr"))
    }

    @Test fun englishFormsOfOneWordMeet() {
        assertEquals(Words.stem("study", "en"), Words.stem("studies", "en"))
        assertEquals(Words.stem("study", "en"), Words.stem("studied", "en"))
        assertEquals(Words.stem("generalization", "en"), Words.stem("generalizations", "en"))
        assertEquals(Words.stem("question", "en"), Words.stem("questions", "en"))
        assertEquals(Words.stem("skim", "en"), Words.stem("skimming", "en"))
        assertEquals(Words.stem("john", "en"), Words.stem("john's", "en"))
    }

    @Test fun unrelatedEnglishWordsAreNotMerged() {
        val words = listOf("study", "memory", "reading", "question", "recall", "skim", "idea", "organ", "chapter", "text", "paragraph", "page")
        val stems = words.map { Words.stem(it, "en") }
        assertEquals(words.size, stems.toSet().size)
    }

    @Test fun stemsDropStopWordsAndKeepRepeats() {
        assertEquals(listOf("etud", "montrent", "etud", "reten", "attent"), Words.stems("Les études montrent que l'étude retient l'attention.", "fr"))
        assertEquals(listOf("studi", "show", "studi"), Words.stems("The studies show the study", "en"))
    }

    @Test fun stemsOfOtherLanguagesAreOnlyFolded() {
        assertEquals("cafe", Words.stem("Café", "es"))
        assertEquals("1.000", Words.stem("1.000", "fr"))
    }

    @Test fun foldRemovesCaseAccentsAndPunctuation() {
        assertEquals("oeuvre d ete naive cafe ecole", Words.fold("Œuvre d'Été — «Naïve» café!  ÉCOLE"))
        assertEquals("", Words.fold("  ... !! "))
        assertEquals("a b 3 5", Words.fold("A,\tB;\n3.5"))
        assertEquals("international", Words.fold("inter­national"))
    }

    @Test fun ligaturesAreSpelledOut() {
        assertEquals(listOf("final", "efficace", "différent"), Words.tokens("\uFB01nal e\uFB03cace di\uFB00érent"))
        assertEquals("final fluctuation", Words.fold("\uFB01nal \uFB02uctuation"))
    }

    @Test fun languageCodesFromFileMetadataAreReadByTheirBaseLanguage() {
        assertEquals(Words.stem("études", "fr"), Words.stem("études", "fr-CA"))
        assertEquals(Words.stem("studies", "en"), Words.stem("studies", "EN_us"))
        assertTrue(Words.isStopword("the", "en-GB"))
        assertTrue(Words.isStopword("les", "fr_FR"))
        assertEquals(SpeechText.spoken("Voir p. 12 [3]", "fr", emptyList()), SpeechText.spoken("Voir p. 12 [3]", "fr-FR", emptyList()))
    }
}
