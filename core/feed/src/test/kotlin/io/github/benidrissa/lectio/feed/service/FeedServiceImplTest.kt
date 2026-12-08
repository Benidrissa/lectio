package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.AttemptGate
import io.github.benidrissa.lectio.feed.Contest
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.DefaultSurprisePolicy
import io.github.benidrissa.lectio.feed.ItemFactories
import io.github.benidrissa.lectio.feed.PointSource
import io.github.benidrissa.lectio.feed.Scoring
import io.github.benidrissa.lectio.feed.SurpriseDraw
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSourceKind
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedEventStore
import io.github.benidrissa.lectio.model.FeedSources
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.FeedOffer
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.LegacyCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.Scoreboard
import io.github.benidrissa.lectio.model.Surprise
import io.github.benidrissa.lectio.model.SurpriseKind
import io.github.benidrissa.lectio.model.SurprisePolicy
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FakeFeedSources
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.InMemoryFeedEventStore
import io.github.benidrissa.lectio.testing.typedAttempt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/** The service on an in-memory log, with invented facts. The verdicts are asked of inputs whose answer is not in doubt. */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedServiceImplTest {
    /** The library's review store, recording what the feed asked of it. */
    private class RecordingReviews(val inner: FakeReviews = FakeReviews()) : ReviewRepository by inner {
        val calls = ArrayList<Pair<Long, ReviewGrade>>()
        var suspendFirst = false
        val reviewedAt = HashMap<Long, Long>()
        var failure: Exception? = null

        override suspend fun review(cardId: Long, grade: ReviewGrade, now: Long) {
            if (suspendFirst) yield()
            calls += cardId to grade
            reviewedAt[cardId] = now
            failure?.let { throw it }
            inner.review(cardId, grade, now)
        }
    }

    /** Sources that follow the cards as the real ones do: a card that was reviewed has its last review moved to that moment. */
    private class FollowingSources(private val reviews: RecordingReviews) : FeedSources {
        override suspend fun snapshots(now: Long): List<FactSnapshot> =
            FeedSamples.snapshots().map { snapshot ->
                val at = snapshot.fact.cardId?.let { reviews.reviewedAt[it] }
                if (at == null) snapshot else snapshot.copy(legacy = snapshot.legacy?.copy(lastReviewedAt = at))
            }
    }

    /** A store that refuses the next append (or every write of a key) when asked, to cut a write in the middle. */
    private class FlakyStore(val inner: InMemoryFeedEventStore) : FeedEventStore by inner {
        var failNextAppend = false
        var failKvPut = false

        override suspend fun kvPut(key: String, value: String) {
            if (failKvPut) throw IllegalStateException("database is locked")
            inner.kvPut(key, value)
        }

        override suspend fun append(event: FeedEvent): Long {
            if (failNextAppend) {
                failNextAppend = false
                throw IllegalStateException("database is locked")
            }
            return inner.append(event)
        }
    }

    private val now = FeedSamples.NOW
    private val store = InMemoryFeedEventStore()
    private val sources = FakeFeedSources()
    private val reviews = RecordingReviews()
    /** A policy that draws nothing, so that no expectation of points can meet a gold card by chance. */
    private val noSurprise = SurprisePolicy { _, _ -> null }
    private val service = newService()

    private fun newService() = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now })

    private val rightAnswer = "Pendant le sommeil profond"
    private val wrongAnswer = "Les oiseaux migrateurs traversent le désert chaque printemps"

    private fun right(text: String = rightAnswer) = typedAttempt(text)

    private fun declined() = FeedAttempt(text = "Je ne sais pas", mode = AnswerMode.TYPED, confidence = null, declined = true)

    private suspend fun answer(item: FeedItem, attempt: FeedAttempt, at: Long = now) = service.submit(item, attempt, runId = 1, now = at)

    @Test
    fun aRightAnswerOnADueCardWritesOneEventAndTellsTheCardGood() = runTest {
        val outcome = answer(FeedSamples.item(0), right())

        assertEquals(Verdict.RIGHT, outcome.judgement.verdict)
        // The specification's example: 3 for a card, times 2.5 for a gap of 8 days (7.5, half up: 8), plus 1 for the bet won.
        assertEquals(9, outcome.event.points)
        assertEquals(outcome.lines.sumOf { it.points }, outcome.event.points)
        assertEquals(listOf(outcome.event), store.all())
        assertEquals(listOf(100L to ReviewGrade.GOOD), reviews.calls)
        assertNull(outcome.requeue)
        assertNull(outcome.rejectedReason)
        assertEquals(FeedSamples.fact(0).sentence, outcome.source)
    }

    @Test
    fun theEventIsFullyFilled() = runTest {
        val item = FeedSamples.item(0)
        val event = answer(item, right().copy(elapsedMs = 4_200), at = now).event

        assertTrue(event.id > 0)
        assertEquals(now, event.at)
        assertEquals(DayClock.dayOf(now, ZoneOffset.UTC), event.day)
        assertEquals(item.fact.id, event.factId)
        assertEquals(item.key, event.itemKey)
        assertEquals(item.fact.documentId, event.documentId)
        assertEquals(4, event.words)
        assertEquals(4_200L, event.durationMs)
        assertEquals(1L, event.runId)
        assertEquals(event.day * 1000 + 1, event.seed)
        assertNotEquals(0L, event.textHash)
        assertEquals(8f, event.gapDays)
        assertEquals(AttemptGate.hash(rightAnswer), event.textHash)
        assertEquals(EvidenceClass.RULES, event.evidence)
    }

    @Test
    fun theLevelAndTheAnchorPointsAreThoseOfTheEngine() = runTest {
        val outcome = answer(FeedSamples.item(0), right())

        // An old card is TRIED; a right answer after 8 days pays RECALLED (2) and RETAINED_7 (10).
        assertEquals(FactLevel.TRIED, outcome.levelFrom)
        assertEquals(FactLevel.RETAINED_7, outcome.levelTo)
        assertEquals(12, outcome.event.anchorPoints)
        assertEquals(12, outcome.board.anchorPoints)
    }

    @Test
    fun theGapIsMeasuredBeforeTheCardIsWritten() = runTest {
        val following = FollowingSources(reviews)
        val followingService = FeedServiceImpl(store, following, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now })

        val first = followingService.submit(FeedSamples.item(0), right(), runId = 1, now = now)

        assertEquals(listOf(100L to ReviewGrade.GOOD), reviews.calls)
        assertEquals(8f, first.event.gapDays)
        assertEquals(FactLevel.RETAINED_7, first.levelTo)
        // Once the card was written the sources show its last review at this moment, and the level is still the one given.
        assertEquals(now, following.snapshots(now).first { it.fact.id == FeedSamples.fact(0).id }.legacy?.lastReviewedAt)
        assertEquals(FactLevel.RETAINED_7, followingService.facts().first { it.factId == FeedSamples.fact(0).id }.level)
    }

    @Test
    fun theRankOfTheDayAndTheSeedCountValidAttemptsOnly() = runTest {
        val day = DayClock.dayOf(now, ZoneOffset.UTC)

        val refused = answer(FeedSamples.item(0), typedAttempt("   "))
        val first = answer(FeedSamples.item(0), right())
        val second = answer(FeedSamples.item(1), typedAttempt("Il les rejoue"), at = now + 1_000)

        assertEquals(Verdict.REJECTED, refused.judgement.verdict)
        assertEquals(day * 1000 + 1, refused.event.seed)
        assertEquals(day * 1000 + 1, first.event.seed)
        assertEquals(Verdict.RIGHT, second.judgement.verdict)
        assertEquals(day * 1000 + 2, second.event.seed)
        assertEquals(2, second.board.validAttemptsToday)
    }

    @Test
    fun aRejectedAnswerKeepsItsHashAndADeclinedOneHasNone() = runTest {
        val refused = answer(FeedSamples.item(0), typedAttempt("oui"))
        val declined = answer(FeedSamples.item(1), declined())

        assertEquals(Verdict.REJECTED, refused.judgement.verdict)
        assertEquals(AttemptGate.hash("oui"), refused.event.textHash)
        assertEquals(0L, declined.event.textHash)
    }

    @Test
    fun theSameTextOnAnotherFactIsRefused() = runTest {
        answer(FeedSamples.item(0), right())

        val again = answer(FeedSamples.item(1), right(), at = now + 1_000)

        assertEquals(Verdict.REJECTED, again.judgement.verdict)
    }

    @Test
    fun aWrongAnswerTellsTheCardForgotAndComesBackOnce() = runTest {
        val item = FeedSamples.item(0)
        val outcome = answer(item, typedAttempt(wrongAnswer))

        assertEquals(Verdict.WRONG, outcome.judgement.verdict)
        assertEquals(listOf(100L to ReviewGrade.FORGOT), reviews.calls)
        val again = outcome.requeue
        assertNotNull(again)
        assertEquals(Freshness.RELEARN, again!!.freshness)
        assertNotEquals(item.key, again.key)
        assertEquals(item.fact, again.fact)
        assertEquals(item.prompt, again.prompt)
    }

    @Test
    fun aSecondChanceIsOfferedOncePerFactAndPerDay() = runTest {
        val item = FeedSamples.item(0)

        val missed = answer(item, typedAttempt(wrongAnswer))
        val missedAgain = answer(missed.requeue!!, typedAttempt("Les poissons nagent dans la mer ouverte"), at = now + 1_000)
        val thirdTime = answer(item, typedAttempt("Un autre texte sans rapport avec la question"), at = now + 2_000)

        assertNull(missedAgain.requeue)
        assertNull(thirdTime.requeue)
    }

    @Test
    fun aDeclinedAnswerPaysNothingTellsTheCardForgotAndComesBack() = runTest {
        val outcome = answer(FeedSamples.item(0), declined())

        assertEquals(Verdict.DECLINED, outcome.judgement.verdict)
        assertEquals(EvidenceClass.RULES, outcome.event.evidence)
        assertEquals(0, outcome.event.points)
        assertTrue(outcome.lines.isEmpty())
        assertEquals(listOf(100L to ReviewGrade.FORGOT), reviews.calls)
        assertEquals(Freshness.RELEARN, outcome.requeue?.freshness)
    }

    @Test
    fun anEarlyRightAnswerDoesNotTouchTheCard() = runTest {
        val outcome = answer(FeedSamples.item(0, Freshness.EARLY), right())

        assertEquals(Verdict.RIGHT, outcome.judgement.verdict)
        assertTrue(reviews.calls.isEmpty())
        assertEquals(1, store.all().size)
    }

    @Test
    fun anEarlyWrongAnswerStillTellsTheCardForgot() = runTest {
        answer(FeedSamples.item(0, Freshness.EARLY), typedAttempt(wrongAnswer))

        assertEquals(listOf(100L to ReviewGrade.FORGOT), reviews.calls)
    }

    @Test
    fun aSecondChanceNeverTouchesTheCardAndDoesNotComeBack() = runTest {
        val item = FeedSamples.item(0, Freshness.RELEARN)

        val missed = answer(item, typedAttempt(wrongAnswer))
        val found = answer(item, right())

        assertEquals(Verdict.WRONG, missed.judgement.verdict)
        assertNull(missed.requeue)
        assertEquals(Verdict.RIGHT, found.judgement.verdict)
        assertTrue(reviews.calls.isEmpty())
        assertEquals(2, store.all().size)
    }

    @Test
    fun aRejectedAnswerIsWrittenWithNoPointsAndDoesNotTouchTheCard() = runTest {
        val outcome = answer(FeedSamples.item(0), typedAttempt("   "))

        assertEquals(Verdict.REJECTED, outcome.judgement.verdict)
        assertEquals(0, outcome.event.points)
        assertNotNull(outcome.rejectedReason)
        assertNull(outcome.requeue)
        assertFalse(outcome.contestable)
        assertEquals(listOf(outcome.event), store.all())
        assertTrue(reviews.calls.isEmpty())
    }

    @Test
    fun anAnswerGivenWithTheSourceVisibleIsRejected() = runTest {
        val outcome = answer(FeedSamples.item(0), right().copy(sourceVisible = true))

        assertEquals(Verdict.REJECTED, outcome.judgement.verdict)
        assertEquals(0, outcome.event.points)
        assertNotNull(outcome.rejectedReason)
        assertTrue(reviews.calls.isEmpty())
    }

    @Test
    fun aFactWithoutACardNeverCallsReview() = runTest {
        val item = FeedSamples.item(0)
        val loose = item.copy(fact = item.fact.copy(cardId = null))

        answer(loose, right())
        answer(loose, typedAttempt(wrongAnswer))
        answer(loose, declined())

        assertEquals(3, store.all().size)
        assertTrue(reviews.calls.isEmpty())
    }

    @Test
    fun aReviewThatFailsDoesNotFailTheAnswer() = runTest {
        reviews.failure = IllegalStateException("database is locked")

        val outcome = answer(FeedSamples.item(0), right())

        assertEquals(Verdict.RIGHT, outcome.judgement.verdict)
        assertEquals(listOf(outcome.event), store.all())
        assertEquals(1, reviews.calls.size)
    }

    @Test
    fun inSelfModeTheSelfGradeIsTheVerdictAndTheEvidenceIsSelf() = runTest {
        service.updatePrefs { it.copy(judgeMode = JudgeMode.SELF) }

        val outcome = answer(FeedSamples.item(0), right().copy(selfGrade = Verdict.PARTIAL))
        val silent = answer(FeedSamples.item(1), typedAttempt(wrongAnswer))

        assertEquals(Verdict.PARTIAL, outcome.judgement.verdict)
        assertEquals(EvidenceClass.SELF, outcome.event.evidence)
        assertFalse(outcome.contestable)
        assertEquals(Verdict.WRONG, silent.judgement.verdict)
    }

    @Test
    fun inSelfModeAMissKeepsTheCoverageAndTheWordsOfTheRules() = runTest {
        service.updatePrefs { it.copy(judgeMode = JudgeMode.SELF) }

        val outcome = answer(FeedSamples.item(0), right().copy(selfGrade = Verdict.WRONG))

        assertEquals(Verdict.WRONG, outcome.event.verdict)
        assertEquals(EvidenceClass.SELF, outcome.event.evidence)
        assertTrue(outcome.event.coverage > 0f)
        assertTrue(outcome.judgement.matched.isNotEmpty())
    }

    @Test
    fun aCancellationBetweenTheEventAndTheCardLosesNeitherWrite() = runTest {
        lateinit var outer: kotlinx.coroutines.Job
        val cutting =
            object : FeedEventStore by store {
                override suspend fun append(event: FeedEvent): Long = store.append(event).also { outer.cancel() }
            }
        val cut = FeedServiceImpl(cutting, sources, reviews, zone = { ZoneOffset.UTC }, dispatcher = Dispatchers.Unconfined, clock = { now })
        reviews.suspendFirst = true

        val job = launch(Dispatchers.Unconfined, start = kotlinx.coroutines.CoroutineStart.LAZY) { cut.submit(FeedSamples.item(0), right(), runId = 1, now = now) }
        outer = job
        job.start()
        job.join()

        assertEquals(1, store.all().size)
        assertEquals(listOf(100L to ReviewGrade.GOOD), reviews.calls)
    }

    @Test
    fun aCardReviewedSinceTheRunIsNotToldGoodASecondTime() = runTest {
        // The run is made with the card as it was; the person then reviews it in the Révisions tab, and answers it here after.
        service.nextRun(now)
        sources.snapshots =
            FeedSamples.snapshots().map { snapshot ->
                if (snapshot.fact.id == FeedSamples.fact(0).id) {
                    snapshot.copy(legacy = snapshot.legacy?.let { it.copy(reviews = it.reviews + 1, lastReviewedAt = now - 1_000, dueAt = now + 3 * FeedSamples.DAY) })
                } else {
                    snapshot
                }
            }

        answer(FeedSamples.item(0), right())
        assertTrue(reviews.calls.isEmpty())

        answer(FeedSamples.item(0), typedAttempt(wrongAnswer))
        assertEquals(listOf(100L to ReviewGrade.FORGOT), reviews.calls)
    }

    @Test
    fun aNewCardIsToldGoodAlthoughItsFirstDueDateIsAhead() = runTest {
        // A card that was never reviewed is due the day after its creation: asked as new and answered right, it is reviewed.
        sources.snapshots =
            FeedSamples.snapshots().map { snapshot ->
                if (snapshot.fact.id == FeedSamples.fact(2).id) {
                    snapshot.copy(legacy = LegacyCard(step = 0, reviews = 0, lastReviewedAt = null, dueAt = now + FeedSamples.DAY))
                } else {
                    snapshot
                }
            }
        service.nextRun(now)

        answer(FeedSamples.item(2, Freshness.NEW), typedAttempt(FeedSamples.fact(2).answer.orEmpty()))

        assertEquals(listOf(102L to ReviewGrade.GOOD), reviews.calls)
    }

    @Test
    fun theTextOfAnAttemptIsStoredNowhere() = runTest {
        val secret = "Zébulon traverse la banquise avec un parapluie"
        val outcome = answer(FeedSamples.item(0), typedAttempt(secret))
        service.nextRun(now)

        val everything =
            listOf(outcome.toString(), store.all().toString(), store.kvGet("prefs").orEmpty(), store.kvGet("run_seq").orEmpty(), store.kvGet("skips").orEmpty(), store.supply().toString())
        assertTrue(everything.none { it.contains("Zébulon") || it.contains("parapluie") })
        assertEquals(7, store.all().single().words)
    }

    @Test
    fun aContestMarksTheOriginalAndAppendsOneCorrectingRow() = runTest {
        val id = store.append(wrongByRules(coverage = 0.4f))

        service.contest(id)

        val log = store.all()
        assertEquals(2, log.size)
        assertTrue(log[0].contested)
        val correcting = log[1]
        assertTrue(Contest.isCorrection(correcting))
        assertEquals(Verdict.REJECTED, correcting.verdict)
        assertEquals("contest:$id", correcting.itemKey)
        assertEquals(log[0].factId, correcting.factId)
        assertEquals(log[0].seed, correcting.seed)
        assertEquals(log[0].gapDays, correcting.gapDays)
        assertEquals(0, correcting.anchorPoints)
        assertEquals(Scoring.contestDelta(log[0], 1), correcting.points)
        assertTrue(correcting.points > 0)
    }

    @Test
    fun aContestCutBeforeTheCorrectionLosesNothingAndARetryAppendsOnce() = runTest {
        val flaky = FlakyStore(store)
        val cut = FeedServiceImpl(flaky, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now })
        val id = store.append(wrongByRules(coverage = 0.4f))

        flaky.failNextAppend = true
        try {
            cut.contest(id)
        } catch (e: IllegalStateException) {
            // The write failed: the original must still be open to a contest.
        }
        assertFalse(store.all().single().contested)

        cut.contest(id)
        cut.contest(id)

        assertEquals(2, store.all().size)
        assertTrue(store.all().first().contested)
    }

    @Test
    fun aCorrectionAlreadyWrittenIsNotAppendedAgain() = runTest {
        val id = store.append(wrongByRules(coverage = 0.4f))
        store.append(Contest.correction(store.all().single(), store.all()))

        service.contest(id)

        assertEquals(2, store.all().size)
        assertTrue(store.all().first().contested)
    }

    @Test
    fun aSecondContestOfTheSameEventChangesNothing() = runTest {
        val id = store.append(wrongByRules(coverage = 0.4f))
        service.contest(id)

        service.contest(id)
        service.contest(2)

        assertEquals(2, store.all().size)
    }

    @Test
    fun anEventThatCannotBeContestedIsLeftAlone() = runTest {
        val noContent = store.append(wrongByRules(coverage = 0.05f))
        val selfGraded = store.append(wrongByRules(coverage = 0.4f).copy(evidence = EvidenceClass.SELF))
        val right = store.append(wrongByRules(coverage = 0.9f).copy(verdict = Verdict.RIGHT))

        listOf(noContent, selfGraded, right, 99L).forEach { service.contest(it) }

        assertEquals(3, store.all().size)
        assertTrue(store.all().none { it.contested })
    }

    @Test
    fun skippingTwiceLeavesTheFactOutOfTheNextRunOfThatDay() = runTest {
        val item = FeedSamples.item(0)
        assertTrue(service.nextRun(now, size = 10).items.any { it.fact.id == item.fact.id })

        service.skip(item)
        assertTrue(service.nextRun(now, size = 10).items.any { it.fact.id == item.fact.id })
        service.skip(item)

        assertTrue(service.nextRun(now, size = 10).items.none { it.fact.id == item.fact.id })
        assertTrue(store.all().isEmpty())
        // The next day the fact is back.
        assertTrue(service.nextRun(now + 2 * FeedSamples.DAY, size = 10).items.any { it.fact.id == item.fact.id })
    }

    @Test
    fun aFactFlaggedUselessNeverComesBackAndTheLibraryIsUntouched() = runTest {
        val item = FeedSamples.item(0)
        reviews.inner.seed()
        val before = reviews.inner.all.value
        assertTrue(service.nextRun(now, size = 10).items.any { it.fact.id == item.fact.id })

        service.flagUseless(item)

        assertTrue(service.nextRun(now, size = 10).items.none { it.fact.id == item.fact.id })
        assertTrue(service.nextRun(now + 30 * FeedSamples.DAY, size = 10).items.none { it.fact.id == item.fact.id })
        assertTrue(store.all().isEmpty())
        assertTrue(reviews.calls.isEmpty())
        assertEquals(before, reviews.inner.all.value)
    }

    @Test
    fun theFirstRunOfADayRecordsWhatThereWasToRetrieveNotTheSizeOfTheRun() = runTest {
        val first = service.nextRun(now, size = 5)
        val day = DayClock.dayOf(now, ZoneOffset.UTC)
        assertEquals(5, first.payableCount)
        assertEquals(mapOf(day to 6), store.supply())

        sources.snapshots = sources.snapshots.take(2)
        service.nextRun(now + 1_000, size = 5)

        assertEquals(mapOf(day to 6), store.supply())
    }

    @Test
    fun theSupplyLeavesOutRestingFactsAndIdeasThatCannotBeAsked() = runTest {
        val resting = FactSnapshot(FeedSamples.fact(0), LegacyCard(step = 2, reviews = 3, lastReviewedAt = now - FeedSamples.DAY, dueAt = now + 20 * FeedSamples.DAY))
        // A sentence too short to give a blank: the idea cannot be asked as a card nor as a blank.
        val recallIdea = FeedSamples.fact(6).copy(sentence = "Dormir aide.", question = null, answer = null, cardId = null, questionId = null, source = FactSourceKind.RECALL_IDEA)
        sources.snapshots = listOf(resting, FactSnapshot(FeedSamples.fact(1)), FactSnapshot(recallIdea))

        service.nextRun(now, size = 5)

        assertEquals(mapOf(DayClock.dayOf(now, ZoneOffset.UTC) to 1), store.supply())
    }

    @Test
    fun aQuestionWithAnAnswerAndNoCardIsAskedAsANewCardAndARecallIdeaAsABlank() = runTest {
        val question = FeedSamples.fact(2).copy(cardId = null, source = FactSourceKind.QUESTION)
        val recallIdea = FeedSamples.fact(3).copy(question = null, answer = null, cardId = null, questionId = null, source = FactSourceKind.RECALL_IDEA)
        sources.snapshots = listOf(FactSnapshot(question), FactSnapshot(recallIdea))

        val run = service.nextRun(now, size = 5)

        assertEquals(2, run.items.size)
        val card = run.items.single { it.fact.id == question.id }
        assertEquals(ItemKind.CARD, card.kind)
        assertEquals(Freshness.NEW, card.freshness)
        val blank = run.items.single { it.fact.id == recallIdea.id }
        assertEquals(ItemKind.CLOZE, blank.kind)
        assertEquals(Freshness.NEW, blank.freshness)
        assertTrue(run.exhausted)
    }

    @Test
    fun aLibraryWithNoFactGivesAnExhaustedEmptyRun() = runTest {
        sources.snapshots = emptyList()

        val run = service.nextRun(now)

        assertTrue(run.items.isEmpty())
        assertTrue(run.exhausted)
        assertEquals(0, run.payableCount)
        assertFalse(run.reprise)
    }

    @Test
    fun aPauseSetNowIsDatedFromNowAndOtherChangesLeaveItAlone() = runTest {
        service.updatePrefs { it.copy(pausedUntil = now + 3 * FeedSamples.DAY) }
        assertEquals(now, service.prefs().pausedFrom)
        assertEquals(now + 3 * FeedSamples.DAY, service.prefs().pausedUntil)

        val later = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now + FeedSamples.DAY })
        later.updatePrefs { it.copy(sober = true) }
        assertEquals(now, later.prefs().pausedFrom)

        later.updatePrefs { it.copy(pausedUntil = 0) }
        assertEquals(now, later.prefs().pausedFrom)
    }

    @Test
    fun theRunIdsCountUp() = runTest {
        val first = service.nextRun(now)
        val second = service.nextRun(now + 1_000)

        assertEquals(1L, first.id)
        assertEquals(2L, second.id)
    }

    @Test
    fun theFirstRunSetsTheFirstDayOfUseOnce() = runTest {
        assertEquals(0L, service.prefs().firstUseDay)

        service.nextRun(now)
        service.nextRun(now + 3 * FeedSamples.DAY)

        assertEquals(DayClock.dayOf(now, ZoneOffset.UTC), service.prefs().firstUseDay)
    }

    @Test
    fun theNextAppointmentIsTheChosenOneWhenItIsAhead() = runTest {
        val chosen = now + 3 * FeedSamples.DAY
        service.updatePrefs { it.copy(appointmentAt = chosen) }

        val run = service.nextRun(now)

        assertEquals(chosen, run.nextAppointmentAt)
        assertTrue(run.nextAppointmentCount >= 0)
    }

    @Test
    fun withoutAChosenMomentTheNextAppointmentIsTheMorningOfTheFirstDueDate() = runTest {
        val due = now + 3 * FeedSamples.DAY + 5 * Thresholds.HOUR_MILLIS
        sources.snapshots = listOf(FactSnapshot(FeedSamples.fact(0), LegacyCard(step = 1, reviews = 2, lastReviewedAt = now - FeedSamples.DAY, dueAt = due)))

        val run = service.nextRun(now)

        val at = run.nextAppointmentAt
        assertNotNull(at)
        val local = Instant.ofEpochMilli(at!!).atZone(ZoneOffset.UTC)
        assertEquals(8, local.hour)
        assertEquals(0, local.minute)
        assertTrue(at >= due && at - due < FeedSamples.DAY)
        assertEquals(1, run.nextAppointmentCount)
    }

    @Test
    fun withNothingAheadAndNothingKnownThereIsNoAppointment() = runTest {
        sources.snapshots = emptyList()

        val run = service.nextRun(now)

        assertNull(run.nextAppointmentAt)
        assertEquals(0, run.nextAppointmentCount)
        assertTrue(run.items.isEmpty())
    }

    @Test
    fun preferencesSurviveANewServiceOnTheSameStore() = runTest {
        service.updatePrefs { it.copy(goal = DailyGoal.STEADY, sober = true) }

        val again = newService().prefs()

        assertEquals(DailyGoal.STEADY, again.goal)
        assertTrue(again.sober)
    }

    @Test
    fun withNothingSavedThePreferencesAreTheDefaults() = runTest {
        assertEquals(EngagementPrefs(), service.prefs())
    }

    @Test
    fun theBoardEmitsAfterASubmit() = runTest {
        val seen = ArrayList<Scoreboard>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { service.board.toList(seen) }
        advanceUntilIdle()

        val outcome = answer(FeedSamples.item(0), right())
        advanceUntilIdle()

        assertTrue(seen.isNotEmpty())
        assertEquals(outcome.board, seen.last())
        assertTrue(seen.last().todayPoints >= outcome.event.points)
    }

    @Test
    fun theFactsAndTheEventsAreTheStatesAndTheLog() = runTest {
        val outcome = answer(FeedSamples.item(0), right())

        assertEquals(listOf(outcome.event), service.events())
        assertEquals(FeedSamples.snapshots().map { it.fact.id }.toSet(), service.facts().map { it.factId }.toSet())
    }

    @Test
    fun aPauseCancelledEarlyStopsNowAndKeepsItsStart() = runTest {
        service.updatePrefs { it.copy(pausedUntil = now + 5 * FeedSamples.DAY) }
        val later = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now + 2 * FeedSamples.DAY })

        later.updatePrefs { it.copy(pausedUntil = 0) }

        assertEquals(now + 2 * FeedSamples.DAY, later.prefs().pausedUntil)
        assertEquals(now, later.prefs().pausedFrom)

        // A transform that ends it at a moment already past is the same cancellation.
        service.updatePrefs { it.copy(pausedUntil = now + 5 * FeedSamples.DAY) }
        later.updatePrefs { it.copy(pausedUntil = now - 1) }
        assertEquals(now + 2 * FeedSamples.DAY, later.prefs().pausedUntil)
        assertEquals(now, later.prefs().pausedFrom)
    }

    @Test
    fun aPauseExtendedWhileItRunsKeepsItsStart() = runTest {
        service.updatePrefs { it.copy(pausedUntil = now + 3 * FeedSamples.DAY) }
        val later = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now + FeedSamples.DAY })

        later.updatePrefs { it.copy(pausedUntil = now + 6 * FeedSamples.DAY) }

        assertEquals(now + 6 * FeedSamples.DAY, later.prefs().pausedUntil)
        assertEquals(now, later.prefs().pausedFrom)
    }

    @Test
    fun aPauseThatAlreadyEndedIsLeftAsTheTransformSaysAndANewOneStartsNow() = runTest {
        service.updatePrefs { it.copy(pausedUntil = now + FeedSamples.DAY) }
        val later = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now + 3 * FeedSamples.DAY })

        later.updatePrefs { it.copy(pausedUntil = 0) }
        assertEquals(0L, later.prefs().pausedUntil)
        assertEquals(now, later.prefs().pausedFrom)

        later.updatePrefs { it.copy(pausedUntil = now + 5 * FeedSamples.DAY) }
        assertEquals(now + 3 * FeedSamples.DAY, later.prefs().pausedFrom)
    }

    @Test
    fun aTransformThatLeavesThePauseAloneLeavesItAlone() = runTest {
        service.updatePrefs { it.copy(pausedUntil = now + 3 * FeedSamples.DAY) }
        val later = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now + FeedSamples.DAY })

        later.updatePrefs { it.copy(sober = true) }

        assertEquals(now + 3 * FeedSamples.DAY, later.prefs().pausedUntil)
        assertEquals(now, later.prefs().pausedFrom)
        assertTrue(later.prefs().sober)
    }

    @Test
    fun theGapComesFromTheCardAsItIsAtTheAnswerNotAsItWasAtTheRun() = runTest {
        service.nextRun(now)
        // Between the run and the answer the person reviewed the card in the Fiches tab, one day ago.
        sources.snapshots =
            FeedSamples.snapshots().map { snapshot ->
                if (snapshot.fact.id == FeedSamples.fact(0).id) snapshot.copy(legacy = snapshot.legacy?.copy(lastReviewedAt = now - FeedSamples.DAY)) else snapshot
            }

        val outcome = answer(FeedSamples.item(0), right())

        assertEquals(1f, outcome.event.gapDays)
    }

    @Test
    fun anAnswerWhoseWriteFailsLeavesTheCardAloneAndTheErrorReachesTheCaller() = runTest {
        val flaky = FlakyStore(store)
        val failing = FeedServiceImpl(flaky, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now })
        flaky.failNextAppend = true

        var thrown: IllegalStateException? = null
        try {
            failing.submit(FeedSamples.item(0), right(), runId = 1, now = now)
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertNotNull(thrown)
        assertTrue(reviews.calls.isEmpty())
        assertTrue(store.all().isEmpty())
        // The service is not stuck: the next answer goes through.
        assertEquals(Verdict.RIGHT, failing.submit(FeedSamples.item(0), right(), runId = 1, now = now).judgement.verdict)
    }

    @Test
    fun aSourceThatFailsFailsTheRunWithoutBlockingTheNextOne() = runTest {
        val broken = object : FeedSources {
            var fail = true
            override suspend fun snapshots(now: Long): List<FactSnapshot> = if (fail) throw IllegalStateException("library unavailable") else FeedSamples.snapshots()
        }
        val failing = FeedServiceImpl(store, broken, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now })

        var thrown: IllegalStateException? = null
        try {
            failing.nextRun(now)
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertNotNull(thrown)
        assertTrue(store.supply().isEmpty())
        broken.fail = false
        assertFalse(failing.nextRun(now).items.isEmpty())
    }

    @Test
    fun preferencesThatCannotBeWrittenStayAsTheyWere() = runTest {
        service.updatePrefs { it.copy(sober = true) }
        val flaky = FlakyStore(store)
        val failing = FeedServiceImpl(flaky, sources, reviews, zone = { ZoneOffset.UTC }, surprises = noSurprise, dispatcher = Dispatchers.Unconfined, clock = { now })
        flaky.failKvPut = true

        var thrown: IllegalStateException? = null
        try {
            failing.updatePrefs { it.copy(sober = false, goal = DailyGoal.values().last()) }
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertNotNull(thrown)
        flaky.failKvPut = false
        assertTrue(failing.prefs().sober)
        assertEquals(EngagementPrefs().goal, failing.prefs().goal)
    }

    @Test
    fun theCorrectingRowIsExactlyTheEnginesWithNothingRewritten() = runTest {
        val id = store.append(wrongByRules(coverage = 0.4f))
        val expected = Contest.correction(store.all().single(), store.all())

        service.contest(id)

        assertEquals(expected, store.all()[1].copy(id = 0))
    }

    /** A fact without question whose sentence has exactly one figure and eleven words: the figure is the blank, whatever the seed. */
    private val blankFact =
        FeedSamples.fact(3).copy(
            sentence = "La mémoire de travail garde environ 4 éléments à la fois.",
            question = null, answer = null, cardId = null, questionId = null, source = FactSourceKind.RECALL_IDEA,
        )

    private fun blankItem(freshness: Freshness = Freshness.DUE): FeedItem = ItemFactories.make(FactSnapshot(blankFact), ItemKind.CLOZE, freshness, now, 1)!!

    private val alwaysGold = SurprisePolicy { _, _ -> Surprise(SurpriseKind.GOLD_CARD, SurpriseDraw.GOLD_TEXT) }

    private fun serviceWith(policy: SurprisePolicy) = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, surprises = policy, dispatcher = Dispatchers.Unconfined, clock = { now })

    /** The sources of the test, with the old card of fact 0 last reviewed [days] days before now. */
    private fun lastSeenDaysBefore(days: Int) {
        sources.snapshots =
            FeedSamples.snapshots().map { snapshot ->
                if (snapshot.fact.id == FeedSamples.fact(0).id) snapshot.copy(legacy = snapshot.legacy?.copy(lastReviewedAt = now - days * FeedSamples.DAY)) else snapshot
            }
    }

    @Test
    fun theServiceUsesTheDefaultPolicyWhenNoneIsGiven() = runTest {
        lastSeenDaysBefore(47)
        val byDefault = FeedServiceImpl(store, sources, reviews, zone = { ZoneOffset.UTC }, dispatcher = Dispatchers.Unconfined, clock = { now })

        val outcome = byDefault.submit(FeedSamples.item(0), right(), runId = 1, now = now)

        assertEquals(SurpriseKind.MEMORY_RETURN, outcome.surprise?.kind)
    }

    @Test
    fun aRightAnswerOnAFactLastSeen47DaysBeforeReturnsAMemoryReturnAndNeverAGoldCardToo() = runTest {
        lastSeenDaysBefore(47)

        val outcome = serviceWith(DefaultSurprisePolicy).submit(FeedSamples.item(0), right(), runId = 1, now = now)

        assertEquals(47f, outcome.event.gapDays)
        assertEquals(SurpriseKind.MEMORY_RETURN, outcome.surprise?.kind)
        assertTrue(outcome.surprise!!.text.contains("47"))
        assertFalse(outcome.event.gold)
        assertTrue(outcome.lines.none { it.label == PointSource.GOLD.label })
    }

    @Test
    fun aWrongAnswerGivenWithSureReturnsAHypercorrection() = runTest {
        val outcome = serviceWith(DefaultSurprisePolicy).submit(FeedSamples.item(0), typedAttempt(wrongAnswer), runId = 1, now = now)

        assertEquals(Verdict.WRONG, outcome.judgement.verdict)
        assertEquals(SurpriseKind.HYPERCORRECTION, outcome.surprise?.kind)
        assertFalse(outcome.event.gold)
    }

    @Test
    fun withAPolicyThatAlwaysDrawsGoldARightAnswerIsStoredGoldWithTheGoldLine() = runTest {
        val outcome = serviceWith(alwaysGold).submit(FeedSamples.item(0), right(), runId = 1, now = now)

        assertEquals(Verdict.RIGHT, outcome.judgement.verdict)
        assertEquals(SurpriseKind.GOLD_CARD, outcome.surprise?.kind)
        assertTrue(outcome.event.gold)
        assertTrue(store.all().single().gold)
        val gold = outcome.lines.single { it.label == PointSource.GOLD.label }
        val core = outcome.lines.first()
        assertEquals(core.points, gold.points)
        assertEquals(outcome.lines.sumOf { it.points }, outcome.event.points)
    }

    @Test
    fun aGoldCardIsNotKeptOnAnAnswerThatWasHelpedOrThatPaysNothing() = runTest {
        val gold = serviceWith(alwaysGold)

        // Right with a hint: the points are halved and the card is not gold.
        val hinted = gold.submit(FeedSamples.item(0), right().copy(hintUsed = true), runId = 1, now = now)
        assertEquals(Verdict.RIGHT, hinted.judgement.verdict)
        assertNull(hinted.surprise)
        assertFalse(hinted.event.gold)
        assertTrue(hinted.lines.none { it.label == PointSource.GOLD.label })

        // The same fact twenty minutes later pays nothing: a double of nothing is not announced, and no gold is stored.
        val again = gold.submit(FeedSamples.item(0), right(), runId = 1, now = now + 20 * 60_000L)
        assertEquals(Verdict.RIGHT, again.judgement.verdict)
        assertTrue(again.lines.isEmpty())
        assertNull(again.surprise)
        assertFalse(again.event.gold)
        assertTrue(store.all().none { it.gold })
    }

    @Test
    fun aSecondChanceIsNeverGold() = runTest {
        val item = FeedSamples.item(0).copy(freshness = Freshness.RELEARN)
        val outcome = serviceWith(alwaysGold).submit(item, right(), runId = 1, now = now)

        assertEquals(Verdict.RIGHT, outcome.judgement.verdict)
        assertNull(outcome.surprise)
        assertFalse(outcome.event.gold)
    }

    @Test
    fun aWrongAnswerIsNeverGoldWhateverThePolicyDraws() = runTest {
        val outcome = serviceWith(alwaysGold).submit(FeedSamples.item(0), typedAttempt(wrongAnswer), runId = 1, now = now)

        assertEquals(Verdict.WRONG, outcome.judgement.verdict)
        assertNull(outcome.surprise)
        assertFalse(outcome.event.gold)
        assertTrue(outcome.lines.none { it.label == PointSource.GOLD.label })
    }

    @Test
    fun inSelfModeABlankIsJudgedByTheRulesAndASelfGradeChangesNothing() = runTest {
        service.updatePrefs { it.copy(judgeMode = JudgeMode.SELF) }

        val right = answer(blankItem(), typedAttempt("4").copy(selfGrade = Verdict.WRONG))
        val wrong = answer(blankItem(), typedAttempt("7").copy(selfGrade = Verdict.RIGHT), at = now + 1_000)

        assertEquals(Verdict.RIGHT, right.judgement.verdict)
        assertEquals(EvidenceClass.EXACT, right.judgement.evidence)
        assertEquals(EvidenceClass.EXACT, right.event.evidence)
        assertEquals(Verdict.WRONG, wrong.judgement.verdict)
        assertEquals(EvidenceClass.EXACT, wrong.event.evidence)
    }

    @Test
    fun aMissedBlankComesBackAsTheSameBlank() = runTest {
        val item = blankItem()
        assertEquals("4", item.expected)

        val outcome = answer(item, typedAttempt("7"))

        assertEquals(Verdict.WRONG, outcome.judgement.verdict)
        val again = outcome.requeue
        assertNotNull(again)
        assertEquals(ItemKind.CLOZE, again!!.kind)
        assertEquals(Freshness.RELEARN, again.freshness)
        assertEquals(item.prompt, again.prompt)
        assertEquals(item.expected, again.expected)
        assertEquals(item.fact, again.fact)
        assertNotEquals(item.key, again.key)
    }

    @Test
    fun aMissedBlankComesBackOnlyOncePerDay() = runTest {
        val missed = answer(blankItem(), typedAttempt("7"))

        val missedAgain = answer(missed.requeue!!, typedAttempt("9"), at = now + 1_000)

        assertEquals(Verdict.WRONG, missedAgain.judgement.verdict)
        assertNull(missedAgain.requeue)
    }

    @Test
    fun aMissedCardStillComesBackAsACard() = runTest {
        val outcome = answer(FeedSamples.item(0), typedAttempt(wrongAnswer))

        assertEquals(ItemKind.CARD, outcome.requeue?.kind)
    }

    @Test
    fun theSupplyCountsAFactWithoutQuestionWhoseSentenceCanBeBlanked() = runTest {
        sources.snapshots = listOf(FactSnapshot(blankFact))

        service.nextRun(now, size = 5)

        assertEquals(mapOf(DayClock.dayOf(now, ZoneOffset.UTC) to 1), store.supply())
    }

    @Test
    fun theSupplyDoesNotCountAFactWithoutQuestionThatHadABlankTwoDaysAgo() = runTest {
        sources.snapshots = listOf(FactSnapshot(blankFact))
        val earlier = blankItem()
        val twoDaysAgo = now - 2 * FeedSamples.DAY
        store.append(
            FeedEvent(
                at = twoDaysAgo, day = DayClock.dayOf(twoDaysAgo, ZoneOffset.UTC), documentId = blankFact.documentId, factId = blankFact.id,
                itemKey = earlier.key, kind = ItemKind.CLOZE, variant = earlier.variant, freshness = Freshness.DUE, verdict = Verdict.RIGHT,
                evidence = EvidenceClass.EXACT, engine = AiEngineKind.RULES, confidence = Confidence.SURE, mode = AnswerMode.TYPED,
                words = 1, hintUsed = false, contested = false, points = 3, anchorPoints = 0, gapDays = null, runId = 1, durationMs = 2_000,
                seed = 1, coverage = 1f, textHash = 7,
            ),
        )

        service.nextRun(now, size = 5)

        assertEquals(mapOf(DayClock.dayOf(now, ZoneOffset.UTC) to 0), store.supply())
    }

    private fun wrongByRules(coverage: Float): FeedEvent {
        val item = FeedSamples.item(0)
        return FeedEvent(
            at = now - 1_000, day = DayClock.dayOf(now, ZoneOffset.UTC), documentId = item.fact.documentId, factId = item.fact.id,
            itemKey = item.key, kind = ItemKind.CARD, variant = 0, freshness = Freshness.DUE, verdict = Verdict.WRONG,
            evidence = EvidenceClass.RULES, engine = AiEngineKind.RULES, confidence = Confidence.SURE, mode = AnswerMode.TYPED,
            words = 6, hintUsed = false, contested = false, points = 1, anchorPoints = 0, gapDays = 8f, runId = 1, durationMs = 3_000,
            seed = DayClock.dayOf(now, ZoneOffset.UTC) * 1000 + 1, coverage = coverage, textHash = 42,
        )
    }
    // ---- what the feed would ask, read without writing (for the reminders) ----

    private fun ids(offer: FeedOffer): Set<String> = offer.facts.map { it.factId.value }.toSet()

    /** A right answer given at [at] on a new idea: it leaves the idea "retrouvée", due a week later when it has no old card. */
    private fun rightAnswerAt(factId: FactId, at: Long, kind: ItemKind = ItemKind.CARD): FeedEvent =
        FeedEvent(
            at = at, day = DayClock.dayOf(at, ZoneOffset.UTC), documentId = FeedSamples.DOCUMENT_ID, factId = factId,
            itemKey = "${factId.value}:${kind.name}:0", kind = kind, variant = 0, freshness = Freshness.NEW, verdict = Verdict.RIGHT,
            evidence = if (kind == ItemKind.CLOZE) EvidenceClass.EXACT else EvidenceClass.RULES, engine = AiEngineKind.RULES,
            confidence = Confidence.SURE, mode = AnswerMode.TYPED, words = 3, hintUsed = false, contested = false, points = 3,
            anchorPoints = 2, gapDays = null, runId = 1, durationMs = 1_000,
        )

    @Test
    fun theOfferHoldsEveryIdeaTheFeedCanAskAndWritesNothing() = runTest {
        repeat(10) { service.offer(now) }
        val offer = service.offer(now)

        assertEquals((0..5).map { "fact-$it" }.toSet(), ids(offer))
        assertTrue(offer.restingToday.isEmpty())
        assertEquals(Thresholds.DAILY_REDUCED_UP_TO, offer.paidLeft)
        // Nothing was written: no supply of the day, no run number, no first day of use, no event.
        assertTrue(store.supply().isEmpty())
        assertNull(store.kvGet("run_seq"))
        assertEquals(0L, service.prefs().firstUseDay)
        assertTrue(store.all().isEmpty())
        // A run, by contrast, records the supply of its day.
        service.nextRun(now, size = 5)
        assertFalse(store.supply().isEmpty())
    }

    @Test
    fun anIdeaFlaggedUselessIsNotInTheOffer() = runTest {
        service.flagUseless(FeedSamples.item(0))

        assertTrue("fact-0" !in ids(service.offer(now)))
        assertTrue("fact-0" !in ids(service.offer(now + 30 * FeedSamples.DAY)))
        assertTrue("fact-1" in ids(service.offer(now)))
    }

    @Test
    fun anIdeaSkippedTwiceRestsUntilTheDayEndsAndIsBackTheNextDay() = runTest {
        service.skip(FeedSamples.item(0))
        service.skip(FeedSamples.item(0))

        val today = service.offer(now)
        assertTrue("fact-0" in ids(today))
        assertEquals(setOf(FeedSamples.fact(0).id), today.restingToday)
        assertTrue(FeedSamples.fact(0).id !in today.anchorIfRight)
        val later = service.offer(now + 2 * FeedSamples.DAY)
        assertTrue("fact-0" in ids(later))
        assertTrue(later.restingToday.isEmpty())
    }

    @Test
    fun anIdeaAlreadyAskedThatDayRestsToo() = runTest {
        answer(FeedSamples.item(0), right())

        val offer = service.offer(now + 60_000L)
        assertTrue("fact-0" in ids(offer))
        assertTrue(FeedSamples.fact(0).id in offer.restingToday)
    }

    @Test
    fun anIdeaNoFormCanAskIsNotInTheOffer() = runTest {
        // No question, and a sentence too short to give a blank.
        val idea = FeedSamples.fact(6).copy(sentence = "Dormir aide.", question = null, answer = null, cardId = null, questionId = null, source = FactSourceKind.RECALL_IDEA)
        sources.snapshots = listOf(FactSnapshot(FeedSamples.fact(1)), FactSnapshot(idea))

        assertEquals(setOf("fact-1"), ids(service.offer(now)))
    }

    @Test
    fun anIdeaSeenTenMinutesAgoIsNotOfferedAndComesBackLater() = runTest {
        // Its card was reviewed in the old screen ten minutes ago: an answer now would pay nothing.
        val seen = FactSnapshot(FeedSamples.fact(0), LegacyCard(step = 1, reviews = 2, lastReviewedAt = now - 10 * 60_000L, dueAt = now + 7 * FeedSamples.DAY))
        sources.snapshots = listOf(seen, FactSnapshot(FeedSamples.fact(1)))

        assertEquals(setOf("fact-1"), ids(service.offer(now)))
        assertEquals(setOf("fact-0", "fact-1"), ids(service.offer(now + 2 * 3_600_000L)))
    }

    @Test
    fun whenTheDailyCapIsReachedNothingIsPaidAnyMoreThatDay() = runTest {
        repeat(Thresholds.DAILY_REDUCED_UP_TO) { i -> store.append(rightAnswerAt(FactId("other-$i"), now - 60_000L * (i + 1))) }

        assertEquals(0, service.offer(now).paidLeft)
        assertEquals(Thresholds.DAILY_REDUCED_UP_TO, service.offer(now + 2 * FeedSamples.DAY).paidLeft)
    }

    @Test
    fun theAnchorPointsOfARightAnswerAreTheRealOnes() = runTest {
        val offer = service.offer(now)

        // fact-0: an old card last reviewed 8 days ago. A right answer on its card brings it to seven days: 2 + 10.
        assertEquals(12, offer.anchorIfRight[FeedSamples.fact(0).id])
        // fact-1 (5 days ago) and a new idea: "retrouvée" only.
        assertEquals(2, offer.anchorIfRight[FeedSamples.fact(1).id])
        assertEquals(2, offer.anchorIfRight[FeedSamples.fact(2).id])
    }

    @Test
    fun beyondRetrievedNothingIsPromisedForASelfGradedALongOrABlankAnswer() = runTest {
        // Three ideas answered right once, 8 days ago: all "retrouvée", all due again since yesterday.
        val short = FeedSamples.fact(2)
        val long = FeedSamples.fact(3).copy(answer = "Parce que l'oubli partiel qui s'installe entre deux séances rend chaque nouveau rappel plus utile et plus durable")
        val idea = FeedSamples.fact(4).copy(question = null, answer = null, cardId = null, questionId = null, source = FactSourceKind.RECALL_IDEA)
        sources.snapshots = listOf(FactSnapshot(short), FactSnapshot(long), FactSnapshot(idea))
        store.append(rightAnswerAt(short.id, now - 8 * FeedSamples.DAY))
        store.append(rightAnswerAt(long.id, now - 8 * FeedSamples.DAY))
        store.append(rightAnswerAt(idea.id, now - 8 * FeedSamples.DAY, kind = ItemKind.CLOZE))

        val byRules = service.offer(now)
        assertEquals(setOf(short.id.value, long.id.value, idea.id.value), ids(byRules))
        // A short card judged by the rules, 8 days later: seven days are reached, 10 points.
        assertEquals(10, byRules.anchorIfRight[short.id])
        // A long answer is graded by the person, a blank gives a cue: both stop at "retrouvée". Nothing to gain: absent.
        assertTrue(long.id !in byRules.anchorIfRight)
        assertTrue(idea.id !in byRules.anchorIfRight)

        service.updatePrefs { it.copy(judgeMode = JudgeMode.SELF) }
        assertTrue(short.id !in service.offer(now).anchorIfRight)
    }
}
