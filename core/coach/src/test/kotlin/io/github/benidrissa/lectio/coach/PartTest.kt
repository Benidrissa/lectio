package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.partOf
import io.github.benidrissa.lectio.model.suggestedPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sessions that work on one chapter of a long book. */
class PartTest {
    private val coach = LectioCoach()
    private val textbook = info(DocType.TEXTBOOK, words = 300_000, headings = 400, paragraphs = 9_000)
    private val chapter = DocumentPart(section = 12, title = "3. Cell Structure", level = 1, firstBlock = 1_200, lastBlock = 1_890, wordCount = 6_200)

    private fun suggest(part: DocumentPart?, goal: Goal, minutes: Int, document: io.github.benidrissa.lectio.model.DocumentInfo = textbook, history: List<io.github.benidrissa.lectio.model.SessionRecord> = emptyList()) =
        coach.suggest(document, part, goal, minutes, history, 230)

    @Test
    fun theExplanationNamesTheChapterAndItsLength() {
        val s = suggest(chapter, Goal.RETAIN, 30)
        assertTrue(s.explanation, s.explanation.startsWith("Le chapitre «\u00A03. Cell Structure\u00A0» fait 6\u202F200 mots et vous avez 30 minutes."))
        assertTrue(s.notes.any { it.contains("le chapitre «\u00A03. Cell Structure\u00A0» seulement") })
    }

    @Test
    fun theTypeOfTheDocumentStillDecidesTheRules() {
        // A chapter of a textbook, "retenir", enough time: the full routine.
        val s = suggest(chapter, Goal.RETAIN, 30)
        assertEquals("Routine complète", s.title)
        assertTrue(s.plan.prequestions && s.plan.recall && s.plan.spacedReviews)
        assertEquals(ReadingMode.SKIM_THEN_TARGETED, s.plan.reading)
        // 6 200 words take 27 minutes: the routine fits 60 minutes without asking for more.
        val long = suggest(chapter, Goal.RETAIN, 60)
        assertEquals("Routine complète", long.title)
        assertFalse(long.planTheRest)
    }

    @Test
    fun theReturnedPlanCarriesTheBlocksOfThePart() {
        for (goal in Goal.entries) {
            for (minutes in listOf(5, 15, 30, 60)) {
                val plan = suggest(chapter, goal, minutes).plan
                assertEquals(1_200, plan.firstBlock)
                assertEquals(1_890, plan.lastBlock)
                assertTrue(plan.hasPart)
                assertTrue(plan.covers(1_500))
                assertFalse(plan.covers(1_100))
            }
        }
        assertFalse(suggest(null, Goal.RETAIN, 30).plan.hasPart)
    }

    @Test
    fun theTimeIsComparedWithThePartNotWithTheBook() {
        // The whole book takes 22 hours; the chapter 27 minutes.
        val book = suggest(null, Goal.UNDERSTAND, 30)
        val part = suggest(chapter, Goal.UNDERSTAND, 30)
        assertTrue(book.planTheRest)
        assertTrue(book.estimatedMinutes <= 30)
        assertFalse(part.planTheRest)
        assertTrue(part.explanation, part.explanation.contains("environ 27 minutes"))
        // The same chapter in five minutes is too long, and the rule "survol et planifier la suite" applies to it.
        val short = suggest(chapter, Goal.UNDERSTAND, 5)
        assertTrue(short.planTheRest)
        assertEquals(ReadingMode.SKIM, short.plan.reading)
        assertEquals("long-very-short", short.ruleId)
    }

    @Test
    fun aVeryLongDocumentWithoutAPartSuggestsChoosingOne() {
        val s = suggest(null, Goal.RETAIN, 30)
        assertTrue(s.planTheRest)
        assertTrue(s.notes.joinToString(" "), s.notes.any { it.contains("choisir un chapitre ou une section") })
        // Not when the document is short, nor when it has no headings to cut it by.
        assertFalse(suggest(null, Goal.RETAIN, 30, info(DocType.TEXTBOOK, 3_000)).notes.any { it.contains("choisir un chapitre") })
        assertFalse(suggest(null, Goal.RETAIN, 30, info(DocType.TEXTBOOK, 300_000, headings = 0)).notes.any { it.contains("choisir un chapitre") })
        // The very short rule is kept for the whole document.
        val veryShort = suggest(null, Goal.TRIAGE, 5)
        assertEquals("long-very-short", veryShort.ruleId)
        assertTrue(veryShort.notes.any { it.contains("choisir un chapitre") })
    }

