package io.github.benidrissa.lectio.feature.feed

import io.github.benidrissa.lectio.feed.service.FeedSupply
import io.github.benidrissa.lectio.feed.service.FeedSupplySource
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FeedOutcome
import io.github.benidrissa.lectio.model.FeedRun
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.typedAttempt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The logic of the Flux screen without any drawing. The main dispatcher and the work dispatcher run everything at once, so a
 * call returns when its effects are visible.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FluxViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private var now = FeedSamples.NOW
    private val graph = FakeGraph()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        service: FeedService,
        supply: FeedSupplySource? = null,
        zone: ZoneId = ZoneOffset.UTC,
    ): FluxViewModel =
        FluxViewModel(
            feed = service,
            supply = supply,
            documents = graph.documents,
            dictation = { graph.dictation },
            clock = { now },
            zone = { zone },
            workDispatcher = dispatcher,
        ).also { it.start() }

    /** A service that throws where told to and otherwise is the fake. */
    private class Flaky(val inner: FakeFeedService) : FeedService by inner {
        var failRun = false
        var failSubmit = false

        override suspend fun nextRun(now: Long, size: Int): FeedRun {
            if (failRun) throw IOException("no run")
            return inner.nextRun(now, size)
        }

        override suspend fun submit(
            item: io.github.benidrissa.lectio.model.FeedItem,
            attempt: io.github.benidrissa.lectio.model.FeedAttempt,
            runId: Long,
            now: Long,
        ): FeedOutcome {
            if (failSubmit) throw IOException("no submit")
            return inner.submit(item, attempt, runId, now)
        }
    }

    private val FluxViewModel.card: FluxCard get() = state.value.current!!

    /** The sentence with a blank, built by hand on the fact of [card]. */
    private fun clozeItem(card: io.github.benidrissa.lectio.model.FeedItem): io.github.benidrissa.lectio.model.FeedItem =
        card.copy(
            key = "${card.fact.id.value}:CLOZE:5",
            kind = io.github.benidrissa.lectio.model.ItemKind.CLOZE,
            variant = 5,
            prompt = "La mémoire de travail garde environ _____ éléments à la fois.",
            expected = "4",
            minWords = 1,
        )

    private fun FluxViewModel.answerWith(text: String = "Se tester vraiment", confidence: Confidence = Confidence.SURE) {
        type(text)
        answer(confidence)
    }

    @Test
    fun theFirstCardIsReadyAfterStart() {
        val vm = viewModel(FakeFeedService())
        val s = vm.state.value
        assertEquals(FluxScreenKind.CARDS, s.screen)
        assertEquals(5, s.cards.size)
        assertEquals(CardPhase.ASKING, vm.card.phase)
        assertEquals(FeedSamples.item(0).key, vm.card.item.key)
        assertNotNull(s.board)
        assertTrue(s.dictationAvailable)
    }

    @Test
    fun sureIsNotEnabledUnderTheMinimumOfWords() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.type("Se")
        assertFalse(vm.card.canAnswer)
        vm.answer(Confidence.SURE)
        assertTrue(service.submitted.isEmpty())
        vm.type("Se tester")
        assertTrue(vm.card.canAnswer)
    }

    @Test
    fun answeringSubmitsOneAttemptAndShowsTheOutcome() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.answerWith("Se tester aide", Confidence.UNSURE)
        assertEquals(1, service.submitted.size)
        val (item, attempt) = service.submitted.single()
        assertEquals(FeedSamples.item(0).key, item.key)
        assertEquals("Se tester aide", attempt.text)
        assertEquals(Confidence.UNSURE, attempt.confidence)
        assertEquals(AnswerMode.TYPED, attempt.mode)
        assertFalse(attempt.sourceVisible)
        assertEquals(CardPhase.ANSWERED, vm.card.phase)
        assertEquals(Verdict.RIGHT, vm.card.outcome?.judgement?.verdict)
        assertEquals("Se tester aide", vm.card.givenText)
        assertEquals(12, vm.state.value.board?.todayPoints)
        // A second tap does nothing.
        vm.answer(Confidence.UNSURE)
        assertEquals(1, service.submitted.size)
    }

    @Test
    fun aRejectedOutcomeKeepsTheCardAskingWithItsMessage() {
        val service = FakeFeedService()
        val rejected = FeedSamples.outcome(FeedSamples.item(0), typedAttempt(""), 1, FeedSamples.NOW, FeedSamples.board())
        assertEquals(Verdict.REJECTED, rejected.judgement.verdict)
        service.outcomes.add(rejected)
        val vm = viewModel(service)
        vm.answerWith("Se tester aide")
        val card = vm.card
        assertEquals(CardPhase.ASKING, card.phase)
        assertTrue(card.rejected)
        assertEquals(rejected.rejectedReason, card.rejectedMessage)
        assertEquals("Se tester aide", card.text)
        assertEquals(0, vm.state.value.index)
        // Rephrasing clears the message and the second try goes through.
        vm.type("Se tester aide mieux")
        assertFalse(vm.card.rejected)
        vm.answer(Confidence.SURE)
        assertEquals(CardPhase.ANSWERED, vm.card.phase)
    }

    @Test
    fun declineSubmitsADeclinedAttempt() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.decline()
        val attempt = service.submitted.single().second
        assertTrue(attempt.declined)
        assertNull(attempt.confidence)
        assertEquals(Verdict.DECLINED, vm.card.outcome?.judgement?.verdict)
        assertEquals(CardPhase.ANSWERED, vm.card.phase)
    }

    @Test
    fun skipCallsTheServiceAndMovesOn() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.skip()
        assertEquals(listOf(FeedSamples.item(0).key), service.skipped.map { it.key })
        assertEquals(1, vm.state.value.index)
        assertEquals(CardPhase.SKIPPED, vm.state.value.cards[0].phase)
        assertTrue(service.submitted.isEmpty())
        vm.skip()
        assertEquals(2, service.skipped.size)
    }

    @Test
    fun aLongAnswerGoesThroughGradingAndSubmitsTheSelfGrade() {
        val service = FakeFeedService(run = FeedSamples.run().let { it.copy(items = it.items.map { item -> item.copy(longAnswer = true) }) })
        val vm = viewModel(service)
        vm.answerWith("Se tester aide", Confidence.SURE)
        assertEquals(CardPhase.GRADING, vm.card.phase)
        assertTrue(service.submitted.isEmpty())
        // Only the three grades count.
        vm.grade(Verdict.DECLINED)
        assertTrue(service.submitted.isEmpty())
        vm.grade(Verdict.PARTIAL)
        val attempt = service.submitted.single().second
        assertEquals(Verdict.PARTIAL, attempt.selfGrade)
        assertEquals(Confidence.SURE, attempt.confidence)
        assertEquals("Se tester aide", attempt.text)
        assertEquals(CardPhase.ANSWERED, vm.card.phase)
    }

    @Test
    fun selfEvaluationModeGoesThroughGradingToo() {
        val service = FakeFeedService()
        service.preferences = EngagementPrefs(judgeMode = JudgeMode.SELF)
        val vm = viewModel(service)
        vm.answerWith()
        assertEquals(CardPhase.GRADING, vm.card.phase)
        vm.grade(Verdict.RIGHT)
        assertEquals(Verdict.RIGHT, service.submitted.single().second.selfGrade)
    }

    @Test
    fun selfEvaluationNeverAppliesToABlankButStillAppliesToACard() {
        val blank = clozeItem(FeedSamples.item(0))
        val service = FakeFeedService(run = FeedSamples.run().let { it.copy(items = listOf(blank, it.items[1])) })
        service.preferences = EngagementPrefs(judgeMode = JudgeMode.SELF)
        val vm = viewModel(service)
        vm.answerWith("4")
        assertEquals(CardPhase.ANSWERED, vm.card.phase)
        assertEquals(1, service.submitted.size)
        assertEquals(blank.key, service.submitted.single().first.key)
        assertNull(service.submitted.single().second.selfGrade)
        vm.next()
        vm.answerWith()
        assertEquals(CardPhase.GRADING, vm.card.phase)
        assertEquals(1, service.submitted.size)
    }

    @Test
    fun aRequeueComesBackAtLeastThreeCardsLater() {
        val service = FakeFeedService()
        val first = FeedSamples.outcome(FeedSamples.item(0), typedAttempt("x"), 1, FeedSamples.NOW, FeedSamples.board())
        service.outcomes.add(first.copy(requeue = FeedSamples.item(0, Freshness.RELEARN)))
        val vm = viewModel(service)
        vm.answerWith()
        val cards = vm.state.value.cards
        assertEquals(6, cards.size)
        val at = cards.indexOfLast { it.item.freshness == Freshness.RELEARN }
        assertTrue(at >= 3)
        assertEquals(CardPhase.ASKING, cards[at].phase)
    }

    private fun requeueOf(service: FakeFeedService, n: Int, board: io.github.benidrissa.lectio.model.Scoreboard = FeedSamples.board()) =
        FeedSamples.outcome(FeedSamples.item(n), typedAttempt("x"), 1, FeedSamples.NOW, board).copy(requeue = FeedSamples.item(n, Freshness.RELEARN))

    private fun FluxViewModel.moveTo(index: Int) {
        while (state.value.index < index) {
            answerWith()
            next()
        }
    }

    @Test
    fun aMissOnTheFourthCardKeepsItsSecondChanceForTheNextRun() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.moveTo(3)
        service.outcomes.add(requeueOf(service, 3))
        vm.answerWith()
        // Not appended behind the fifth card: the question would come right back after its answer was shown.
        assertEquals(5, vm.state.value.cards.size)
        vm.next()
        vm.answerWith()
        vm.next()
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        service.run = FeedSamples.run().copy(id = 2, items = List(5) { FeedSamples.item(it + 6) })
        vm.anotherRun()
        val cards = vm.state.value.cards
        assertEquals(6, cards.size)
        // At the fourth place: three other cards first.
        assertEquals(Freshness.RELEARN, cards[3].item.freshness)
        assertEquals(FeedSamples.item(3).fact.id, cards[3].item.fact.id)
        assertEquals(1, cards.count { it.item.fact.id == FeedSamples.item(3).fact.id })
    }

    @Test
    fun aMissOnTheSecondCardIsAskedAgainAtTheEndOfTheRun() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.moveTo(1)
        service.outcomes.add(requeueOf(service, 1))
        vm.answerWith()
        val cards = vm.state.value.cards
        assertEquals(6, cards.size)
        // Cards 3, 4 and 5 come between the miss (second place) and the second chance (sixth).
        assertEquals(Freshness.RELEARN, cards.last().item.freshness)
    }

    @Test
    fun theSecondChanceIsDroppedWhenThePersonStops() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.moveTo(4)
        service.outcomes.add(requeueOf(service, 4))
        vm.answerWith()
        vm.next()
        vm.finish()
        service.run = FeedSamples.run().copy(id = 2, items = List(5) { FeedSamples.item(it + 6) })
        vm.anotherRun()
        assertTrue(vm.state.value.cards.none { it.item.freshness == Freshness.RELEARN })
    }

    @Test
    fun aUselessFlagRemovesThePendingSecondChanceInTheRunAndTheCarriedOne() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        service.outcomes.add(requeueOf(service, 0))
        vm.answerWith()
        assertEquals(6, vm.state.value.cards.size)
        vm.flagUseless()
        assertEquals(5, vm.state.value.cards.size)
        // The carried one: a miss on the last card, then the flag.
        vm.next()
        vm.moveTo(4)
        service.outcomes.add(requeueOf(service, 4))
        vm.answerWith()
        vm.flagUseless()
        vm.next()
        service.run = FeedSamples.run().copy(id = 2, items = List(5) { FeedSamples.item(it + 6) })
        vm.anotherRun()
        assertTrue(vm.state.value.cards.none { it.item.freshness == Freshness.RELEARN })
    }

    @Test
    fun aContestRemovesThePendingSecondChanceAndTheRecapCountsItsCorrection() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        val miss = requeueOf(service, 0).let { it.copy(event = it.event.copy(id = 41, verdict = Verdict.WRONG, points = 0), contestable = true) }
        service.outcomes.add(miss)
        vm.answerWith()
        assertEquals(6, vm.state.value.cards.size)
        // What the service writes when the contest is accepted: a correcting row.
        service.log.add(
            miss.event.copy(id = 42, verdict = Verdict.REJECTED, contested = true, itemKey = "contest:41", points = 5),
        )
        vm.contest()
        assertEquals(5, vm.state.value.cards.size)
        assertEquals(5, vm.card.correctionPoints)
        vm.next()
        repeat(4) {
            vm.answerWith()
            vm.next()
        }
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        assertEquals(5 + 4 * 4, vm.state.value.recap!!.points)
    }

    @Test
    fun theLongAnswerIsCheckedByTheGateBeforeAnythingIsShown() {
        val service = FakeFeedService(run = FeedSamples.run().let { it.copy(items = it.items.map { item -> item.copy(longAnswer = true) }) })
        val vm = viewModel(service)
        // More than a few characters at once: a paste, which the gate refuses.
        vm.answerWith("Se tester aide davantage que relire le texte")
        assertEquals(CardPhase.ASKING, vm.card.phase)
        assertTrue(vm.card.rejected)
        assertEquals(io.github.benidrissa.lectio.feed.AttemptGate.REJECTED_REASON, vm.card.rejectedMessage)
        assertTrue(service.submitted.isEmpty())
        assertFalse(vm.card.canAnswer)
        // Rephrased from nothing, it goes on to grading.
        vm.type("")
        vm.answerWith("Se tester aide")
        assertEquals(CardPhase.GRADING, vm.card.phase)
    }

    @Test
    fun aRefusalAfterTheRevealClosesTheCardWithoutPoints() {
        val service = FakeFeedService(run = FeedSamples.run().let { it.copy(items = it.items.map { item -> item.copy(longAnswer = true) }) })
        service.outcomes.add(FeedSamples.outcome(FeedSamples.item(0), typedAttempt(""), 1, FeedSamples.NOW, FeedSamples.board()))
        val vm = viewModel(service)
        vm.answerWith("Se tester aide")
        assertEquals(CardPhase.GRADING, vm.card.phase)
        vm.grade(Verdict.RIGHT)
        assertEquals(CardPhase.SKIPPED, vm.card.phase)
        assertFalse(vm.card.rejected)
        assertNull(vm.card.outcome)
        // It cannot be typed again: the answer was shown.
        vm.type("Une autre réponse")
        assertEquals("Se tester aide", vm.card.text)
        vm.next()
        assertEquals(1, vm.state.value.index)
    }

    @Test
    fun aRefusedAnswerCannotBeSentAgainUntilTheTextChanges() {
        val service = FakeFeedService()
        service.outcomes.add(FeedSamples.outcome(FeedSamples.item(0), typedAttempt(""), 1, FeedSamples.NOW, FeedSamples.board()))
        val vm = viewModel(service)
        vm.answerWith("Se tester aide")
        assertTrue(vm.card.rejected)
        assertFalse(vm.card.canAnswer)
        vm.answer(Confidence.SURE)
        vm.answer(Confidence.UNSURE)
        assertEquals(1, service.submitted.size)
        vm.type("Se tester aide mieux")
        assertTrue(vm.card.canAnswer)
    }

    @Test
    fun theBetButtonsAreOffWhileTheDictationListens() {
        val listening =
            object : io.github.benidrissa.lectio.model.Dictation {
                override val available: Boolean = true

                override fun listen(language: String) =
                    kotlinx.coroutines.flow.flow {
                        emit(io.github.benidrissa.lectio.model.DictationEvent.Partial("Le survol"))
                        kotlinx.coroutines.awaitCancellation()
                    }
            }
        val service = FakeFeedService()
        val vm = FluxViewModel(service, null, graph.documents, { listening }, { now }, { ZoneOffset.UTC }, dispatcher).also { it.start() }
        vm.type("Se tester aide")
        assertTrue(vm.state.value.canAnswer)
        vm.startDictation()
        assertTrue(vm.state.value.dictation is DictationUi.Listening)
        assertFalse(vm.state.value.canAnswer)
        vm.answer(Confidence.SURE)
        assertTrue(service.submitted.isEmpty())
        vm.stopDictation()
        assertTrue(vm.state.value.canAnswer)
    }

    @Test
    fun theNeutralDayLineNeedsAStreakToKeep() {
        val empty = FeedSamples.run().copy(items = emptyList(), exhausted = true, payableCount = 2)
        val service = FakeFeedService(run = empty, board = FeedSamples.board().copy(validAttemptsToday = 0, streakDays = 0))
        val vm = viewModel(service)
        assertFalse(vm.state.value.neutralDay)
    }

    private fun answerWholeRun(vm: FluxViewModel) {
        repeat(vm.state.value.cards.size) {
            vm.answerWith()
            vm.next()
        }
    }

    @Test
    fun afterTheLastCardTheRecapHasThePointsAndTheLevelChanges() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        answerWholeRun(vm)
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        val recap = vm.state.value.recap!!
        assertEquals(5 * 4, recap.points)
        assertEquals(5, recap.answered)
        assertEquals(5, recap.levelChanges.size)
        assertEquals(FactLevel.NEW, recap.levelChanges.first().from)
        assertEquals(FactLevel.RECALLED, recap.levelChanges.first().to)
        assertFalse(recap.late)
        assertTrue(recap.canContinue)
        assertEquals(FeedSamples.NOW + FeedSamples.DAY, vm.state.value.appointmentAt)
        assertEquals(4, vm.state.value.appointmentCount)
    }

    @Test
    fun theRecapIsLateAfterTheQuietHourStarts() {
        now = Instant.ofEpochMilli(FeedSamples.NOW).atZone(ZoneOffset.UTC).toLocalDate().atTime(22, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        val vm = viewModel(FakeFeedService())
        answerWholeRun(vm)
        assertTrue(vm.state.value.recap!!.late)
    }

    @Test
    fun theNextRunIsAskedForInAdvanceAndAnotherRunUsesANewOne() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        assertEquals(1, service.runsAsked)
        repeat(3) {
            vm.answerWith()
            vm.next()
        }
        // The current card is now the last but one.
        assertEquals(2, service.runsAsked)
        service.run = FeedSamples.run().copy(id = 2, items = List(5) { FeedSamples.item(it + 6) })
        repeat(2) {
            vm.answerWith()
            vm.next()
        }
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        vm.anotherRun()
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
        assertEquals(2L, vm.state.value.runId)
        assertEquals(FeedSamples.item(6).key, vm.card.item.key)
        assertEquals(0, vm.state.value.index)
        assertNull(vm.state.value.recap)
    }

    @Test
    fun theGoalReachedMomentShowsOnceADay() {
        val service = FakeFeedService()
        service.boardState.value = FeedSamples.board().copy(todayPoints = 22)
        val vm = viewModel(service)
        assertFalse(vm.state.value.showGoalReached)
        vm.answerWith()
        assertTrue(vm.state.value.board!!.goalReached)
        assertTrue(vm.state.value.showGoalReached)
        vm.dismissGoalReached()
        assertFalse(vm.state.value.showGoalReached)
        vm.next()
        vm.answerWith()
        assertFalse(vm.state.value.showGoalReached)
    }

    @Test
    fun anExceptionInTheFirstRunGivesTheUnavailableStateAndRetryRecovers() {
        val flaky = Flaky(FakeFeedService())
        flaky.failRun = true
        val vm = viewModel(flaky)
        assertEquals(FluxScreenKind.UNAVAILABLE, vm.state.value.screen)
        flaky.failRun = false
        vm.retry()
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
        assertEquals(5, vm.state.value.cards.size)
    }

    @Test
    fun aSubmitThatThrowsLeavesTheCardAskingWithANotice() {
        val flaky = Flaky(FakeFeedService())
        flaky.failSubmit = true
        val vm = viewModel(flaky)
        vm.answerWith("Se tester aide")
        assertEquals(FluxNotice.SUBMIT_FAILED, vm.state.value.notice)
        assertEquals(CardPhase.ASKING, vm.card.phase)
        assertFalse(vm.card.submitting)
        assertEquals("Se tester aide", vm.card.text)
        flaky.failSubmit = false
        vm.dismissNotice()
        vm.answer(Confidence.SURE)
        assertEquals(CardPhase.ANSWERED, vm.card.phase)
    }

    @Test
    fun noFeedShowsTheDisabledFace() {
        val vm = viewModel(NoFeed)
        assertEquals(FluxScreenKind.DISABLED, vm.state.value.screen)
    }

    @Test
    fun disableWritesThePreferenceAndEnableLoadsARun() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        var done = false
        vm.disable { done = true }
        assertFalse(service.preferences.enabled)
        assertTrue(done)
        assertEquals(FluxScreenKind.DISABLED, vm.state.value.screen)
        vm.enable()
        assertTrue(service.preferences.enabled)
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
    }

    @Test
    fun setAppointmentWritesAFutureTimeAtTheLocalHour() {
        val paris = ZoneId.of("Europe/Paris")
        val service = FakeFeedService()
        val vm = viewModel(service, zone = paris)
        val expected =
            mapOf(
                AppointmentChoice.TOMORROW_MORNING to 8,
                AppointmentChoice.TOMORROW_EVENING to 19,
                AppointmentChoice.IN_THREE_DAYS to 8,
                // It is 22:26 in Paris: this evening is gone, so it is the next one.
                AppointmentChoice.TONIGHT to 19,
            )
        for ((choice, hour) in expected) {
            vm.setAppointment(choice)
            val at = service.preferences.appointmentAt
            assertTrue("$choice is in the future", at > now)
            assertEquals("$choice hour", hour, Instant.ofEpochMilli(at).atZone(paris).hour)
            assertEquals(at, vm.state.value.appointmentAt)
            assertEquals(choice, vm.state.value.appointmentChoice)
        }
    }

    @Test
    fun aPasteIsDetectedAndTypingIsNot() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        var typed = ""
        for (word in listOf("Se", " tester", " aide", " beaucoup")) {
            typed += word
            vm.type(typed)
        }
        vm.answer(Confidence.SURE)
        assertFalse(service.submitted.single().second.pasted)

        vm.next()
        vm.type("Se tester")
        vm.type("Se tester aide davantage à retenir que relire le même texte pendant la nuit")
        vm.answer(Confidence.SURE)
        assertTrue(service.submitted.last().second.pasted)
    }

    @Test
    fun anEmptiedFieldForgetsThePaste() {
        val vm = viewModel(FakeFeedService())
        vm.type("Se tester aide davantage à retenir que relire le même texte pendant la nuit")
        assertTrue(vm.card.pasted)
        vm.type("")
        assertFalse(vm.card.pasted)
        vm.type("Se tester")
        assertFalse(vm.card.pasted)
    }

    @Test
    fun dictatedTextFillsTheFieldWithoutSubmitting() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.startDictation()
        assertEquals("Le survol aide à retenir les idées importantes.", vm.card.text)
        assertTrue(vm.card.dictated)
        assertFalse(vm.card.pasted)
        assertTrue(service.submitted.isEmpty())
        assertEquals(DictationUi.Idle, vm.state.value.dictation)
        vm.answer(Confidence.SURE)
        assertEquals(AnswerMode.DICTATED, service.submitted.single().second.mode)
    }

    @Test
    fun editingDictatedTextMakesItTyped() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        vm.startDictation()
        vm.type(vm.card.text + " beaucoup")
        vm.answer(Confidence.SURE)
        assertEquals(AnswerMode.TYPED, service.submitted.single().second.mode)
    }

    @Test
    fun dictationIsNotOfferedWhenTheSettingsForbidIt() {
        val service = FakeFeedService()
        service.preferences = EngagementPrefs(dictationEnabled = false)
        val vm = viewModel(service)
        assertFalse(vm.state.value.dictationAvailable)
        vm.startDictation()
        assertEquals("", vm.card.text)
    }

    @Test
    fun theHintCountsOnTheAttempt() {
        val service = FakeFeedService()
        val vm = viewModel(service)
        assertNull(vm.card.hint)
        vm.useHint()
        assertNotNull(vm.card.hint)
        vm.answerWith()
        assertTrue(service.submitted.single().second.hintUsed)
    }

    @Test
    fun contestAndFlagGoToTheService() {
        val service = FakeFeedService()
        val first = FeedSamples.outcome(FeedSamples.item(0), typedAttempt("x"), 1, FeedSamples.NOW, FeedSamples.board())
        service.outcomes.add(first.copy(contestable = true))
        val vm = viewModel(service)
        assertFalse(vm.card.canContest)
        vm.answerWith()
        assertTrue(vm.card.canContest)
        vm.contest()
        vm.contest()
        assertEquals(listOf(first.event.id), service.contested)
        assertTrue(vm.card.contested)
        vm.flagUseless()
        assertEquals(1, service.flagged.size)
        assertTrue(vm.card.flaggedUseless)
    }

    @Test
    fun theEndStateHasTheSupplyAndTheNeutralDayFlag() {
        val empty = FeedSamples.run().copy(items = emptyList(), exhausted = true, payableCount = 2, nextAppointmentAt = null, nextAppointmentCount = 0)
        val service = FakeFeedService(run = empty, board = FeedSamples.board().copy(validAttemptsToday = 0))
        val vm = viewModel(service, supply = FeedSupplySource { FeedSupply(cards = 25, questions = 9, recallIdeas = 4) })
        val s = vm.state.value
        assertEquals(FluxScreenKind.END, s.screen)
        assertEquals(38, s.supply?.total)
        assertFalse(s.neverAny)
        assertTrue(s.neutralDay)
        assertEquals(graph.documents.all.value.firstOrNull { it.lastOpenedAt != null }?.id, s.lastDocumentId)
    }

    @Test
    fun withNothingAtAllTheEndStateSaysSo() {
        val empty = FeedSamples.run().copy(items = emptyList(), exhausted = true, payableCount = 0, nextAppointmentAt = null, nextAppointmentCount = 0)
        val vm = viewModel(FakeFeedService(run = empty), supply = FeedSupplySource { FeedSupply() })
        assertEquals(FluxScreenKind.END, vm.state.value.screen)
        assertTrue(vm.state.value.neverAny)
    }

    @Test
    fun finishShowsTheEndAfterTheRecap() {
        val vm = viewModel(FakeFeedService(), supply = FeedSupplySource { FeedSupply(cards = 3) })
        answerWholeRun(vm)
        vm.finish()
        assertEquals(FluxScreenKind.END, vm.state.value.screen)
        assertEquals(3, vm.state.value.supply?.total)
        assertFalse(vm.state.value.neverAny)
        assertFalse(vm.state.value.neutralDay)
    }

    @Test
    fun anErrorOfTheServiceEndsInTheUnavailableStateNotInACrash() {
        val broken =
            object : FeedService by FakeFeedService() {
                override suspend fun nextRun(now: Long, size: Int): FeedRun = throw NotImplementedError("not written yet")
            }
        val vm = viewModel(broken)
        assertEquals(FluxScreenKind.UNAVAILABLE, vm.state.value.screen)
    }

    @Test
    fun anErrorWhileFollowingTheBoardKeepsTheScreenUsable() {
        val service =
            object : FeedService by FakeFeedService() {
                override val board: kotlinx.coroutines.flow.Flow<io.github.benidrissa.lectio.model.Scoreboard> =
                    kotlinx.coroutines.flow.flow { throw NoClassDefFoundError("gone") }
            }
        val vm = viewModel(service)
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
    }

    @Test
    fun theMicrophoneIsNotResolvedBeforeItIsTouched() {
        var built = 0
        val vm =
            FluxViewModel(
                feed = FakeFeedService(), supply = null, documents = graph.documents, dictation = { built++; graph.dictation },
                clock = { now }, zone = { ZoneOffset.UTC }, workDispatcher = dispatcher,
            ).also { it.start() }
        assertEquals(0, built)
        assertTrue(vm.state.value.dictationAvailable)
        vm.startDictation()
        assertEquals(1, built)
    }

    @Test
    fun afterAChoiceTheCountOfIdeasIsNotStated() {
        val vm = viewModel(FakeFeedService(), zone = ZoneId.of("Europe/Paris"))
        assertEquals(4, vm.state.value.appointmentCount)
        vm.setAppointment(AppointmentChoice.IN_THREE_DAYS)
        assertEquals(0, vm.state.value.appointmentCount)
    }

    @Test
    fun aRestartRunReachesTheState() {
        val vm = viewModel(FakeFeedService(run = FeedSamples.run().copy(reprise = true)))
        assertTrue(vm.state.value.reprise)
        val normal = viewModel(FakeFeedService())
        assertFalse(normal.state.value.reprise)
    }

    @Test
    fun aRestEarnedWithTheGoalIsToldWithTheGoalMoment() {
        val service = FakeFeedService()
        service.boardState.value = FeedSamples.board().copy(todayPoints = 22, rests = 1)
        val vm = viewModel(service)
        val first = vm.card
        // The next answer crosses the goal and the service gives a rest with it.
        service.outcomes.add(FeedSamples.outcome(first.item, typedAttempt("Se tester"), 1, now, service.boardState.value.copy(rests = 2)))
        vm.answerWith()
        assertTrue(vm.state.value.showGoalReached)
        assertTrue(vm.state.value.restGained)
        vm.dismissGoalReached()
        assertFalse(vm.state.value.restGained)
    }

    @Test
    fun feedingTheFluxLoadsANewRunAtOnce() {
        val empty = FeedSamples.run().copy(items = emptyList(), exhausted = true, payableCount = 0)
        val service = FakeFeedService(run = empty)
        val vm = viewModel(service)
        assertEquals(FluxScreenKind.END, vm.state.value.screen)
        service.run = FeedSamples.run().copy(id = 7)
        vm.fed()
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
        assertEquals(7L, vm.state.value.runId)
        assertEquals(CardPhase.ASKING, vm.card.phase)
    }

    @Test
    fun theNeutralDayIsNotClaimedBeforeTheBoardIsThere() {
        val empty = FeedSamples.run().copy(items = emptyList(), exhausted = true, payableCount = 2)
        val service = FakeFeedService(run = empty, board = FeedSamples.board().copy(validAttemptsToday = 4))
        val vm = viewModel(service)
        assertFalse(vm.state.value.neutralDay)
    }
}
