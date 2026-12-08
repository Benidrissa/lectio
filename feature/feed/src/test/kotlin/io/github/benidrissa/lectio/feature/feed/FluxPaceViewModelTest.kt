package io.github.benidrissa.lectio.feature.feed

import io.github.benidrissa.lectio.feed.DropRisk
import io.github.benidrissa.lectio.feed.PaceSignal
import io.github.benidrissa.lectio.feed.RunAdvice
import io.github.benidrissa.lectio.feed.service.PaceSource
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.typedAttempt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset

/** The adaptation of a run in the logic of the Flux screen: when the source is asked, and what its advice does to the cards. */
@OptIn(ExperimentalCoroutinesApi::class)
class FluxPaceViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val now = FeedSamples.NOW
    private val graph = FakeGraph()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private data class Asked(val rest: List<String>, val skips: Int, val atRunStart: Boolean)

    /** Answers each call with the next advice, then with « change nothing »; keeps what it was asked. */
    private class Scripted(vararg advices: RunAdvice) : PaceSource {
        private val left = ArrayDeque(advices.toList())
        val asked = ArrayList<Asked>()
        var fail = false
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun advice(now: Long, rest: List<FeedItem>, skipsInARow: Int, atRunStart: Boolean): RunAdvice {
            asked += Asked(rest.map { it.key }, skipsInARow, atRunStart)
            if (fail) throw IOException("no advice")
            val advice = left.removeFirstOrNull() ?: RunAdvice.NONE
            gate?.await()
            return advice
        }
    }

    private val misses = setOf(PaceSignal.MISSES_IN_A_ROW)

    private fun key(n: Int) = FeedSamples.item(n).key

    private fun viewModel(service: FeedService, pace: PaceSource?, tutorReady: suspend () -> Boolean = { true }): FluxViewModel =
        FluxViewModel(
            feed = service,
            supply = null,
            documents = graph.documents,
            dictation = { graph.dictation },
            clock = { now },
            zone = { ZoneOffset.UTC },
            workDispatcher = dispatcher,
            pace = pace,
            tutorReady = tutorReady,
        ).also { it.start() }

    private fun FluxViewModel.answerWith(text: String = "Se tester vraiment") {
        type(text)
        answer(Confidence.SURE)
    }

    private val FluxViewModel.keys: List<String> get() = state.value.cards.map { it.item.key }

    /** The next answer of [service] is judged wrong; [contestable] lets the person say it was right; [again] is its second chance. */
    private fun nextIsMissed(service: FakeFeedService, item: FeedItem = FeedSamples.item(0), contestable: Boolean = false, again: FeedItem? = null) {
        val right = FeedSamples.outcome(item, typedAttempt("Se tester vraiment"), runId = 1, now = now, board = FeedSamples.board())
        service.outcomes.add(
            right.copy(
                judgement = right.judgement.copy(verdict = Verdict.WRONG, coverage = 0.3f),
                event = right.event.copy(verdict = Verdict.WRONG, points = 0, anchorPoints = 0),
                lines = emptyList(),
                levelTo = right.levelFrom,
                contestable = contestable,
                requeue = again,
            ),
        )
    }

    @Test
    fun withoutASourceTheRunStaysAsThePlannerMadeIt() {
        val vm = viewModel(FakeFeedService(), pace = null)
        vm.answerWith()

        assertEquals(List(5) { key(it) }, vm.keys)
        assertNull(vm.state.value.paceNote)
    }

    @Test
    fun theSourceIsAskedWhenARunIsShownAndAfterEachAnswer() {
        val source = Scripted()
        val vm = viewModel(FakeFeedService(), source)
        assertEquals(listOf(Asked(List(4) { key(it + 1) }, skips = 0, atRunStart = true)), source.asked)

        vm.answerWith()
        assertEquals(Asked(List(4) { key(it + 1) }, skips = 0, atRunStart = false), source.asked.last())
        assertEquals(2, source.asked.size)
        assertEquals(List(5) { key(it) }, vm.keys)
    }

    @Test
    fun aGentleStartKeepsThreeCardsAndTheRecapSaysWhy() {
        val service = FakeFeedService(run = FeedSamples.run().copy(exhausted = true))
        val source = Scripted(RunAdvice(DropRisk.RISING, setOf(PaceSignal.LAST_SESSION_ENDED_BADLY), keep = 2))
        val vm = viewModel(service, source)

        assertEquals(listOf(key(0), key(1), key(2)), vm.keys)
        assertEquals(PaceNote.GENTLE_AFTER_MISSES, vm.state.value.paceNote)
        assertEquals(3, vm.state.value.total)

        repeat(3) {
            vm.answerWith()
            vm.next()
        }
        val state = vm.state.value
        assertEquals(FluxScreenKind.RECAP, state.screen)
        // The cards left out are still to be asked: the way on stays open even when the planner said this run was the last.
        assertTrue(state.recap!!.canContinue)
        assertEquals(PaceNote.GENTLE_AFTER_MISSES, state.paceNote)
    }

    @Test
    fun whenTheRiskRisesTheSurestCardComesNextAndIsMarked() {
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.RISING, misses, nextKey = key(3)))
        val vm = viewModel(FakeFeedService(), source)
        vm.answerWith()

        assertEquals(listOf(key(0), key(3), key(1), key(2), key(4)), vm.keys)
        assertEquals(listOf(false, true, false, false, false), vm.state.value.cards.map { it.breather })
        assertNull(vm.state.value.paceNote)

        vm.next()
        assertEquals(key(3), vm.state.value.current!!.item.key)
        assertTrue(vm.state.value.current!!.breather)
    }

    @Test
    fun aHighRiskEndsTheRunOnTheSurestCard() {
        val service = FakeFeedService(run = FeedSamples.run().copy(exhausted = true))
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, misses, nextKey = key(3), keep = 1))
        val vm = viewModel(service, source)
        vm.answerWith()

        assertEquals(listOf(key(0), key(3)), vm.keys)
        assertEquals(PaceNote.CUT_AFTER_MISSES, vm.state.value.paceNote)

        vm.next()
        vm.answerWith()
        vm.next()
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        assertTrue(vm.state.value.recap!!.canContinue)
        assertEquals(2, vm.state.value.recap!!.answered)
    }

    @Test
    fun withNoCardSureEnoughTheRunEndsAfterTheAnswer() {
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, setOf(PaceSignal.GAVE_UP, PaceSignal.SKIPPED), keep = 0))
        val vm = viewModel(FakeFeedService(), source)
        vm.answerWith()

        assertEquals(listOf(key(0)), vm.keys)
        assertEquals(PaceNote.CUT_AFTER_SKIPS, vm.state.value.paceNote)
        // The verdict of the answer stays on screen until the person moves on.
        assertEquals(CardPhase.ANSWERED, vm.state.value.current!!.phase)
        vm.next()
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
    }

    @Test
    fun cardsPassedInARowAreCountedForTheSource() {
        val service = FakeFeedService()
        val source = Scripted()
        val vm = viewModel(service, source)
        vm.skip()
        assertEquals(Asked(List(4) { key(it + 1) }, skips = 1, atRunStart = false), source.asked.last())
        vm.skip()
        assertEquals(Asked(List(3) { key(it + 2) }, skips = 2, atRunStart = false), source.asked.last())
        // An answer in between starts the count again.
        vm.answerWith()
        assertEquals(0, source.asked.last().skips)
        vm.next()
        vm.skip()
        assertEquals(1, source.asked.last().skips)
        assertEquals(3, service.skipped.size)
    }

    @Test
    fun aCardPassedMayEndTheRunBeforeTheNextCardShows() {
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, setOf(PaceSignal.SKIPPED), keep = 0))
        val vm = viewModel(FakeFeedService(), source)
        vm.skip()

        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        assertEquals(PaceNote.CUT_AFTER_SKIPS, vm.state.value.paceNote)
    }

    @Test
    fun theSecondChanceOfAMissLeftOutOpensTheNextRun() {
        val service = FakeFeedService()
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, misses, nextKey = key(3), keep = 1))
        val vm = viewModel(service, source)
        val first = vm.state.value.current!!.item
        val again = first.copy(key = first.key + ":relearn", freshness = Freshness.RELEARN)
        service.outcomes.add(FeedSamples.outcome(first, typedAttempt("Se tester vraiment"), runId = 1, now = now, board = FeedSamples.board()).copy(requeue = again))
        vm.answerWith()
        // The second chance had been put at the end of the run; the run now ends on the surest card.
        assertEquals(listOf(key(0), key(3)), vm.keys)

        vm.next()
        vm.answerWith()
        vm.next()
        vm.anotherRun()

        val cards = vm.state.value.cards
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
        assertEquals(1, cards.count { it.item.freshness == Freshness.RELEARN && it.item.fact.id == first.fact.id })
        assertNull(vm.state.value.paceNote)
    }

    @Test
    fun aNewRunForgetsTheNoteOfTheOneBefore() {
        val service = FakeFeedService(run = FeedSamples.run().copy(items = listOf(FeedSamples.item(0), FeedSamples.item(1))))
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, misses, keep = 0))
        val vm = viewModel(service, source)
        vm.answerWith()
        vm.next()
        assertEquals(PaceNote.CUT_AFTER_MISSES, vm.state.value.paceNote)

        vm.anotherRun()
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
        assertNull(vm.state.value.paceNote)
    }

    @Test
    fun anAdviceThatArrivesAfterThePersonMovedOnChangesNothing() {
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, misses, nextKey = key(3), keep = 1))
        val vm = viewModel(FakeFeedService(), source)
        val gate = CompletableDeferred<Unit>()
        source.gate = gate
        vm.answerWith()
        vm.next()
        gate.complete(Unit)

        assertEquals(List(5) { key(it) }, vm.keys)
        assertEquals(key(1), vm.state.value.current!!.item.key)
        assertFalse(vm.state.value.cards.any { it.breather })
        assertNull(vm.state.value.paceNote)
    }

    @Test
    fun aRefusedAnswerAsksNothing() {
        val service = FakeFeedService()
        val source = Scripted()
        val vm = viewModel(service, source)
        val item = vm.state.value.current!!.item
        service.outcomes.add(FeedSamples.outcome(item, typedAttempt(""), runId = 1, now = now, board = FeedSamples.board()))
        vm.answerWith()

        assertTrue(vm.state.value.current!!.rejected)
        assertEquals(1, source.asked.size)
    }

    @Test
    fun aSourceThatFailsLeavesTheRunAsItIs() {
        val source = Scripted(RunAdvice(DropRisk.HIGH, misses, keep = 0)).also { it.fail = true }
        val vm = viewModel(FakeFeedService(), source)
        vm.answerWith()

        assertEquals(List(5) { key(it) }, vm.keys)
        assertEquals(CardPhase.ANSWERED, vm.state.value.current!!.phase)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun aTalkProposedAboutTheAnswerJustGivenMarksItsCard() {
        val fact = FeedSamples.item(0).fact.id
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.RISING, misses, nextKey = key(3), talk = fact))
        val service = FakeFeedService().also { nextIsMissed(it) }
        val vm = viewModel(service, source)
        vm.answerWith()

        val card = vm.state.value.current!!
        assertTrue(card.tutorOffer)
        assertFalse(card.tutorOpened)
        assertEquals(card.item.key, vm.state.value.tutorCard?.item?.key)
        // The rest of the run is adapted all the same.
        assertEquals(key(3), vm.keys[1])

        vm.tutorOpened(card.item.key)
        assertTrue(vm.state.value.cards[0].tutorOpened)
        assertNull(vm.state.value.tutorCard)
    }

    @Test
    fun aTalkAboutAnotherFactThanTheCardOnScreenMarksNothing() {
        val other = FeedSamples.item(4).fact.id
        val service = FakeFeedService().also { nextIsMissed(it) }
        val vm = viewModel(service, Scripted(RunAdvice.NONE, RunAdvice(DropRisk.LOW, emptySet(), talk = other)))
        vm.answerWith()

        assertFalse(vm.state.value.cards.any { it.tutorOffer })
        assertNull(vm.state.value.tutorCard)
        // Opening a talk that was never proposed is nothing.
        vm.tutorOpened(key(0))
        assertFalse(vm.state.value.cards[0].tutorOpened)
    }

    @Test
    fun noTalkIsProposedWhileTheTutorCouldNotAnswer() {
        val fact = FeedSamples.item(0).fact.id
        val advice = RunAdvice(DropRisk.RISING, misses, nextKey = key(3), talk = fact)
        // No cloud model ready: the tutor would open on a page of settings.
        val notReady = viewModel(FakeFeedService().also { nextIsMissed(it) }, Scripted(RunAdvice.NONE, advice), tutorReady = { false })
        notReady.answerWith()
        assertFalse(notReady.state.value.current!!.tutorOffer)
        // The rest of the adaptation does not depend on the tutor.
        assertEquals(key(3), notReady.keys[1])

        // A check that fails reads as "not ready", and nothing else breaks.
        val failing = viewModel(FakeFeedService().also { nextIsMissed(it) }, Scripted(RunAdvice.NONE, advice), tutorReady = { throw IOException("no settings") })
        failing.answerWith()
        assertFalse(failing.state.value.current!!.tutorOffer)
        assertEquals(CardPhase.ANSWERED, failing.state.value.current!!.phase)
        assertNull(failing.state.value.notice)
    }

    @Test
    fun whatIsHandedToTheTutorNeverHoldsTheExpectedAnswer() {
        val service = FakeFeedService().also { nextIsMissed(it) }
        val vm = viewModel(service, Scripted(RunAdvice.NONE, RunAdvice(DropRisk.LOW, emptySet(), talk = FeedSamples.item(0).fact.id)))
        vm.answerWith("Se tester vraiment")
        val card = vm.state.value.current!!

        val invite = inviteOf(card)
        assertEquals(FluxTutorInvite(card.item.fact.documentId, card.item.fact.passage.block, card.item.prompt, "Se tester vraiment"), invite)
        assertFalse(invite.question.contains(card.item.expected, ignoreCase = true))
        // « Je ne sais pas »: nothing was answered.
        assertNull(inviteOf(card.copy(givenText = "  ")).given)
    }

    @Test
    fun anAnswerContestedAfterwardsIsNoLongerAnIdeaThatResists() {
        val fact = FeedSamples.item(0).fact.id
        val service = FakeFeedService().also { nextIsMissed(it, contestable = true) }
        val vm = viewModel(service, Scripted(RunAdvice.NONE, RunAdvice(DropRisk.RISING, misses, talk = fact)))
        vm.answerWith()
        assertTrue(vm.state.value.current!!.proposesTutor)
        assertEquals(key(0), vm.state.value.tutorCard?.item?.key)

        // « Ma réponse était juste »: the person says it was no miss.
        vm.contest()

        assertTrue(vm.state.value.current!!.contested)
        assertFalse(vm.state.value.current!!.proposesTutor)
        assertNull(vm.state.value.tutorCard)
    }

    @Test
    fun anAdviceStillAppliesWhenACardToComeLeftWhileTheLogWasRead() {
        val first = FeedSamples.item(0)
        val again = first.copy(key = first.key + ":relearn", freshness = Freshness.RELEARN)
        val service = FakeFeedService().also { nextIsMissed(it, contestable = true, again = again) }
        val source = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, misses, nextKey = key(3), keep = 1))
        val vm = viewModel(service, source)
        val gate = CompletableDeferred<Unit>()
        source.gate = gate
        vm.answerWith()
        // The second chance waits at the end of the run; the advice is still being read when the person contests the verdict,
        // which takes that second chance away.
        assertEquals(6, vm.state.value.cards.size)
        vm.contest()
        assertEquals(5, vm.state.value.cards.size)
        gate.complete(Unit)

        assertEquals(listOf(key(0), key(3)), vm.keys)
        assertEquals(PaceNote.CUT_AFTER_MISSES, vm.state.value.paceNote)
    }

    @Test
    fun aTalkIsNeverProposedUnderAnAnswerThatWasFound() {
        // Whatever the source says: the fake service judges this answer right.
        val fact = FeedSamples.item(0).fact.id
        val vm = viewModel(FakeFeedService(), Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, misses, talk = fact)))
        vm.answerWith()

        assertFalse(vm.state.value.current!!.tutorOffer)
        assertNull(vm.state.value.tutorCard)
    }

    @Test
    fun theLastCardOfARunCanStillBeTalkedAbout() {
        val service = FakeFeedService(run = FeedSamples.run().copy(items = listOf(FeedSamples.item(0)))).also { nextIsMissed(it) }
        val source = Scripted(RunAdvice(DropRisk.LOW, emptySet(), talk = FeedSamples.item(0).fact.id))
        val vm = viewModel(service, source)
        // A run of one card has nothing to adapt at its start: the source is not asked.
        assertTrue(source.asked.isEmpty())

        vm.answerWith()
        assertEquals(listOf(Asked(emptyList(), skips = 0, atRunStart = false)), source.asked)
        assertTrue(vm.state.value.current!!.tutorOffer)

        vm.next()
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        assertEquals(key(0), vm.state.value.tutorCard?.item?.key)
    }

    @Test
    fun theNoteSaysTheReasonThePersonCanCheck() {
        assertEquals(PaceNote.GENTLE_AFTER_MISSES, PaceNote.of(setOf(PaceSignal.LAST_SESSION_ENDED_BADLY, PaceSignal.LONGER_AWAY_THAN_USUAL), atStart = true))
        assertEquals(PaceNote.GENTLE_AFTER_DAYS, PaceNote.of(setOf(PaceSignal.LONGER_AWAY_THAN_USUAL), atStart = true))
        assertEquals(PaceNote.CUT_AFTER_MISSES, PaceNote.of(setOf(PaceSignal.SKIPPED, PaceSignal.MISSES_IN_A_ROW), atStart = false))
        assertEquals(PaceNote.CUT_AFTER_SKIPS, PaceNote.of(setOf(PaceSignal.GAVE_UP, PaceSignal.PAST_USUAL_LENGTH), atStart = false))
        assertEquals(PaceNote.CUT_USUAL_LENGTH, PaceNote.of(setOf(PaceSignal.PAST_USUAL_LENGTH, PaceSignal.HINTS, PaceSignal.RHYTHM_BROKEN), atStart = false))
        assertEquals(PaceNote.CUT, PaceNote.of(setOf(PaceSignal.HINTS, PaceSignal.RHYTHM_BROKEN), atStart = false))
    }
}