    @Test
    fun aNarrativePartIsStillReadNormally() {
        val novel = info(DocType.NARRATIVE, 200_000)
        val s = suggest(DocumentPart(4, "Chapitre 5", 1, 300, 420, 4_000), Goal.RETAIN, 30, novel)
        assertTrue(s.plan.isPlainReading)
        assertTrue(s.plan.hasPart)
        assertTrue(s.explanation.startsWith("Le chapitre «\u00A0Chapitre 5\u00A0» fait 4\u202F000 mots"))
    }

    @Test
    fun partsAreNamedByTheirTitle() {
        fun subject(title: String, level: Int) = Explanations.partSubject(DocumentPart(1, title, level, 0, 10, 100))
        assertEquals("Le chapitre « 3. Cell Structure »", subject("3. Cell Structure", 2))
        assertEquals("Le chapitre « Chapter 3 »", subject("Chapter 3", 2))
        assertEquals("Le chapitre « Chapitre 4 : La cellule »", subject("Chapitre 4 : La cellule", 3))
        assertEquals("La section « 3.1 Studying Cells »", subject("3.1 Studying Cells", 2))
        assertEquals("La section « Les membranes »", subject("Les membranes", 2))
        assertEquals("Le chapitre « Introduction »", subject("Introduction", 1))
        assertEquals("La partie « Partie II »", subject("Partie II", 1))
        assertEquals("Cette partie", subject("  ", 1))
    }

    @Test
    fun aPartWithoutTitleIsCalledThisPart() {
        val s = suggest(DocumentPart(0, "", 0, 0, 100, 2_000), Goal.TRIAGE, 15, info(DocType.REPORT, 80_000))
        assertTrue(s.explanation, s.explanation.startsWith("Cette partie fait 2\u202F000 mots et vous avez 15 minutes."))
    }

    @Test
    fun nothingIsClaimedAboutTheContentOfAPart() {
        for (type in DocType.entries) {
            for (goal in Goal.entries) {
                for (minutes in listOf(5, 15, 30, 60)) {
                    val s = suggest(chapter, goal, minutes, info(type, 300_000, hasAbstract = true, hasConclusion = true, figures = 80))
                    val all = (listOf(s.explanation, s.title) + s.notes).joinToString(" ").lowercase()
                    for (word in partWords) assertFalse("$type $goal $minutes mentions \"$word\"", all.contains(word))
                }
            }
        }
    }

