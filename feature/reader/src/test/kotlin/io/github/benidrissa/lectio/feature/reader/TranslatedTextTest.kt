package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.text.TextRange
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatedTextTest {
    // "A one. B two. C three." and its translation, in which the first two sentences were merged into one.
    private val source =
        Block(0, BlockKind.PARAGRAPH, "Un un. Deux deux. Trois trois.", listOf(0, 7, 18))
    private val merged =
        TranslatedBlock(0, "One and two. Three three.", listOf(0, 13), sentenceMap = listOf(0, 0, 1))
    private val split =
        // The first source sentence became two translated sentences; they stay one entry.
        TranslatedBlock(0, "One one, then more. Two two. Three three.", listOf(0, 20, 29), sentenceMap = listOf(0, 1, 2))

    @Test
    fun aMarkIsCarriedOverToWholeTranslatedSentences() {
        // The mark covers part of source sentence 1 only: its translated sentence is highlighted whole.
        assertEquals(TextRange(0, 13), mapSourceRange(source, merged, TextRange(9, 12)))
        // From sentence 1 to sentence 2: both translated sentences.
        assertEquals(TextRange(0, merged.text.length), mapSourceRange(source, merged, TextRange(9, 25)))
        assertEquals(TextRange(29, split.text.length), mapSourceRange(source, split, TextRange(20, 28)))
    }

    @Test
    fun theSpokenSentenceIsLookedForInTheTextThatIsDrawn() {
        val view = viewOf(mapOf(0 to merged))
        // The translation stands in place of the text: source sentence 2 is the second sentence of the translation.
        assertEquals(TextRange(13, merged.text.length), shownSpokenRange(source, 2, TranslationDisplay.TRANSLATION, view))
        // Source sentences 0 and 1 were merged: both are the first sentence of the translation.
        assertEquals(TextRange(0, 12), shownSpokenRange(source, 1, TranslationDisplay.TRANSLATION, view))
        // A heading or a caption read whole.
        assertEquals(TextRange(0, merged.text.length), shownSpokenRange(source, -1, TranslationDisplay.TRANSLATION, view))
        // The original is what carries the voice with both texts, with the original, and while the translation is not there.
        val inSource = TextRange(18, source.text.length)
        assertEquals(inSource, shownSpokenRange(source, 2, TranslationDisplay.BOTH, view))
        assertEquals(inSource, shownSpokenRange(source, 2, TranslationDisplay.ORIGINAL, view))
        assertEquals(inSource, shownSpokenRange(source, 2, TranslationDisplay.TRANSLATION, viewOf(emptyMap())))
        assertEquals(inSource, shownSpokenRange(source, 2, TranslationDisplay.TRANSLATION, null))
    }

    @Test
    fun aMarkInABlockWithoutSentencesKeepsOnlyItsButton() {
        val bare = Block(0, BlockKind.PARAGRAPH, "Un un.", emptyList())
        assertNull(mapSourceRange(bare, merged, TextRange(0, 3)))
    }

    @Test
    fun theDimmingStartsAtTheTranslatedSentenceThatCarriesTheFirstDimmedOne() {
        assertEquals(0, mapDimFrom(source, merged, 0))
        // Source sentence 2 is dimmed: it is translated sentence 1.
        assertEquals(13, mapDimFrom(source, merged, 18))
        // Source sentence 1 is dimmed but shares its translated sentence with sentence 0, which is not: dim what follows, or nothing.
        assertEquals(13, mapDimFrom(source, merged, 7))
        assertEquals(20, mapDimFrom(source, split, 7))
        val mergedAtTheEnd = TranslatedBlock(0, "One and two and three.", listOf(0), sentenceMap = listOf(0, 0, 0))
        assertNull(mapDimFrom(source, mergedAtTheEnd, 7))
    }

    @Test
    fun aTouchOnTheTranslationFindsTheFirstSourceSentenceItCarries() {
        val shown = source.copy(text = merged.text, sentenceStarts = merged.sentenceStarts)
        assertEquals(0, sourceSentenceAt(shown, merged, 3))
        assertEquals(2, sourceSentenceAt(shown, merged, 15))
    }

    @Test
    fun theWordUnderTheFinger() {
        val text = "Lire l'étude, peut-être demain. Version 3.5 ici."
        assertEquals("Lire", wordAt(text, 0))
        assertEquals("Lire", wordAt(text, 4))
        assertEquals("étude", wordAt(text, text.indexOf("étude") + 2))
        // The apostrophe of an elision is not part of the word.
        assertEquals("l", wordAt(text, text.indexOf("l'") ))
        assertEquals("peut-être", wordAt(text, text.indexOf("être")))
        assertEquals("3.5", wordAt(text, text.indexOf("3.5") + 1))
        // On the space right after a word, the word before it.
        assertEquals("ici", wordAt(text, text.indexOf("ici") + 3))
        assertNull(wordAt("", 0))
        assertNull(wordAt("  ", 1))
        assertNull(wordAt("a  b", 2))
    }

    @Test
    fun amountsAreWrittenTheFrenchWay() {
        assertEquals("0,12 $", formatUsd(0.12))
        assertEquals("2,00 $", formatUsd(2.0))
        assertEquals("0,00 $", formatUsd(-1.0))
    }

    @Test
    fun anAmountBelowOneCentIsToldApart() {
        assertTrue(isBelowOneCent(0.003))
        assertTrue(isBelowOneCent(0.0099))
        assertFalse(isBelowOneCent(0.0))
        assertFalse(isBelowOneCent(0.01))
        assertFalse(isBelowOneCent(0.12))
    }

    private fun viewOf(entries: Map<Int, TranslatedBlock>, failures: Set<Int> = emptySet()) =
        object : TranslationView {
            override val revision = 1L

            override fun get(block: Int) = entries[block]

            override fun failure(block: Int) = if (block in failures) TranslationFailure.REFUSED else null
        }

    @Test
    fun aBlockIsWaitingOnlyWhileTheEngineHasSaidNothingAboutIt() {
        val written = TranslatedBlock(1, "One.", listOf(0), listOf(0))
        val kept = TranslatedBlock(2, "x = 1", listOf(0), listOf(0), TranslatedOrigin.KEPT)
        val view = viewOf(mapOf(1 to written, 2 to kept), failures = setOf(3))
        assertTrue(view.isWaiting(0))
        assertFalse("translated", view.isWaiting(1))
        assertFalse("kept on purpose: settled, not faded for good", view.isWaiting(2))
        assertFalse("failed: shown with its mark, not faded", view.isWaiting(3))
        assertFalse("no session: nothing is awaited", (null as TranslationView?).isWaiting(0))
    }

    @Test
    fun onlyRunningTextIsTranslatable() {
        assertTrue(Block(0, BlockKind.PARAGRAPH, "Texte.").isTranslatable)
        assertTrue(Block(0, BlockKind.HEADING, "Titre").isTranslatable)
        assertFalse(Block(0, BlockKind.PARAGRAPH, "  ").isTranslatable)
        assertFalse(Block(0, BlockKind.CODE, "x = 1").isTranslatable)
        // Tables are translated cell by cell by the engine, and shown translated.
        assertTrue(Block(0, BlockKind.TABLE, "a\tb").isTranslatable)
        assertFalse(Block(0, BlockKind.FORMULA, "E = mc2").isTranslatable)
        assertFalse(Block(0, BlockKind.IMAGE, "").isTranslatable)
    }
}
