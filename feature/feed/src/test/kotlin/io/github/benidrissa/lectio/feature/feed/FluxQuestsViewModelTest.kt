package io.github.benidrissa.lectio.feature.feed

import io.github.benidrissa.lectio.feed.Quest
import io.github.benidrissa.lectio.feed.QuestBoard
import io.github.benidrissa.lectio.feed.QuestKind
import io.github.benidrissa.lectio.feed.service.QuestSource
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.FeedService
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset

/** The quests of the day in the logic of the Flux screen: when they are read, and when a card says « Quête accomplie ». */
@OptIn(ExperimentalCoroutinesApi::class)
class FluxQuestsViewModelTest {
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

    /** Answers each reading with the next board; the last one stays. [gate] holds the next reading until it is completed. */
    private class Scripted(vararg boards: QuestBoard) : QuestSource {
        private val left = ArrayDeque(boards.toList())
        var asked = 0
        var fail = false
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun board(now: Long): QuestBoard {
            asked++
            if (fail) throw IOException("no quests")
            val board = if (left.size > 1) left.removeFirst() else left.first()
            val held = gate
            gate = null
            held?.await()
            return board
        }
    }

    private fun board(effort: Int = 0, lucid: Int = 0, day: Long = 20_000L) =
        QuestBoard(day, listOf(Quest(QuestKind.EFFORT, 5, effort), Quest(QuestKind.REVENGE, 1, 0), Quest(QuestKind.LUCID, 3, lucid)))

    private fun viewModel(service: FeedService, quests: QuestSource?): FluxViewModel =
        FluxViewModel(
            feed = service,
            supply = null,
            documents = graph.documents,
            dictation = { graph.dictation },
            clock = { now },
            zone = { ZoneOffset.UTC },
            workDispatcher = dispatcher,
            quests = quests,
        ).also { it.start() }

    private fun FluxViewModel.answerWith(text: String = "Se tester vraiment") {
        type(text)
        answer(Confidence.SURE)
    }

    @Test
    fun theQuestsAreReadWhenARunIsShown() {
        val source = Scripted(board(effort = 2))
        val vm = viewModel(FakeFeedService(), source)

        assertEquals(board(effort = 2), vm.state.value.quests)
        assertEquals(1, source.asked)
    }

    @Test
    fun withoutASourceThereAreNoQuests() {
        val vm = viewModel(FakeFeedService(), quests = null)
        vm.answerWith()

        assertNull(vm.state.value.quests)
        assertEquals(emptyList<QuestKind>(), vm.state.value.current!!.questsDone)
    }

    @Test
    fun anAnswerThatCompletesAQuestSaysSoOnItsCard() {
        val source = Scripted(board(effort = 3, lucid = 2), board(effort = 4, lucid = 3))
        val vm = viewModel(FakeFeedService(), source)
        vm.answerWith()

        val state = vm.state.value
        assertEquals(CardPhase.ANSWERED, state.current!!.phase)
        assertEquals(listOf(QuestKind.LUCID), state.current!!.questsDone)
        assertEquals(board(effort = 4, lucid = 3), state.quests)
    }

    @Test
    fun aQuestThatOnlyMovesOrWasAlreadyDoneIsNotTold() {
        val source = Scripted(board(effort = 3, lucid = 3), board(effort = 4, lucid = 3))
        val vm = viewModel(FakeFeedService(), source)
        vm.answerWith()

        assertEquals(emptyList<QuestKind>(), vm.state.value.current!!.questsDone)
        assertEquals(4, vm.state.value.quests!!.quests.first().done)
    }

    @Test
    fun theLastQuestOfTheDayMakesTheBoardComplete() {
        val almost = QuestBoard(20_000L, listOf(Quest(QuestKind.EFFORT, 5, 4), Quest(QuestKind.REVENGE, 1, 1), Quest(QuestKind.LUCID, 3, 3)))
        val all = almost.copy(quests = almost.quests.map { it.copy(done = it.target) })
        val vm = viewModel(FakeFeedService(), Scripted(almost, all))
        vm.answerWith()

        assertEquals(listOf(QuestKind.EFFORT), vm.state.value.current!!.questsDone)
        assertTrue(vm.state.value.quests!!.allComplete)
    }

