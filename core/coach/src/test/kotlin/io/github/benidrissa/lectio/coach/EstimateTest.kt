package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.readingMinutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EstimateTest {
    private val coach = LectioCoach()
    private val article = info(DocType.SCIENTIFIC_ARTICLE, 9_000)

    private fun minutes(plan: ReadingPlan, wpm: Int = 230, document: io.github.benidrissa.lectio.model.DocumentInfo = article) = coach.estimateMinutes(document, plan, wpm)

    @Test
    fun aFullReadingTakesWhatTheModelSays() {
        assertEquals(readingMinutes(9_000, 230), minutes(ReadingPlan()))
        assertEquals(39, minutes(ReadingPlan()))
    }

    @Test
    fun aSkimTakesAQuarterOfTheText() {
        assertEquals(10, minutes(ReadingPlan(reading = ReadingMode.SKIM)))
    }

    @Test
    fun aSkimThenTargetedReadingTakesAboutSixTenths() {
        assertEquals(23, minutes(ReadingPlan(reading = ReadingMode.SKIM_THEN_TARGETED)))
    }

    @Test
    fun questionsAndRecallAddTheirAllowance() {
        val base = minutes(ReadingPlan())
        assertEquals(base + 3, minutes(ReadingPlan(prequestions = true)))
        assertEquals(base + 4, minutes(ReadingPlan(recall = true)))
        assertEquals(base + 7, minutes(ReadingPlan(prequestions = true, recall = true)))
        // The reviews happen on other days: they add nothing to the session.
        assertEquals(base + 7, minutes(ReadingPlan(prequestions = true, recall = true, spacedReviews = true)))
    }

    @Test
    fun readingOnlyTheKeySectionsTakesALotLess() {
        val key = minutes(ReadingPlan(reading = ReadingMode.SKIM, prequestions = true, focus = PlanFocus.KEY_SECTIONS))
        assertTrue("$key", key in 6..10)
        assertTrue(key < minutes(ReadingPlan(reading = ReadingMode.SKIM, prequestions = true)))
    }

    @Test
    fun theSlowerTheReaderTheLongerTheEstimate() {
        assertTrue(minutes(ReadingPlan(), wpm = 150) > minutes(ReadingPlan(), wpm = 230))
        assertTrue(minutes(ReadingPlan(), wpm = 400) < minutes(ReadingPlan(), wpm = 230))
        // A nonsense speed does not divide by zero.
        assertEquals(minutes(ReadingPlan(), wpm = 60), minutes(ReadingPlan(), wpm = 0))
    }

    @Test
    fun listeningGoesAtTheSpeedOfTheVoice() {
        assertEquals(Math.round(9_000.0 / 160).toInt(), minutes(ReadingPlan(listen = true)))
        // A voice is never faster than the person reads when they read slowly.
        assertEquals(minutes(ReadingPlan(), wpm = 120), minutes(ReadingPlan(listen = true), wpm = 120))
    }

    @Test
    fun aDocumentWithoutTextTakesNoTime() {
        assertEquals(0, minutes(ReadingPlan(prequestions = true, recall = true), document = info(DocType.ESSAY, 0)))
    }

    @Test
    fun aTinyDocumentTakesAtLeastOneMinute() {
        assertEquals(1, minutes(ReadingPlan(reading = ReadingMode.SKIM), document = info(DocType.ESSAY, 30)))
    }

    @Test
    fun aPlanOnAPartIsEstimatedFromTheWordsOfThePartItIsGiven() {
        val whole = info(DocType.TEXTBOOK, 100_000, headings = 100, paragraphs = 900, figures = 0)
        val part = io.github.benidrissa.lectio.model.DocumentPart(section = 3, title = "Chapitre 3", level = 1, firstBlock = 100, lastBlock = 199, wordCount = 9_200)
        val plan = ReadingPlan(firstBlock = part.firstBlock, lastBlock = part.lastBlock)
        // The app passes the document with the part's word count: the block numbers must not shrink it a second time.
        val measured = whole.copy(stats = whole.stats.copy(wordCount = part.wordCount))
        assertEquals(40, coach.estimateMinutes(measured, plan, 230))
        assertEquals(40, coach.estimateMinutes(whole, part, plan, 230))
        assertEquals(40, coach.estimateMinutes(whole, part, ReadingPlan(), 230))
        // The same figure as the suggestion for that part.
        val suggested = coach.suggest(whole, part, io.github.benidrissa.lectio.model.Goal.RETAIN, 60, emptyList(), 230)
        assertEquals(coach.estimateMinutes(measured, suggested.plan, 230), suggested.estimatedMinutes)
    }
}
