package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.SpeechAnswer
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The voice of the skim says the sentences the screen puts forward: the ones an AI chose, where it chose. */
@OptIn(ExperimentalCoroutinesApi::class)
class SkimSpeechTest {
    private val text = "Un un. Deux deux. Trois trois."
    private val paragraph = Block(1, BlockKind.PARAGRAPH, text, listOf(0, 7, 18))
    private val content =
        DocumentContent(
            listOf(
                Block(0, BlockKind.HEADING, "Titre", listOf(0), level = 1),
                paragraph,
                Block(2, BlockKind.PARAGRAPH, "Quatre quatre. Cinq cinq.", listOf(0, 15)),
                Block(3, BlockKind.CODE, "x = 1", listOf(0)),
            ),
            listOf(Section(0, "Titre", 1, SectionRole.BODY, 0, 3, 12)),
        )

    /** The skim keeps one sentence of the two paragraphs; the heading and the code are whole. */
    private val skeleton = Skeleton(listOf(SkimLevel.FULL, SkimLevel.FIRST_SENTENCE, SkimLevel.FIRST_SENTENCE, SkimLevel.FIRST_SENTENCE))

    /** What the request of a skim holds: one item for each paragraph, its first sentence. */
    private val items =
        listOf(
            SpeechItem(0, 0, "Titre", SpeechKind.HEADING),
            SpeechItem(1, 0, "Un un."),
            SpeechItem(2, 0, "Quatre quatre."),
        )

    private fun TestScope.speech(picks: SkimPicks) =
        SkimSpeech(content, "fr", emptyList(), FakeGraph().coach, picks, StandardTestDispatcher(testScheduler))

    @Test
    fun theChoiceThatIsDrawnIsTheOneThatIsSaid() {
        assertEquals(listOf(2), chosenSentences(paragraph, listOf(2)))
        assertEquals(listOf(2, 0), chosenSentences(paragraph, listOf(2, 0)))
        // The first sentence alone changes nothing; a sentence the block does not have is not one.
        assertEquals(emptyList<Int>(), chosenSentences(paragraph, listOf(0)))
        assertEquals(emptyList<Int>(), chosenSentences(paragraph, listOf(7)))
        assertEquals(listOf(1), chosenSentences(paragraph, listOf(7, 1)))
        assertEquals(emptyList<Int>(), chosenSentences(paragraph, null))
        // Only running text has a sentence to choose.
        assertEquals(emptyList<Int>(), chosenSentences(content.blocks[3], listOf(0, 1)))
    }

    @Test
    fun whatIsPutForwardIsGivenInTheOrderOfTheText() {
        val picks = SkimPicks(skeleton)
        picks.drawn = mapOf(1 to listOf(2, 1), 0 to listOf(0))
        assertEquals(listOf(1, 2), picks.of(paragraph))
        // A block the skim shows whole has no sentence put forward in place of another.
        assertEquals(emptyList<Int>(), picks.of(content.blocks[0]))
        assertEquals(emptyList<Int>(), picks.of(content.blocks[2]))
    }

    @Test
    fun theChosenSentenceIsSaidInPlaceOfTheFirstAndTheHighlightGoesToIt() =
        runTest {
            val picks = SkimPicks(skeleton)
            picks.drawn = mapOf(1 to listOf(2))
            val speech = speech(picks)
            assertFalse(speech.translates)
            assertEquals(SpeechAnswer.Say("Trois trois.", "Trois trois.", 2), speech.textFor(1, items[1]))
            // Nothing was chosen in the next paragraph, and a heading is no paragraph: both are said as the request holds them.
            assertEquals(SpeechAnswer.AsIs, speech.textFor(2, items[2]))
            assertEquals(SpeechAnswer.AsIs, speech.textFor(0, items[0]))
        }

    @Test
    fun twoChosenSentencesAreBothSaidInTheOrderOfTheText() =
        runTest {
            val picks = SkimPicks(skeleton)
            picks.drawn = mapOf(1 to listOf(2, 0))
            assertEquals(SpeechAnswer.Say("Un un. Trois trois.", "Un un. Trois trois.", 0), speech(picks).textFor(1, items[1]))
        }

    @Test
    fun aChoiceThatArrivesOrGoesIsFollowedAtTheNextAsking() =
        runTest {
            val picks = SkimPicks(skeleton)
            val speech = speech(picks)
            assertEquals(SpeechAnswer.AsIs, speech.textFor(1, items[1]))
            // The answer of the AI arrives while the voice is on.
            picks.drawn = mapOf(1 to listOf(1))
            assertEquals(SpeechAnswer.Say("Deux deux.", "Deux deux.", 1), speech.textFor(1, items[1]))
            // The person puts the first sentences back, to compare.
            picks.drawn = emptyMap()
            assertEquals(SpeechAnswer.AsIs, speech.textFor(1, items[1]))
        }
}
