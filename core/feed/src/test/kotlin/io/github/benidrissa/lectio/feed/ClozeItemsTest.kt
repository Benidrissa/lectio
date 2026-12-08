package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Fact
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentence with a blank. The sentences hold one figure and only one, so the blank is certain whatever the seed
 * (a figure comes before every other class, and it is never the first word).
 */
class ClozeItemsTest {
    // Fact 3: "La mémoire de travail garde environ 4 éléments à la fois." The "4" is the 7th word, index 6.
    private val figureFact = Fx.fact(3)
    private val englishFact = Fx.fact(0, sentence = "The working memory holds about 4 items at a time.", language = "en")

    private fun make(fact: Fact = figureFact, freshness: Freshness = Freshness.DUE, seed: Long = 7L): FeedItem? =
        ClozeFactory.make(FactSnapshot(fact), freshness, Fx.T0, seed)

    @Test
    fun theBlankItemCarriesKeyKindAndVariantOfTheWordTakenOut() {
        val item = make()!!
        assertEquals("fact-3:CLOZE:6", item.key)
        assertEquals(ItemKind.CLOZE, item.kind)
        assertEquals(6, item.variant)
        assertEquals(figureFact, item.fact)
    }

    @Test
    fun theWordIsReplacedByTheBlankAtItsPlace() {
        assertEquals("La mémoire de travail garde environ _____ éléments à la fois.", make()!!.prompt)
        assertEquals("_____", ClozeFactory.BLANK)
    }

    @Test
    fun theExpectedWordIsTheWordAsWritten() {
        assertEquals("4", make()!!.expected)
    }

    @Test
    fun theBlankAsksForOneWordWithNoCueAndNoLongAnswer() {
        val item = make()!!
        assertEquals(1, item.minWords)
        assertNull(item.cue)
        assertFalse(item.longAnswer)
        assertEquals(1f, item.retrievability, 0f)
    }

    @Test
    fun theGivenFreshnessIsKept() {
        for (freshness in Freshness.values()) assertEquals(freshness, make(freshness = freshness)!!.freshness)
    }

    @Test
    fun theSameFigureIsTakenWhateverTheSeed() {
        for (seed in listOf(0L, 1L, 2L, 99L, 1_000_003L, -5L)) {
            val item = make(seed = seed)!!
            assertEquals("seed $seed", "fact-3:CLOZE:6", item.key)
            assertEquals("seed $seed", "4", item.expected)
        }
    }

    @Test
    fun anEnglishSentenceIsBlankedToo() {
        val item = make(englishFact)!!
        assertEquals("fact-0:CLOZE:5", item.key)
        assertEquals(5, item.variant)
        assertEquals("The working memory holds about _____ items at a time.", item.prompt)
        assertEquals("4", item.expected)
    }

    @Test
    fun aWordBrokenByALineEndIsAskedAsOneWordAndReplacedWholeInThePrompt() {
        val fact = Fx.fact(0, sentence = "Cette étude porte sur la mémoi-\nre des gens chez les amis", language = "fr")
        val item = make(fact)!!
        assertEquals("mémoire", item.expected)
        assertEquals("Cette étude porte sur la _____ des gens chez les amis", item.prompt)
    }

    @Test
    fun halfOfAHyphenatedTermIsNeverTheBlank() {
        val fact = Fx.fact(0, sentence = "Plusieurs lois ont changé aux États-Unis pendant cette longue période politique", language = "fr")
        for (seed in 0L until 50L) assertEquals("politique", make(fact, seed = seed)!!.expected)
    }

    @Test
    fun aSentenceWithNoQuestionAndNoAnswerCanBeABlank() {
        val idea = Fx.fact(3, question = null, answer = null)
        assertNotNull(make(idea))
    }

    @Test
    fun aSentenceTooShortGivesNoBlank() {
        assertNull(make(Fx.fact(0, sentence = "Trop court pour un blanc.")))
    }

    @Test
    fun aBlankSentenceGivesNoBlank() {
        assertNull(make(Fx.fact(0, sentence = "")))
        assertNull(make(Fx.fact(0, sentence = "   ")))
    }

    @Test
    fun theFactoryIsRegisteredForTheClozeKind() {
        val snapshot = FactSnapshot(figureFact)
        assertEquals(make(), ItemFactories.make(snapshot, ItemKind.CLOZE, Freshness.DUE, Fx.T0, 7L))
        assertTrue(ItemFactories.make(snapshot, ItemKind.CLOZE, Freshness.NEW, Fx.T0, 7L) != null)
    }

    // ---- the rules of the engine that bear on a blank ----

    @Test
    fun aBlankAnsweredRightOnANewFactGivesRecalledWhateverTheGap() {
        for (gap in listOf<Float?>(null, 1f, 8f, 40f, 100f)) {
            val event = Fx.event(3, Fx.at(0), kind = ItemKind.CLOZE, evidence = EvidenceClass.EXACT, gapDays = gap)
            val state = FactLevels.replay(Fx.fresh(3), listOf(event), Fx.at(200))
            assertEquals("gap $gap", FactLevel.RECALLED, state.level)
        }
    }

    @Test
    fun aBlankAnsweredRightLongAfterTheFirstOneStillGivesRecalledAndNoMore() {
        val first = Fx.event(3, Fx.at(0), kind = ItemKind.CLOZE, evidence = EvidenceClass.EXACT)
        val later = Fx.event(3, Fx.at(100), kind = ItemKind.CLOZE, evidence = EvidenceClass.EXACT, gapDays = 100f)
        assertEquals(FactLevel.RECALLED, FactLevels.replay(Fx.fresh(3), listOf(first, later), Fx.at(200)).level)
    }

    @Test
    fun aRightBlankAskedAheadOfTimeIsWorthOnePointPlusTheBetBonus() {
        val lines =
            Scoring.points(
                kind = ItemKind.CLOZE, verdict = Verdict.RIGHT,
                evidence = EvidenceClass.EXACT, freshness = Freshness.EARLY,
                hint = false, contested = false, gapDays = 1f, dailyIndex = 1,
                confidence = Confidence.SURE, gold = false,
            )
        // 2 (base) x 1 (right) x 0.5 (early) x 1 (a day) = 1, then 1 for the right bet.
        assertEquals(listOf(1, 1), lines.map { it.points })
    }

    @Test
    fun theGateAcceptsAOneWordAnswerAndAFigureForAFigure() {
        val item = make()!!
        assertNull(AttemptGate.check(item, Fx.attempt("4"), emptySet()))
        // A wrong figure is an attempt too: it is judged wrong, not refused.
        assertNull(AttemptGate.check(item, Fx.attempt("5"), emptySet()))
        val word = Fx.item(0, kind = ItemKind.CLOZE).copy(expected = "hippocampe", minWords = 1)
        assertNull(AttemptGate.check(word, Fx.attempt("hippocampe"), emptySet()))
    }

    @Test
    fun aBlankIsNeverARetentionProbe() {
        val blank = Fx.event(3, Fx.at(10), kind = ItemKind.CLOZE, evidence = EvidenceClass.EXACT, gapDays = 5f)
        assertFalse(RetentionProbes.isProbe(blank))
        // The same answer to a card is one.
        assertTrue(RetentionProbes.isProbe(blank.copy(kind = ItemKind.CARD)))
    }
}
