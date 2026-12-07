package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Suggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionRulesTest {
    private val coach = LectioCoach()
    private val informative = listOf(DocType.SCIENTIFIC_ARTICLE, DocType.TEXTBOOK, DocType.REPORT, DocType.ESSAY, DocType.UNKNOWN)

    private fun suggest(
        type: DocType,
        goal: Goal,
        minutes: Int,
        words: Int = 3_000,
        wordsPerMinute: Int = 230,
    ): Suggestion = coach.suggest(info(type, words), goal, minutes, emptyList(), wordsPerMinute)

    private fun assertSkimOnly(plan: ReadingPlan) {
        assertEquals(ReadingMode.SKIM, plan.reading)
        assertFalse(plan.prequestions)
        assertFalse(plan.recall)
        assertFalse(plan.spacedReviews)
    }

    // ---- the seven rules of the table

    @Test
    fun rule1_triageOfAnyInformativeTextInShortTimeIsASkimOnly() {
        for (type in informative) {
            val suggestion = suggest(type, Goal.TRIAGE, 15)
            assertSkimOnly(suggestion.plan)
            assertEquals("Survol", suggestion.title)
            assertEquals(PlanFocus.WHOLE_DOCUMENT, suggestion.plan.focus)
        }
    }

    @Test
    fun rule2_aScientificArticleToUnderstandInMediumTimeGetsQuestionsThenSkimThenTargetedReading() {
        val suggestion = suggest(DocType.SCIENTIFIC_ARTICLE, Goal.UNDERSTAND, 30, words = 9_000)
        val plan = suggestion.plan
        assertTrue(plan.prequestions)
        assertEquals(ReadingMode.SKIM_THEN_TARGETED, plan.reading)
        assertFalse(plan.recall)
        assertFalse(plan.spacedReviews)
        assertEquals("Pré-questions, survol et lecture ciblée", suggestion.title)
    }

    @Test
    fun rule3_aScientificArticleToRetainInLongTimeGetsQuestionsReadingRecallAndReviews() {
        val suggestion = suggest(DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 60, words = 9_000)
        val plan = suggestion.plan
        assertTrue(plan.prequestions)
        assertEquals(ReadingMode.FULL, plan.reading)
        assertTrue(plan.recall)
        assertTrue(plan.spacedReviews)
        assertEquals("Pré-questions, lecture, rappel et révisions", suggestion.title)
    }

    @Test
    fun rule4_aTextbookToRetainInLongTimeGetsTheFullRoutine() {
        val suggestion = suggest(DocType.TEXTBOOK, Goal.RETAIN, 60, words = 20_000)
        val plan = suggestion.plan
        assertTrue(plan.prequestions)
        assertEquals(ReadingMode.SKIM_THEN_TARGETED, plan.reading)
        assertTrue(plan.recall)
        assertTrue(plan.spacedReviews)
        assertEquals("Routine complète", suggestion.title)
        assertEquals(
            listOf("PREQUESTIONS", "SKIM", "RECALL", "SPACED_REVIEW"),
            plan.techniques().map { it.name },
        )
        assertTrue(suggestion.notes.any { it.contains("n'a pas été testée telle quelle par la recherche") })
    }

    @Test
    fun rule5_aReportToUnderstandInShortTimeGetsASkimAndQuestionsOnTheKeySections() {
        val suggestion = suggest(DocType.REPORT, Goal.UNDERSTAND, 15, words = 6_000)
        val plan = suggestion.plan
        assertTrue(plan.prequestions)
        assertEquals(ReadingMode.SKIM, plan.reading)
        assertEquals(PlanFocus.KEY_SECTIONS, plan.focus)
        assertFalse(plan.recall)
        assertFalse(plan.spacedReviews)
        assertTrue(suggestion.explanation.contains("synthèse"))
    }

    @Test
    fun rule6_aLongDocumentInVeryShortTimeGetsASkimAndOffersToPlanTheRest() {
        for (type in informative) {
            for (goal in Goal.entries) {
                val suggestion = suggest(type, goal, 5, words = 9_000)
                assertTrue("$type $goal", suggestion.planTheRest)
                assertEquals("$type $goal", ReadingMode.SKIM, suggestion.plan.reading)
                assertFalse(suggestion.plan.recall)
                assertTrue(suggestion.estimatedMinutes <= 5)
                assertTrue(suggestion.notes.any { it.contains("planifier la suite") })
            }
        }
    }

    @Test
    fun rule6_doesNotApplyToADocumentThatFitsInTheTime() {
        val suggestion = suggest(DocType.SCIENTIFIC_ARTICLE, Goal.UNDERSTAND, 5, words = 600)
        assertFalse(suggestion.planTheRest)
    }

    @Test
    fun rule6_needsTheDocumentToBeSeveralTimesLongerThanTheTime() {
        // 1 000 words take about 4 minutes at 230 words per minute: not "several times" 5 minutes.
        assertFalse(suggest(DocType.ESSAY, Goal.TRIAGE, 5, words = 1_000).planTheRest)
        // The threshold is three times the time: 3 450 words take 15 minutes.
        assertTrue(suggest(DocType.ESSAY, Goal.TRIAGE, 5, words = 3_600).planTheRest)
        assertFalse(suggest(DocType.ESSAY, Goal.TRIAGE, 5, words = 3_000).planTheRest)
    }

    @Test
    fun theSlowerTheReaderTheSoonerADocumentIsLong() {
        assertFalse(suggest(DocType.ESSAY, Goal.TRIAGE, 5, words = 2_000, wordsPerMinute = 230).planTheRest)
        assertTrue(suggest(DocType.ESSAY, Goal.TRIAGE, 5, words = 2_000, wordsPerMinute = 120).planTheRest)
    }

    @Test
    fun rule7_aNarrativeNeverGetsATechnique() {
        for (goal in Goal.entries) {
            for (minutes in listOf(1, 5, 15, 30, 60, 240)) {
                for (words in listOf(0, 500, 90_000)) {
                    val suggestion = suggest(DocType.NARRATIVE, goal, minutes, words)
                    assertEquals("Lecture normale", suggestion.title)
                    assertTrue(suggestion.plan.isPlainReading)
                    assertTrue(suggestion.plan.techniques().isEmpty())
                    assertEquals(ReadingPlan(), suggestion.plan)
                }
            }
        }
    }

    @Test
    fun theNarrativeExplanationSaysWhyThereIsNoTechniqueAndOffersListening() {
        val text = suggest(DocType.NARRATIVE, Goal.RETAIN, 30, words = 80_000).explanation
        assertTrue(text.startsWith("Ce récit fait 80\u202F000 mots et vous avez 30 minutes."))
        assertTrue(text.contains("lecture normale"))
        assertTrue(text.contains("écoute"))
        assertTrue(text.contains("textes informatifs"))
    }

    // ---- the explanation

    @Test
    fun theExplanationFollowsTheModelOfTheDesign() {
        val suggestion =
            coach.suggest(
                info(DocType.SCIENTIFIC_ARTICLE, 9_000, hasAbstract = true, hasConclusion = true, figures = 4),
                Goal.TRIAGE,
                15,
                emptyList(),
                230,
            )
        val text = suggestion.explanation
        assertTrue(text, text.startsWith("Cet article scientifique fait 9\u202F000 mots et vous avez 15 minutes."))
        assertTrue(text, text.contains("Je vous propose un survol\u00A0: résumé, figures, conclusion et première phrase de chaque paragraphe."))
        assertTrue(text, text.contains("Les études montrent que cela aide à retenir les idées principales, mais pas les détails."))
        assertFalse(text.contains("**"))
    }

    @Test
    fun theExplanationNamesOnlyThePartsTheDocumentHas() {
        val bare = info(DocType.SCIENTIFIC_ARTICLE, 9_000, hasAbstract = false, hasConclusion = false, figures = 0)
        for (goal in Goal.entries) {
            for (minutes in listOf(5, 15, 30, 60)) {
                val suggestion = coach.suggest(bare, goal, minutes, emptyList(), 230)
                val all = (listOf(suggestion.explanation, suggestion.title) + suggestion.notes).joinToString(" ").lowercase()
                for (word in partWords) assertFalse("$goal $minutes mentions \"$word\": $all", all.contains(word))
            }
        }
        val text = coach.suggest(bare, Goal.TRIAGE, 15, emptyList(), 230).explanation
        assertTrue(text, text.contains("un survol\u00A0: première phrase de chaque paragraphe."))
    }

    @Test
    fun aReportIsToldItsSynthesisAndConclusionsNotAnAbstract() {
        val report = info(DocType.REPORT, 8_000, hasAbstract = true, hasConclusion = true, figures = 0)
        val text = coach.suggest(report, Goal.TRIAGE, 15, emptyList(), 230).explanation
        assertTrue(text, text.contains("synthèse"))
        assertTrue(text, text.contains("conclusions ou recommandations"))
        assertFalse(text, text.contains("résumé"))
    }

    @Test
    fun theKeySectionsAreNamedOnlyWhenTheyExist() {
        val withParts = coach.suggest(info(DocType.REPORT, 6_000), Goal.UNDERSTAND, 15, emptyList(), 230).explanation
        assertTrue(withParts, withParts.contains("un survol des parties clés (la synthèse et les conclusions ou recommandations)"))
        val without = coach.suggest(info(DocType.REPORT, 6_000, hasAbstract = false, hasConclusion = false), Goal.UNDERSTAND, 15, emptyList(), 230)
        assertEquals(PlanFocus.KEY_SECTIONS, without.plan.focus)
        assertTrue(without.explanation, without.explanation.contains("aucune partie qui fasse le point"))
    }

    @Test
    fun theExplanationUsesTheRealFiguresAndCompareTimeAndLength() {
        val text = coach.suggest(info(DocType.ESSAY, 12_345), Goal.UNDERSTAND, 5, emptyList(), 230).explanation
        assertTrue(text, text.startsWith("Cet essai fait 12\u202F345 mots et vous avez 5 minutes."))
        // 12 345 / 230 = 53.7: about 54 minutes.
        assertTrue(text, text.contains("environ 54 minutes"))
        val hour = coach.suggest(info(DocType.ESSAY, 40_000), Goal.TRIAGE, 60, emptyList(), 230).explanation
        assertTrue(hour, hour.contains("vous avez 1 heure."))
        assertTrue(hour, hour.contains("environ 2 h 54"))
        val one = coach.suggest(info(DocType.ESSAY, 1_000), Goal.TRIAGE, 1, emptyList(), 230).explanation
        assertTrue(one, one.contains("vous avez 1 minute."))
    }

    @Test
    fun aTypeNeverDetectedIsCalledAnInformativeText() {
        val text = suggest(DocType.UNKNOWN, Goal.TRIAGE, 15).explanation
        assertTrue(text, text.startsWith("Ce texte informatif fait 3\u202F000 mots"))
    }

    @Test
    fun theTypeInUseCountsNotTheDetectedOne() {
        val corrected = coach.suggest(info(DocType.NARRATIVE, 5_000, detected = DocType.SCIENTIFIC_ARTICLE), Goal.RETAIN, 60, emptyList(), 230)
        assertTrue(corrected.plan.isPlainReading)
    }

    @Test
    fun everyExplanationSaysWhatIsProposedWhyAndWhatTheStudiesShow() {
        for (type in informative) {
            for (goal in Goal.entries) {
                for (minutes in listOf(5, 15, 30, 60)) {
                    val s = suggest(type, goal, minutes, words = 9_000)
                    assertTrue("$type $goal $minutes: ${s.explanation}", s.explanation.contains("Je vous propose"))
                    assertTrue("$type $goal $minutes: ${s.explanation}", s.explanation.contains("Les études montrent") || s.explanation.contains("Aucune étude"))
                    // The comparison between the time and what a full reading needs.
                    assertTrue("$type $goal $minutes: ${s.explanation}", s.explanation.contains("en entier") || s.explanation.contains("tout lire"))
                }
            }
        }
    }

    // ---- notes

    @Test
    fun theNotesCarryTheHonestCaveats() {
        val routine = suggest(DocType.TEXTBOOK, Goal.RETAIN, 60, words = 20_000)
        assertTrue(routine.notes.any { it.contains("n'a pas été testée telle quelle par la recherche") })
        assertTrue(routine.notes.any { it.contains("Les pré-questions aident surtout à retenir ce sur quoi elles portent.") })
        assertTrue(routine.notes.any { it.contains("indicatives") })
        assertTrue(routine.notes.any { it.contains("indicatifs") })

        val skim = suggest(DocType.ESSAY, Goal.TRIAGE, 15)
        assertTrue(skim.notes.any { it.contains("Ce mode retient l'essentiel, pas les détails.") })
        assertFalse(skim.notes.any { it.contains("n'a pas été testée") })
        assertFalse(skim.notes.any { it.contains("pré-questions") })
        assertTrue(skim.notes.any { it.contains("indicatives") })
    }

    @Test
    fun importWarningsAreRepeatedHonestly() {
        val ocr = coach.suggest(info(DocType.REPORT, 4_000, warnings = setOf(ImportWarning.OCR_USED, ImportWarning.COMPLEX_LAYOUT)), Goal.TRIAGE, 15, emptyList(), 230)
        assertTrue(ocr.notes.any { it.contains("reconnaissance de caractères") })
        assertTrue(ocr.notes.any { it.contains("mise en page") })
    }

    // ---- the whole matrix: no gap

    @Test
    fun noCombinationFailsOrReturnsAnEmptyAnswer() {
        val minutesList = listOf(-5, 0, 1, 5, 9, 10, 15, 22, 23, 30, 45, 59, 60, 90, 240)
        val wordsList = listOf(0, 1, 120, 600, 2_000, 9_000, 60_000, 400_000)
        var count = 0
        for (type in DocType.entries) {
            for (goal in Goal.entries) {
                for (minutes in minutesList) {
                    for (words in wordsList) {
                        for (wpm in listOf(0, 120, 230, 400)) {
                            val where = "$type $goal $minutes min, $words words, $wpm wpm"
                            val s = coach.suggest(info(type, words, hasAbstract = words % 2 == 0, figures = words % 3), goal, minutes, emptyList(), wpm)
                            count++
                            assertTrue(where, s.title.isNotBlank())
                            assertTrue(where, s.ruleId.isNotBlank())
                            assertTrue(where, s.explanation.length > 60)
                            assertTrue(where, s.notes.isNotEmpty())
                            assertTrue(where, s.estimatedMinutes >= 0)
                            if (words > 0) assertTrue(where, s.estimatedMinutes >= 1)
                            assertFalse(where, s.personalized)
                            // Reviews are made from pre-questions, so a plan never has the first without the second.
                            if (s.plan.spacedReviews) assertTrue(where, s.plan.prequestions)
                            if (type == DocType.NARRATIVE) assertTrue(where, s.plan.isPlainReading) else assertFalse(where, s.ruleId == "narrative")
                            assertNoMarkdown(where, s.explanation)
                            assertEquals(where, s, coach.suggest(info(type, words, hasAbstract = words % 2 == 0, figures = words % 3), goal, minutes, emptyList(), wpm))
                        }
                    }
                }
            }
        }
        assertTrue(count > 5_000)
    }

    @Test
    fun theSuggestedPlanFitsTheTimeOrOffersToPlanTheRest() {
        for (type in informative) {
            for (goal in Goal.entries) {
                for (minutes in listOf(5, 15, 30, 60)) {
                    for (words in listOf(500, 3_000, 9_000, 40_000, 200_000)) {
                        val s = suggest(type, goal, minutes, words)
                        val raw = coach.estimateMinutes(info(type, words), s.plan, 230)
                        if (!s.planTheRest) {
                            assertTrue("$type $goal $minutes $words: $raw min planned", raw <= minutes * 1.25 + 1)
                        }
                        assertTrue("$type $goal $minutes $words: shows ${s.estimatedMinutes} min", s.estimatedMinutes <= maxOf(raw, 1))
                        if (s.planTheRest) assertTrue(s.estimatedMinutes <= minutes)
                    }
                }
            }
        }
    }

    @Test
    fun differentSituationsGetDifferentAnswers() {
        val plans = HashSet<ReadingPlan>()
        for (type in informative) for (goal in Goal.entries) for (minutes in listOf(5, 15, 30, 60)) plans.add(suggest(type, goal, minutes, 9_000).plan)
        assertTrue("only ${plans.size} distinct plans", plans.size >= 6)
    }

    @Test
    fun retainWithLittleTimeSkimsAndRecallsWithoutPromisingReviews() {
        val s = suggest(DocType.TEXTBOOK, Goal.RETAIN, 5, words = 800)
        assertEquals(ReadingMode.SKIM, s.plan.reading)
        assertTrue(s.plan.recall)
        assertFalse(s.plan.spacedReviews)
        assertTrue(s.explanation.contains("révisions espacées"))
    }

    @Test
    fun retainInShortTimeFocusesOnTheKeySectionsWhenTheTextIsTooLong() {
        val long = suggest(DocType.TEXTBOOK, Goal.RETAIN, 15, words = 9_000)
        assertEquals(PlanFocus.KEY_SECTIONS, long.plan.focus)
        assertTrue(long.plan.prequestions && long.plan.recall && long.plan.spacedReviews)
        val short = suggest(DocType.TEXTBOOK, Goal.RETAIN, 15, words = 1_500)
        assertEquals(PlanFocus.WHOLE_DOCUMENT, short.plan.focus)
        assertEquals("Routine complète", short.title)
    }

    @Test
    fun understandInLongTimeReadsEverythingWhenItFits() {
        val fits = suggest(DocType.ESSAY, Goal.UNDERSTAND, 60, words = 4_000)
        assertEquals(ReadingMode.FULL, fits.plan.reading)
        assertTrue(fits.plan.prequestions)
        val tooLong = suggest(DocType.ESSAY, Goal.UNDERSTAND, 60, words = 30_000)
        assertEquals(ReadingMode.SKIM_THEN_TARGETED, tooLong.plan.reading)
        assertTrue(tooLong.planTheRest)
    }

    @Test
    fun theTimeBucketsFollowTheDesign() {
        assertEquals(TimeBucket.VERY_SHORT, TimeBucket.of(5))
        assertEquals(TimeBucket.VERY_SHORT, TimeBucket.of(9))
        assertEquals(TimeBucket.SHORT, TimeBucket.of(10))
        assertEquals(TimeBucket.SHORT, TimeBucket.of(15))
        assertEquals(TimeBucket.SHORT, TimeBucket.of(22))
        assertEquals(TimeBucket.MEDIUM, TimeBucket.of(23))
        assertEquals(TimeBucket.MEDIUM, TimeBucket.of(30))
        assertEquals(TimeBucket.MEDIUM, TimeBucket.of(59))
        assertEquals(TimeBucket.LONG, TimeBucket.of(60))
        assertEquals(TimeBucket.LONG, TimeBucket.of(480))
        assertNotEquals(TimeBucket.of(5), TimeBucket.of(15))
    }
}

internal fun assertNoMarkdown(where: String, text: String) {
    assertFalse("$where: $text", text.contains("**") || text.contains("##") || text.contains('`') || text.contains("__"))
}

class SuggestionTypographyTest {
    private val coach = LectioCoach()

    @Test
    fun everySentenceKeepsFrenchTypography() {
        for (type in DocType.entries) {
            for (goal in Goal.entries) {
                for (minutes in listOf(5, 15, 30, 60)) {
                    for (words in listOf(900, 9_000, 300_000)) {
                        val s = coach.suggest(info(type, words), goal, minutes, emptyList(), 230)
                        for (text in listOf(s.title, s.explanation) + s.notes) {
                            assertNoTypographyMistake(text)
                            assertFalse(text, text.contains("  "))
                            assertEquals(text, text.trim())
                            assertNoMarkdown("$type $goal $minutes", text)
                        }
                        assertTrue(s.explanation.endsWith("."))
                        // Thousands are separated by a narrow no-break space, never by an ordinary one.
                        assertFalse(s.explanation, Regex("""\d \d{3}\b""").containsMatchIn(s.explanation))
                    }
                }
            }
        }
    }
}
