package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentences an AI chooses for the skim mode, as the reader's view model asks for them: against the fake model of the tests,
 * nothing here touches a network or needs a key.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderKeySentencesViewModelTest {
    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private fun vmTest(body: suspend TestScope.() -> Unit): TestResult =
        runTest {
            try {
                body()
            } finally {
                scopes.forEach { it.cancel() }
                scopes.clear()
            }
        }

    /**
     * A reader in skim mode on a manual whose blocks 0, 10, 20 and 30 are headings and the others paragraphs of three sentences, with
     * blocks 0 to 4 on screen: four paragraphs to choose in.
     */
    private inner class Harness(testScope: TestScope, cloud: Boolean = true, withAi: Boolean = true) {
        val graph = FakeGraph()
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val vm: ReaderViewModel

        init {
            graph.addDocument(DOC, syntheticContent(40, sectionEvery = 10))
            if (cloud) graph.ai.set(AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true))
            graph.ai.model = "claude-opus-5-5"
            graph.ai.usage = LlmUsage(inputTokens = 1_000, outputTokens = 400, thinkingTokens = 350)
            val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
            vm =
                ReaderViewModel(
                    DOC, null, null,
                    graph.documents, graph.coach, graph.sessions, graph.questions, graph.audio, graph.voices, graph.pronunciation, graph.settings,
                    ai = if (withAi) graph.ai else null,
                    scopeOverride = scope, compute = dispatcher,
                )
            run()
            vm.toggleSkim()
            run()
            vm.onViewport(0, 4)
            run()
        }

        val state: ReaderState get() = vm.state.value
        val keys: KeySentencesUi get() = state.keys

        fun run(millis: Long = 0) {
            scheduler.advanceTimeBy(millis)
            scheduler.runCurrent()
        }

        fun ask(reply: String) {
            graph.ai.reply = reply
            vm.askKeySentences()
            run()
        }
    }

    private val cost = (1_000 * 4.0 + 400 * 20.0) / 1_000_000

    @Test
    fun openingTheSheetSaysWhatWouldBeSentAndSendsNothing() =
        vmTest {
            val h = Harness(this)
            assertTrue(h.state.skim)
            assertTrue(h.state.keysOffered)
            h.vm.openKeySentences()
            h.run()
            assertEquals(ReaderSheet.KeySentences, h.state.sheet)
            assertEquals(true, h.keys.ready)
            // The heading is not a paragraph to choose in.
            assertEquals(4, h.keys.offerBlocks)
            assertTrue(h.keys.offerWords > 0)
            assertFalse(h.keys.offerCut)
            assertEquals(KeyPhase.IDLE, h.keys.phase)
            assertTrue(h.graph.ai.requests.isEmpty())
            assertTrue(h.keys.picks.isEmpty())
        }

    @Test
    fun oneTouchAsksOnceForTheParagraphsOnScreenAndGivesTheFigures() =
        vmTest {
            val h = Harness(this)
            h.vm.openKeySentences()
            h.run()
            h.ask("1: 2\n2: 1\n3: 3\n4: 1,2")

            val request = h.graph.ai.requests.single()
            assertEquals(LlmRoute.CLOUD, request.route)
            assertEquals(CloudModel.MAIN, request.cloudModel)
            assertTrue(request.prompt, "[4]" in request.prompt && "[5]" !in request.prompt)
            assertTrue(request.prompt, "du bloc 4" in request.prompt && "du bloc 5" !in request.prompt)

            assertEquals(mapOf(1 to listOf(1), 2 to listOf(0), 3 to listOf(2), 4 to listOf(0, 1)), h.keys.picks)
            assertEquals(h.keys.picks, h.keys.drawn)
            assertEquals(setOf(1, 2, 3, 4), h.keys.asked)
            assertEquals(KeyPhase.DONE, h.keys.phase)
            val figures = h.keys.last!!
            assertEquals(4, figures.asked)
            assertEquals(4, figures.answered)
            // Block 2 keeps its first sentence: three paragraphs change on screen.
            assertEquals(3, figures.moved)
            assertEquals(cost, figures.costUsd!!, 1e-12)
            assertEquals("claude-opus-5-5", figures.model)
            assertEquals(1_000, figures.inputTokens)
            assertEquals(400, figures.outputTokens)
            assertEquals(350, figures.thinkingTokens)
            assertTrue(figures.millis >= 0)
            assertEquals(cost, h.keys.spentUsd, 1e-12)
            assertEquals(1, h.keys.requests)

            // The same page has nothing left to ask: a second touch sends nothing.
            assertEquals(0, h.keys.offerBlocks)
            h.ask("1: 3")
            assertEquals(1, h.graph.ai.requests.size)
            assertEquals(listOf(1), h.keys.picks[1])
        }

    @Test
    fun theNextPageAsksOnlyForWhatWasNotSentYet() =
        vmTest {
            val h = Harness(this)
            h.ask("1: 2\n2: 2\n3: 2\n4: 2")
            h.vm.onViewport(3, 7)
            h.run()
            h.vm.openKeySentences()
            h.run()
            assertEquals(3, h.keys.offerBlocks)
            h.ask("1: 3\n3: 3")

            val second = h.graph.ai.requests.last()
            assertEquals(2, h.graph.ai.requests.size)
            assertTrue(second.prompt, "du bloc 5" in second.prompt && "du bloc 7" in second.prompt)
            assertFalse(second.prompt, "du bloc 3" in second.prompt || "du bloc 4" in second.prompt)
            // What was chosen on the first page stays; block 6 got no answer and keeps its first sentence, without being asked again.
            assertEquals(mapOf(1 to listOf(1), 2 to listOf(1), 3 to listOf(1), 4 to listOf(1), 5 to listOf(2), 7 to listOf(2)), h.keys.picks)
            assertEquals(3, h.keys.last!!.asked)
            assertEquals(2, h.keys.last!!.answered)
            assertEquals(setOf(1, 2, 3, 4, 5, 6, 7), h.keys.asked)
            assertEquals(2 * cost, h.keys.spentUsd, 1e-12)
            assertEquals(2, h.keys.requests)
            assertEquals(0, h.keys.offerBlocks)
        }

    @Test
    fun theSmallModelAnswersOnlyWhenThePersonChoosesIt() =
        vmTest {
            val h = Harness(this)
            h.vm.setKeyModel(CloudModel.SMALL)
            h.graph.ai.model = "claude-haiku-5-5"
            h.ask("1: 2")
            assertEquals(CloudModel.SMALL, h.graph.ai.requests.single().cloudModel)
            assertEquals(CloudModel.SMALL, h.keys.model)
            assertEquals("claude-haiku-5-5", h.keys.last!!.model)
            assertEquals((1_000 * 0.10 + 400 * 0.50) / 1_000_000, h.keys.last!!.costUsd!!, 1e-12)
        }

    @Test
    fun theSwitchPutsTheFirstSentencesBackWithoutForgettingTheChoices() =
        vmTest {
            val h = Harness(this)
            h.ask("1: 2")
            assertEquals(mapOf(1 to listOf(1)), h.keys.drawn)
            h.vm.showKeySentences(false)
            assertTrue(h.keys.drawn.isEmpty())
            assertEquals(mapOf(1 to listOf(1)), h.keys.picks)
            h.vm.showKeySentences(true)
            assertEquals(mapOf(1 to listOf(1)), h.keys.drawn)
        }

    @Test
    fun withoutAKeyTheSheetSaysSoAndNothingLeaves() =
        vmTest {
            val h = Harness(this, cloud = false)
            h.vm.openKeySentences()
            h.run()
            assertEquals(false, h.keys.ready)
            h.ask("1: 2")
            assertEquals(KeyPhase.FAILED, h.keys.phase)
            assertTrue(h.graph.ai.requests.isEmpty())
            assertTrue(h.keys.picks.isEmpty())
            assertEquals(0, h.keys.requests)
            assertEquals(0.0, h.keys.spentUsd, 0.0)
        }

    @Test
    fun aFailureIsShownCountedWhenItWasBilledAndCanBeTriedAgain() =
        vmTest {
            val h = Harness(this)
            h.graph.ai.failure = LlmException(LlmFailure.OTHER, "La réponse a été coupée.", detail = LlmDetail.TRUNCATED, usage = LlmUsage(1_000, 100))
            h.ask("1: 2")
            assertEquals(KeyPhase.FAILED, h.keys.phase)
            assertEquals("La réponse a été coupée.", h.keys.error)
            assertEquals((1_000 * 4.0 + 100 * 20.0) / 1_000_000, h.keys.spentUsd, 1e-12)
            assertEquals(1, h.keys.requests)
            assertTrue(h.keys.picks.isEmpty())
            assertNull(h.keys.last)
            // Nothing was answered: the paragraphs are still to be asked about.
            assertEquals(4, h.keys.offerBlocks)

            h.graph.ai.failure = null
            h.ask("1: 2")
            assertEquals(KeyPhase.DONE, h.keys.phase)
            assertNull(h.keys.error)
            assertEquals(mapOf(1 to listOf(1)), h.keys.picks)
            assertEquals(2, h.keys.requests)

            // A network failure bills nothing and counts no request.
            val offline = Harness(this)
            offline.graph.ai.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            offline.ask("1: 2")
            assertEquals(KeyPhase.FAILED, offline.keys.phase)
            assertEquals(0, offline.keys.requests)
            assertEquals(0.0, offline.keys.spentUsd, 0.0)
            assertEquals(true, offline.keys.ready ?: true)
        }

    @Test
    fun aReaderWithoutAnAiOffersNothing() =
        vmTest {
            val h = Harness(this, withAi = false)
            assertFalse(h.state.keysOffered)
            h.vm.openKeySentences()
            h.run()
            assertNull(h.state.sheet)
            h.vm.askKeySentences()
            h.run()
            assertTrue(h.graph.ai.requests.isEmpty())
        }

    @Test
    fun amountsAndDurationsAreWrittenTheFrenchWay() {
        assertEquals("0,0120 $", formatKeyUsd(0.012))
        assertEquals("0,0003 $", formatKeyUsd(0.0003))
        assertEquals("1,2346 $", formatKeyUsd(1.23456))
        assertEquals("0,0000 $", formatKeyUsd(0.0))
        // Too small for four decimals: the screen then says "moins de 0,0001 $" rather than nothing.
        assertNull(formatKeyUsd(0.00002))
        assertEquals("3,2", formatKeySeconds(3_240))
        assertEquals("0,0", formatKeySeconds(-5))
    }

    private companion object {
        const val DOC = "manuel"
    }
}