    @Test
    fun aBoardOfANewDayTellsNothingDone() {
        // Midnight passed between the two readings: the quests of the new day are other quests.
        val source = Scripted(board(lucid = 2), board(lucid = 3, day = 20_001L))
        val vm = viewModel(FakeFeedService(), source)
        vm.answerWith()

        assertEquals(emptyList<QuestKind>(), vm.state.value.current!!.questsDone)
        assertEquals(20_001L, vm.state.value.quests!!.day)
    }

    @Test
    fun aRefusedAnswerDoesNotReadTheQuests() {
        val service = FakeFeedService()
        val source = Scripted(board())
        val vm = viewModel(service, source)
        val item = vm.state.value.current!!.item
        service.outcomes.add(FeedSamples.outcome(item, typedAttempt(""), runId = 1, now = now, board = FeedSamples.board()))
        vm.answerWith()

        assertTrue(vm.state.value.current!!.rejected)
        assertEquals(1, source.asked)
    }

    @Test
    fun aSourceThatFailsLeavesTheScreenWorking() {
        val source = Scripted(board()).also { it.fail = true }
        val vm = viewModel(FakeFeedService(), source)
        assertEquals(FluxScreenKind.CARDS, vm.state.value.screen)
        assertNull(vm.state.value.quests)

        vm.answerWith()
        assertEquals(CardPhase.ANSWERED, vm.state.value.current!!.phase)
        assertNull(vm.state.value.notice)

        // It answers again: the board arrives, and nothing is told done for an answer it did not see before.
        source.fail = false
        vm.next()
        vm.answerWith()
        assertEquals(board(), vm.state.value.quests)
        assertEquals(emptyList<QuestKind>(), vm.state.value.current!!.questsDone)
    }

    @Test
    fun aContestedAnswerMayCompleteAQuest() {
        val service = FakeFeedService()
        val source = Scripted(board(lucid = 1), board(lucid = 2), board(lucid = 3))
        val vm = viewModel(service, source)
        val item = vm.state.value.current!!.item
        service.outcomes.add(FeedSamples.outcome(item, typedAttempt("Se tester vraiment"), runId = 1, now = now, board = FeedSamples.board()).copy(contestable = true))
        vm.answerWith()
        assertEquals(emptyList<QuestKind>(), vm.state.value.current!!.questsDone)

        vm.contest()

        assertEquals(listOf(1L), service.contested)
        assertEquals(listOf(QuestKind.LUCID), vm.state.value.current!!.questsDone)
    }

    @Test
    fun aSlowFirstReadingDoesNotLandAfterTheOneOfTheFirstAnswer() {
        val gate = CompletableDeferred<Unit>()
        val source = Scripted(board(lucid = 2), board(lucid = 3)).also { it.gate = gate }
        val vm = viewModel(FakeFeedService(), source)
        // The reading of the start of the run is still on its way when the person answers.
        assertNull(vm.state.value.quests)
        vm.answerWith()
        assertNull(vm.state.value.quests)
        gate.complete(Unit)

        // Both readings landed in the order they were asked: the answer is compared with the board of the start.
        assertEquals(2, source.asked)
        assertEquals(board(lucid = 3), vm.state.value.quests)
        assertEquals(listOf(QuestKind.LUCID), vm.state.value.current!!.questsDone)
    }

    @Test
    fun onADayWithoutQuestsAnAnswerReadsNothing() {
        val none = QuestBoard(20_000L, emptyList())
        val source = Scripted(none)
        val service = FakeFeedService(run = FeedSamples.run().copy(items = listOf(FeedSamples.item(0), FeedSamples.item(1))))
        val vm = viewModel(service, source)
        assertEquals(1, source.asked)

        vm.answerWith()
        assertEquals(1, source.asked)
        // A new run looks again: the day may now have enough to set quests.
        vm.next()
        vm.answerWith()
        vm.next()
        vm.anotherRun()
        assertEquals(2, source.asked)
    }

    @Test
    fun theEndStateReadsTheQuestsAgain() {
        val service = FakeFeedService(run = FeedSamples.run().copy(items = listOf(FeedSamples.item(0))))
        val source = Scripted(board(effort = 1), board(effort = 2), board(effort = 3))
        val vm = viewModel(service, source)
        vm.answerWith()
        vm.next()
        assertEquals(FluxScreenKind.RECAP, vm.state.value.screen)
        assertEquals(board(effort = 2), vm.state.value.quests)

        vm.finish()
        assertEquals(FluxScreenKind.END, vm.state.value.screen)
        assertEquals(board(effort = 3), vm.state.value.quests)
    }
}