    @Test
    fun theEstimateIsTheOneOfThePartNotOfTheBook() {
        val s = suggest(chapter, Goal.UNDERSTAND, 30)
        // Pre-questions 3 + 60 % of 27 minutes.
        assertEquals(coach.estimateMinutes(textbook, chapter, ReadingPlan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED), 230), s.estimatedMinutes)
        assertTrue(s.estimatedMinutes in 15..25)
    }

    @Test
    fun theKeySectionsPlanOfAReportPartStaysHonest() {
        val s = suggest(chapter, Goal.UNDERSTAND, 15, info(DocType.REPORT, 90_000))
        assertEquals(PlanFocus.KEY_SECTIONS, s.plan.focus)
        assertTrue(s.explanation, s.explanation.contains("un survol des passages qui font le point dans cette partie"))
    }

    @Test
    fun personalisationIgnoresWhichChapterWasRead() {
        val rules = suggest(chapter, Goal.TRIAGE, 15).plan.copy(firstBlock = 10, lastBlock = 90)
        val history =
            listOf(
                session(DocType.TEXTBOOK, Goal.TRIAGE, 15, rules, SessionRating.NOT_USEFUL),
                session(DocType.TEXTBOOK, Goal.TRIAGE, 15, rules.copy(firstBlock = 500, lastBlock = 700), SessionRating.NOT_USEFUL),
                session(DocType.TEXTBOOK, Goal.TRIAGE, 15, ReadingPlan(), SessionRating.USEFUL),
            )
        val s = suggest(chapter, Goal.TRIAGE, 15, history = history)
        assertTrue(s.personalized)
        assertEquals(ReadingMode.FULL, s.plan.reading)
        // Still on the chapter asked for, not on the one of the session that was rated.
        assertEquals(1_200, s.plan.firstBlock)
        assertEquals(1_890, s.plan.lastBlock)
    }

    // ---- time budget on a part

    private val book: DocumentContent =
        doc {
            for (c in 1..4) {
                h(1, "Chapitre $c")
                p(filler(200, c))
                h(2, "Section $c.1")
                p(filler(300, c))
                h(2, "Section $c.2")
                p(filler(100, c))
            }
        }

    @Test
    fun theBudgetOfAPartGoesToItsSectionsOnly() {
        val part = book.partOf(3) // second chapter: Chapitre 2 and its two sections
        val plan = ReadingPlan(firstBlock = part.firstBlock, lastBlock = part.lastBlock)
        val budget = coach.timeBudget(book, null, 30, plan)
        assertEquals(1_800, budget.totalSeconds)
        assertEquals(1_800, budget.secondsBySection.sum())
        val inside = book.sections.indices.filter { book.sections[it].firstBlock >= part.firstBlock && book.sections[it].lastBlock <= part.lastBlock }
        assertEquals(3, inside.size)
        for (i in book.sections.indices) {
            if (i in inside) assertTrue("section $i", budget.secondsBySection[i] > 0) else assertEquals("section $i", 0, budget.secondsBySection[i])
        }
        // In proportion to the text of the part: 200, 300 and 100 words.
        val seconds = inside.map { budget.secondsBySection[it] }
        assertTrue(seconds[1] > seconds[0] && seconds[0] > seconds[2])
        assertEquals(0, budget.secondsBefore(inside.first()))
    }

    @Test
    fun aBudgetWithoutAPartIsTheBudgetOfTheWholeDocument() {
        assertEquals(coach.timeBudget(book, null, 30), coach.timeBudget(book, null, 30, ReadingPlan()))
        val skeleton = coach.skeleton(book)
        assertEquals(coach.timeBudget(book, skeleton, 20), coach.timeBudget(book, skeleton, 20, ReadingPlan()))
    }

    @Test
    fun aRangeThatTouchesNoSectionFallsBackOnTheWholeDocument() {
        val budget = coach.timeBudget(book, null, 10, ReadingPlan(firstBlock = 9_000, lastBlock = 9_100))
        assertEquals(600, budget.secondsBySection.sum())
        assertTrue(budget.secondsBySection.all { it > 0 })
    }

    @Test
    fun aRangeInsideOneSectionGivesItAllTheTime() {
        val section = book.sections[1]
        val plan = ReadingPlan(firstBlock = section.firstBlock, lastBlock = section.lastBlock)
        val budget = coach.timeBudget(book, coach.skeleton(book), 10, plan)
        assertEquals(600, budget.secondsBySection[1])
        assertEquals(600, budget.secondsBySection.sum())
    }

    @Test
    fun theBudgetOfAPartAlwaysSumsToTheTotal() {
        for (c in 0 until book.sections.size) {
            val part = book.partOf(c)
            for (minutes in listOf(0, 1, 5, 17, 90)) {
                val budget = coach.timeBudget(book, coach.skeleton(book), minutes, ReadingPlan(firstBlock = part.firstBlock, lastBlock = part.lastBlock))
                assertEquals(minutes * 60, budget.secondsBySection.sum())
                assertEquals(book.sections.size, budget.secondsBySection.size)
            }
        }
    }

    @Test
    fun theSuggestedPartOfARealBookFeedsTheSuggestion() {
        val part = book.suggestedPart(block = 1, maxWords = 700)
        requireNotNull(part)
        val s = coach.suggest(info(DocType.TEXTBOOK, 2_800), part, Goal.RETAIN, 30, emptyList(), 230)
        assertEquals(part.firstBlock, s.plan.firstBlock)
        assertEquals(part.lastBlock, s.plan.lastBlock)
        assertTrue(s.explanation.contains("fait ${FrenchText.words(part.wordCount)}"))
    }
}
