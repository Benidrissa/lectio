package io.github.benidrissa.lectio.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The copy check: runs of five words found in the source, and the arrival of characters in one change. */
class AntiCopyTest {
    private val nine = "alpha bravo charlie delta echo foxtrot golf hotel india"
    private val source = Fx.fact(1).sentence

    @Test
    fun theWholeSentenceTypedBackIsACopy() {
        assertTrue(AntiCopy.rejects(source, source, pasted = false))
        assertEquals(1.0, AntiCopy.copiedShare(source, source), 0.0)
    }

    @Test
    fun anAnswerInOtherWordsIsNotACopy() {
        assertFalse(AntiCopy.rejects("Chaque nuit, les images du jour repassent dans la tête", source, pasted = false))
        assertEquals(0.0, AntiCopy.copiedShare("Chaque nuit, les images du jour repassent dans la tête", source), 0.0)
    }

    @Test
    fun exactlySixtyPercentOfTheRunsIsNotACopyMoreIs() {
        // Nine words give five runs. Seven words of the source in a row then two others: three runs of five stand in it.
        val sixty = "alpha bravo charlie delta echo foxtrot golf zoulou yankee"
        assertEquals(0.6, AntiCopy.copiedShare(sixty, nine), 1e-9)
        assertFalse(AntiCopy.rejects(sixty, nine, pasted = false))
        // Eight words in a row: four runs of five out of five, 80 %.
        val eighty = "alpha bravo charlie delta echo foxtrot golf hotel yankee"
        assertEquals(0.8, AntiCopy.copiedShare(eighty, nine), 1e-9)
        assertTrue(AntiCopy.rejects(eighty, nine, pasted = false))
    }

    @Test
    fun noRunUnderFiveWordsSoFourWordsOfTheSourceAreNotACopy() {
        assertEquals(0.0, AntiCopy.copiedShare("alpha bravo charlie delta", nine), 0.0)
        assertFalse(AntiCopy.rejects("alpha bravo charlie delta", nine, pasted = false))
        assertFalse(AntiCopy.rejects("", nine, pasted = false))
        // Five words are one run, found whole.
        assertTrue(AntiCopy.rejects("alpha bravo charlie delta echo", nine, pasted = false))
    }

    @Test
    fun capitalsPunctuationAndMissingAccentsDoNotHideACopy() {
        assertEquals(1.0, AntiCopy.copiedShare("ALPHA, bravo; charlie — delta: echo. Foxtrot golf hotel india", nine), 0.0)
        assertEquals(1.0, AntiCopy.copiedShare("PENDANT la nuit... le cerveau rejoue les evenements de la journee", source), 0.0)
        // An elision is cut: "l'événement" and "l événement" are the same words.
        assertEquals(1.0, AntiCopy.copiedShare("Un jour l'événement revint chez lui", "un jour l événement revint chez lui"), 0.0)
    }

    @Test
    fun aPastedTextIsRejectedWhateverItsWords() {
        assertTrue(AntiCopy.rejects("Chaque nuit, les images du jour repassent dans la tête", source, pasted = true))
        assertTrue(AntiCopy.rejects("", source, pasted = true))
    }

    @Test
    fun whatOneChangeOfTheFieldBroughtIn() {
        // Typing one letter.
        assertEquals(1, AntiCopy.insertedChars("", "a"))
        assertEquals(1, AntiCopy.insertedChars("aa", "aaa"))
        // A word chosen from the keyboard's suggestions.
        assertEquals(3, AntiCopy.insertedChars("Le somm", "Le sommeil"))
        // A paste.
        assertEquals(14, AntiCopy.insertedChars("bonjour", "bonjour tout le monde"))
        assertEquals(6, AntiCopy.insertedChars("un deux", "un trois deux"))
        // A deletion brings nothing in.
        assertEquals(0, AntiCopy.insertedChars("un trois deux", "un deux"))
        assertEquals(0, AntiCopy.insertedChars("abc", "abc"))
        // A replacement: what came in is the letters that differ ("ien" for "at").
        assertEquals(3, AntiCopy.insertedChars("le chat dort", "le chien dort"))
    }

    @Test
    fun theWatchKeepsTheLargestArrivalAndSaysPastedOnlyAboveTheLimit() {
        val watch = InsertWatch()
        assertEquals(0, watch.largest)
        assertFalse(watch.pasted)
        var text = ""
        for (next in listOf("L", "Le", "Le sommeil", "Le sommeil consolide la mémoire pendant la nuit", "Le sommeil consolide la mémoire pendant la nuit.")) {
            watch.onChange(text, next)
            text = next
        }
        // The big change was the fourth: a space and "consolide la mémoire pendant la nuit"; the full stop after it is smaller.
        assertEquals("consolide la mémoire pendant la nuit".length + 1, watch.largest)
        assertEquals(37, watch.largest)
        assertTrue(watch.pasted)
    }

    @Test
    fun exactlyTheLimitOfCharactersIsNotAPaste() {
        val watch = InsertWatch()
        watch.onChange("", "a".repeat(Thresholds.PASTE_CHARS))
        assertEquals(Thresholds.PASTE_CHARS, watch.largest)
        assertFalse(watch.pasted)
        watch.onChange("", "a".repeat(Thresholds.PASTE_CHARS + 1))
        assertTrue(watch.pasted)
    }
}
