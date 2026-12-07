package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.SessionRating.NOT_USEFUL
import io.github.benidrissa.lectio.model.SessionRating.USEFUL
import io.github.benidrissa.lectio.model.SessionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalizationTest {
    private val coach = LectioCoach()
    private val type = DocType.SCIENTIFIC_ARTICLE
    private val goal = Goal.UNDERSTAND
    private val minutes = 30
    private val document = info(type, 9_000)

    /** What the rules give for [type], [goal] and [minutes]: pre-questions, skim, targeted reading. */
    private val rulesPlan = coach.suggest(document, goal, minutes, emptyList(), 230).plan
    private val skimOnly = ReadingPlan(reading = ReadingMode.SKIM)
    private val fullReading = ReadingPlan()

    private fun history(vararg sessions: SessionRecord): List<SessionRecord> = sessions.toList()

    private fun rated(
        plan: ReadingPlan,
        rating: SessionRating?,
        type: DocType = this.type,
        goal: Goal = this.goal,
        minutes: Int = this.minutes,
        startedAt: Long? = null,
    ) = if (startedAt == null) session(type, goal, minutes, plan, rating) else session(type, goal, minutes, plan, rating, startedAt)

    private fun suggest(history: List<SessionRecord>) = coach.suggest(document, goal, minutes, history, 230)

    @Test
    fun withoutHistoryTheRulesAnswer() {
        val plain = suggest(emptyList())
        assertFalse(plain.personalized)
        assertEquals(rulesPlan, plain.plan)
    }

    @Test
    fun anotherPlanJudgedUsefulReplacesAPlanJudgedNotUsefulTwice() {
        val s = suggest(history(rated(rulesPlan, NOT_USEFUL), rated(rulesPlan, NOT_USEFUL), rated(skimOnly, USEFUL)))
        assertTrue(s.personalized)
        assertEquals(skimOnly, s.plan)
        assertTrue(s.ruleId.startsWith("personal-"))
        assertEquals("Survol", s.title)
        assertTrue(s.explanation, s.explanation.contains("D'après vos sessions précédentes"))
        assertTrue(s.explanation, s.explanation.contains("2 sessions sur 2"))
        assertTrue(s.explanation, s.explanation.contains("1 session sur 1"))
        assertTrue(s.notes.any { it.contains("restent sur votre téléphone") })
        assertTrue(s.explanation.contains("Cet article scientifique fait 9\u202F000 mots et vous avez 30 minutes."))
    }

    @Test
    fun theFiguresShownAreTheSessionsCounted() {
        val s =
            suggest(
                history(
                    rated(rulesPlan, NOT_USEFUL),
                    rated(rulesPlan, NOT_USEFUL),
                    rated(rulesPlan, NOT_USEFUL),
                    rated(rulesPlan, USEFUL),
                    rated(fullReading, USEFUL),
                    rated(fullReading, USEFUL),
                    rated(fullReading, USEFUL),
                ),
            )
        assertTrue(s.personalized)
        assertEquals(fullReading, s.plan)
        assertEquals("Lecture complète", s.title)
        assertTrue(s.explanation, s.explanation.contains("3 sessions sur 4"))
        assertTrue(s.explanation, s.explanation.contains("3 sessions sur 3"))
    }

    @Test
    fun neverFromFewerThanTwoRatings() {
        assertFalse(suggest(emptyList()).personalized)
        assertFalse(suggest(history(rated(rulesPlan, NOT_USEFUL))).personalized)
        assertFalse(suggest(history(rated(rulesPlan, NOT_USEFUL), rated(skimOnly, USEFUL))).personalized)
        assertFalse(suggest(history(rated(rulesPlan, NOT_USEFUL), rated(skimOnly, USEFUL), rated(skimOnly, USEFUL))).personalized)
        // Two ratings of the rules' plan and none of another: nothing to propose instead.
        assertFalse(suggest(history(rated(rulesPlan, NOT_USEFUL), rated(rulesPlan, NOT_USEFUL))).personalized)
        // Two "not useful" and one "useful" for another plan: switches.
        assertTrue(suggest(history(rated(rulesPlan, NOT_USEFUL), rated(rulesPlan, NOT_USEFUL), rated(skimOnly, USEFUL))).personalized)
    }

    @Test
    fun theRulesPlanStaysWhenItIsNotJudgedWorseThanUseful() {
        val s =
            suggest(
                history(
                    rated(rulesPlan, NOT_USEFUL),
                    rated(rulesPlan, NOT_USEFUL),
                    rated(rulesPlan, USEFUL),
                    rated(rulesPlan, USEFUL),
                    rated(skimOnly, USEFUL),
                ),
            )
        assertFalse(s.personalized)
        assertEquals(rulesPlan, s.plan)
    }

    @Test
    fun aPlanThatWasJudgedMoreOftenNotUsefulIsNotProposed() {
        val s =
            suggest(
                history(
                    rated(rulesPlan, NOT_USEFUL),
                    rated(rulesPlan, NOT_USEFUL),
                    rated(skimOnly, USEFUL),
                    rated(skimOnly, NOT_USEFUL),
                    rated(skimOnly, NOT_USEFUL),
                ),
            )
        assertFalse(s.personalized)
    }

    @Test
    fun sessionsWithoutARatingOrOfAnotherSituationAreIgnored() {
        val s =
            suggest(
                history(
                    rated(rulesPlan, NOT_USEFUL),
                    rated(rulesPlan, null),
                    rated(rulesPlan, NOT_USEFUL, type = DocType.REPORT),
                    rated(rulesPlan, NOT_USEFUL, goal = Goal.RETAIN),
                    rated(rulesPlan, NOT_USEFUL, minutes = 5),
                    rated(skimOnly, USEFUL),
                ),
            )
        assertFalse(s.personalized)
        // Another time in the same bucket counts: 40 minutes is "moyen" like 30.
        val sameBucket =
            suggest(
                history(
                    rated(rulesPlan, NOT_USEFUL, minutes = 25),
                    rated(rulesPlan, NOT_USEFUL, minutes = 45),
                    rated(skimOnly, USEFUL, minutes = 59),
                ),
            )
        assertTrue(sameBucket.personalized)
    }

    @Test
    fun theBestAlternativeWinsAndTiesAreBrokenDeterministically() {
        val questionsFull = ReadingPlan(prequestions = true)
        val base =
            history(
                rated(rulesPlan, NOT_USEFUL),
                rated(rulesPlan, NOT_USEFUL),
                rated(skimOnly, USEFUL),
                rated(fullReading, USEFUL),
                rated(fullReading, USEFUL),
                rated(questionsFull, USEFUL),
                rated(questionsFull, NOT_USEFUL),
            )
        // "Lecture complète": 2 useful, none against. Beats the skim (1 useful) and the questions (net 0, not proposed at all).
        assertEquals(fullReading, suggest(base).plan)
        assertEquals(suggest(base), suggest(base.reversed()))
        // Equal scores: the most recent one wins.
        val tied =
            history(
                rated(rulesPlan, NOT_USEFUL),
                rated(rulesPlan, NOT_USEFUL),
                rated(skimOnly, USEFUL, startedAt = 5_000),
                rated(fullReading, USEFUL, startedAt = 9_000),
            )
        assertEquals(fullReading, suggest(tied).plan)
        assertEquals(suggest(tied), suggest(tied.reversed()))
    }

    @Test
    fun listeningDoesNotMakeAnotherMethod() {
        val listened = rulesPlan.copy(listen = true)
        val s = suggest(history(rated(listened, NOT_USEFUL), rated(rulesPlan, NOT_USEFUL), rated(skimOnly, USEFUL)))
        assertTrue(s.personalized)
        assertFalse(s.plan.listen)
    }

    @Test
    fun aNarrativeIsNeverPersonalised() {
        val narrative = info(DocType.NARRATIVE, 80_000)
        val skim = ReadingPlan(reading = ReadingMode.SKIM)
        val plan = ReadingPlan()
        val history =
            listOf(
                session(DocType.NARRATIVE, goal, minutes, plan, NOT_USEFUL),
                session(DocType.NARRATIVE, goal, minutes, plan, NOT_USEFUL),
                session(DocType.NARRATIVE, goal, minutes, plan, NOT_USEFUL),
                session(DocType.NARRATIVE, goal, minutes, skim, USEFUL),
                session(DocType.NARRATIVE, goal, minutes, skim, USEFUL),
            )
        for (g in Goal.entries) {
            val s = coach.suggest(narrative, g, minutes, history.map { it.copy(goal = g) }, 230)
            assertFalse(s.personalized)
            assertTrue(s.plan.isPlainReading)
            assertEquals("Lecture normale", s.title)
        }
    }

    @Test
    fun aPersonalisedSuggestionStillHasEveryField() {
        val s = suggest(history(rated(rulesPlan, NOT_USEFUL), rated(rulesPlan, NOT_USEFUL), rated(fullReading, USEFUL)))
        assertTrue(s.personalized)
        assertTrue(s.estimatedMinutes >= 1)
        assertTrue(s.notes.any { it.contains("indicatives") })
        assertNotEquals(rulesPlan, s.plan)
        assertTrue(s.explanation.contains("Je vous propose"))
        assertTrue(s.explanation.contains("Aucune étude"))
        assertFalse(s.explanation.contains("**"))
    }
}
