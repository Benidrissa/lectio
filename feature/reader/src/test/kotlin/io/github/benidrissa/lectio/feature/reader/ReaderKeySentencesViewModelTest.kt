package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.KeyPick
import io.github.benidrissa.lectio.model.KeySentenceSettings
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.model.SpeechAnswer
import io.github.benidrissa.lectio.model.keyTextMark
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
     * A reader in skim mode on a manual of six pages of ten blocks: each opens on a heading (blocks 0, 10, 20…), followed by nine
     * paragraphs of three sentences. Blocks 0 to 4 are on screen: the first page, nine paragraphs to choose in.
     */
    private inner class Harness(testScope: TestScope, cloud: Boolean = true, withAi: Boolean = true, val graph: FakeGraph = FakeGraph(), skim: Boolean = true) {
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val vm: ReaderViewModel

        init {
            graph.addDocument(DOC, manual())
            if (cloud) graph.ai.set(AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true))
            // A graph that already served a reader keeps what its test set on it.
            if (graph.ai.model == "fake") graph.ai.model = "claude-opus-5-5"
            if (graph.ai.usage == null) graph.ai.usage = LlmUsage(inputTokens = 1_000, outputTokens = 400, thinkingTokens = 350)
            val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
            vm =
                ReaderViewModel(
                    DOC, null, null,
                    graph.documents, graph.coach, graph.sessions, graph.questions, graph.audio, graph.voices, graph.pronunciation, graph.settings,
                    ai = if (withAi) graph.ai else null,
                    keyStore = graph.keySentences,
                    scopeOverride = scope, compute = dispatcher,
                )
            run()
            if (skim) {
                vm.toggleSkim()
                run()
            }
            vm.onViewport(0, 4)
            run()
        }

        /** The paragraphs the request numbered [index] (from 0) asked about: those whose sentences it numbered. */
        fun asked(index: Int): List<Int> = ASKED.findAll(graph.ai.requests[index].prompt).map { it.groupValues[1].toInt() }.toList()

        /** What is kept with the document. */
        fun stored() = kotlinx.coroutines.runBlocking { graph.keySentences.read(DOC) }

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

    // ---- the voice of the skim says what is put forward ------------------------------------------------------------------

    private fun Harness.startVoice() {
        kotlinx.coroutines.runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        vm.onAudioClicked()
        run()
    }

    private fun Harness.choose(reply: String) {
        vm.openKeySentences()
        run()
        ask(reply)
    }

    /** What the voice would say for the paragraph [block] if it prepared it now. */
    private suspend fun Harness.said(block: Int): SpeechAnswer {
        val request = graph.audio.request!!
        val index = request.items.indexOfFirst { it.block == block }
        return request.source!!.textFor(index, request.items[index])
    }

    @Test
    fun theVoiceOfTheSkimSaysTheSentencesTheAiChoseAndNotTheFirstOnes() =
        vmTest {
            val h = Harness(this)
            h.choose("1: 2\n2: 1\n3: 3\n4: 1,2")
            h.startVoice()
            val request = h.graph.audio.request!!
            assertTrue(request.skim)
            assertFalse(request.source!!.translates)
            assertFalse(h.graph.audio.state.value.translated)
            assertFalse(h.graph.audio.state.value.preparable)
            // The request is the skeleton it always was: the heading, then one item for each paragraph.
            assertEquals(listOf(0, 1, 2, 3, 4, 5), request.items.take(6).map { it.block })
            // Block 1: the second sentence was chosen. It is said in place of the first, and the highlight goes to it.
            assertEquals(SpeechAnswer.Say("Deuxième phrase du bloc 1.", "Deuxième phrase du bloc 1.", 1), h.said(1))
            assertEquals(SpeechAnswer.Say("Troisième phrase du bloc 3.", "Troisième phrase du bloc 3.", 2), h.said(3))
            // Two sentences chosen: both, in the order of the text.
            assertEquals(SpeechAnswer.Say("Première phrase du bloc 4. Deuxième phrase du bloc 4.", "Première phrase du bloc 4. Deuxième phrase du bloc 4.", 0), h.said(4))
            // Block 2 keeps its first sentence, block 5 got no answer, and a heading is no paragraph: said as they always were.
            assertEquals(SpeechAnswer.AsIs, h.said(2))
            assertEquals(SpeechAnswer.AsIs, h.said(5))
            assertEquals(SpeechAnswer.AsIs, h.said(0))
        }

    @Test
    fun withoutAnyChoiceTheVoiceOfTheSkimIsTheOneItWas() =
        vmTest {
            val h = Harness(this)
            h.startVoice()
            val request = h.graph.audio.request!!
            assertTrue(request.skim)
            assertNull(request.source)
            assertTrue(h.graph.audio.state.value.preparable)
        }

    @Test
    fun choicesThatArriveWhileTheVoiceIsOnAreSaidWithoutStartingItAgain() =
        vmTest {
            val h = Harness(this)
            h.choose("1: 2")
            h.startVoice()
            val request = h.graph.audio.request!!
            assertEquals(SpeechAnswer.AsIs, h.said(11))
            // The next page is asked about while the voice reads the first.
            h.vm.onViewport(10, 14)
            h.run()
            h.ask("1: 3")
            assertEquals(listOf(2), h.keys.picks[11])
            assertSame(request, h.graph.audio.request)
            assertEquals(1, h.graph.audio.refreshes)
            assertEquals(SpeechAnswer.Say("Troisième phrase du bloc 11.", "Troisième phrase du bloc 11.", 2), h.said(11))
        }

    @Test
    fun aVoiceStartedBeforeAnyChoiceStartsAgainToFollowTheFirstOnes() =
        vmTest {
            val h = Harness(this)
            h.startVoice()
            val first = h.graph.audio.request!!
            assertNull(first.source)
            h.choose("1: 2")
            val second = h.graph.audio.request!!
            assertNotSame(first, second)
            assertEquals(SpeechAnswer.Say("Deuxième phrase du bloc 1.", "Deuxième phrase du bloc 1.", 1), h.said(1))
        }

    @Test
    fun puttingTheFirstSentencesBackMakesTheVoiceSayThemAgain() =
        vmTest {
            val h = Harness(this)
            h.choose("1: 2")
            h.startVoice()
            val request = h.graph.audio.request!!
            assertTrue(h.said(1) is SpeechAnswer.Say)
            h.vm.showKeySentences(false)
            h.run()
            assertSame(request, h.graph.audio.request)
            assertEquals(1, h.graph.audio.refreshes)
            assertEquals(SpeechAnswer.AsIs, h.said(1))
            h.vm.showKeySentences(true)
            h.run()
            assertEquals(2, h.graph.audio.refreshes)
            assertTrue(h.said(1) is SpeechAnswer.Say)
        }

    @Test
    fun aTouchOnTheChosenSentenceBringsTheVoiceToItsParagraph() =
        vmTest {
            val h = Harness(this)
            h.choose("1: 2\n3: 3")
            h.startVoice()
            // The third sentence of block 3 is the one put forward: a touch on it is a touch on what the voice says for that block.
            h.vm.onSentenceTap(3, 2)
            h.run()
            assertEquals(3, h.graph.audio.state.value.block)
        }

    @Test
    fun turningTheSkimOffGivesTheVoiceTheWholeTextAgain() =
        vmTest {
            val h = Harness(this)
            h.choose("1: 2")
            h.startVoice()
            assertNotNull(h.graph.audio.request!!.source)
            h.vm.toggleSkim()
            h.run()
            val whole = h.graph.audio.request!!
            assertFalse(whole.skim)
            assertNull(whole.source)
            assertTrue(h.graph.audio.state.value.preparable)
        }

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
            // The page the screen is in, whole: its nine paragraphs, of which the heading is not one. Fifteen words each, two of heading.
            assertEquals(9, h.keys.offerBlocks)
            assertEquals(9 * 15 + 2, h.keys.offerWords)
            assertFalse(h.keys.offerCut)
            assertEquals(KeyPhase.IDLE, h.keys.phase)
            assertTrue(h.graph.ai.requests.isEmpty())
            assertTrue(h.keys.picks.isEmpty())
        }

    @Test
    fun oneTouchAsksOnceForThePageOnScreenAndGivesTheFigures() =
        vmTest {
            val h = Harness(this)
            h.vm.openKeySentences()
            h.run()
            h.ask("1: 2\n2: 1\n3: 3\n4: 1,2")

            val request = h.graph.ai.requests.single()
            assertEquals(LlmRoute.CLOUD, request.route)
            assertEquals(CloudModel.MAIN, request.cloudModel)
            // The whole page, below the screen too, and nothing of the next one.
            assertTrue(request.prompt, request.prompt.startsWith("<page>\n## Chapitre 1\n\n[1]\n(1) Première phrase du bloc 1."))
            assertEquals((1..9).toList(), h.asked(0))
            assertTrue(request.prompt, "du bloc 9." in request.prompt && "du bloc 10." !in request.prompt && "Chapitre 2" !in request.prompt)

            assertEquals(mapOf(1 to listOf(1), 2 to listOf(0), 3 to listOf(2), 4 to listOf(0, 1)), h.keys.picks)
            assertEquals(h.keys.picks, h.keys.drawn)
            // The five paragraphs the model said nothing about were asked about all the same.
            assertEquals((1..9).toSet(), h.keys.asked)
            assertEquals(KeyPhase.DONE, h.keys.phase)
            val figures = h.keys.last!!
            assertEquals(9, figures.asked)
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
    fun theNextPageIsAskedAboutAloneAndAPagePartlyAskedAboutGoesWholeForWhatIsLeft() =
        vmTest {
            // An earlier version asked screen by screen: the first four paragraphs of the page were asked about, the others not.
            val graph = FakeGraph()
            val content = manual()
            graph.keySentences.update(DOC) { kept -> kept.copy(picks = (1..4).associateWith { KeyPick(listOf(1), keyTextMark(content.blocks[it].text), "claude-opus-5-5") }) }
            val h = Harness(this, graph = graph)
            assertEquals((1..4).associateWith { listOf(1) }, h.keys.picks)
            h.vm.openKeySentences()
            h.run()
            assertEquals(5, h.keys.offerBlocks)
            assertEquals(9 * 15 + 2, h.keys.offerWords)
            h.ask("1: 3\n3: 3")

            val first = h.graph.ai.requests.single()
            assertEquals((5..9).toList(), h.asked(0))
            // What was asked about before is on the page the model reads, as text in which there is nothing to choose.
            assertTrue(first.prompt, "\n\nPremière phrase du bloc 3. Deuxième phrase du bloc 3. Troisième phrase du bloc 3.\n\n" in first.prompt)
            // Block 6 got no answer and keeps its first sentence, without being asked again.
            assertEquals((1..4).associateWith { listOf(1) } + mapOf(5 to listOf(2), 7 to listOf(2)), h.keys.picks)
            assertEquals(5, h.keys.last!!.asked)
            assertEquals(2, h.keys.last!!.answered)
            assertEquals((1..9).toSet(), h.keys.asked)
            assertEquals(0, h.keys.offerBlocks)

            // The foot of that page and the top of the next on screen: the next one only, the first is not sent again.
            h.vm.onViewport(8, 12)
            h.run()
            h.vm.openKeySentences()
            h.run()
            assertEquals(9, h.keys.offerBlocks)
            h.ask("1: 2")
            assertEquals(2, h.graph.ai.requests.size)
            val second = h.graph.ai.requests.last()
            assertEquals((11..19).toList(), h.asked(1))
            assertTrue(second.prompt, second.prompt.startsWith("<page>\n## Chapitre 2\n\n[1]\n"))
            assertFalse(second.prompt, "du bloc 9." in second.prompt || "du bloc 20." in second.prompt)
            assertEquals(listOf(1), h.keys.picks[11])
            assertEquals((1..19).toSet() - 10, h.keys.asked)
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
    fun aFailureTheServiceBilledIsCountedAndItsParagraphsAreNotSentAgain() =
        vmTest {
            val h = Harness(this)
            h.graph.ai.failure = LlmException(LlmFailure.OTHER, "La réponse a été coupée.", detail = LlmDetail.TRUNCATED, usage = LlmUsage(1_000, 100))
            h.ask("1: 2")
            assertEquals(KeyPhase.FAILED, h.keys.phase)
            assertEquals("La réponse a été coupée.", h.keys.error)
            assertTrue(h.keys.failedBilled)
            assertEquals((1_000 * 4.0 + 100 * 20.0) / 1_000_000, h.keys.spentUsd, 1e-12)
            assertEquals(1, h.keys.requests)
            assertTrue(h.keys.picks.isEmpty())
            assertNull(h.keys.last)
            // Sent and paid for: the nine paragraphs keep their first sentence and are not asked about a second time, now or at a later visit.
            assertEquals((1..9).toSet(), h.keys.asked)
            assertEquals(0, h.keys.offerBlocks)
            assertEquals((1..9).toSet(), h.stored().picks.keys)
            assertTrue(h.stored().picks.values.all { it.sentences.isEmpty() })
            h.graph.ai.failure = null
            h.ask("1: 2")
            assertEquals("the same page is not paid for twice", 1, h.graph.ai.requests.size)
            assertEquals((1..9).toSet(), Harness(this, graph = h.graph).keys.asked)

            // The next page is asked about as usual, and the failure is no longer shown.
            h.vm.onViewport(10, 14)
            h.run()
            h.ask("1: 2")
            assertEquals(2, h.graph.ai.requests.size)
            assertEquals(KeyPhase.DONE, h.keys.phase)
            assertNull(h.keys.error)
            assertFalse(h.keys.failedBilled)
            assertEquals(mapOf(11 to listOf(1)), h.keys.picks)
            assertEquals(2, h.keys.requests)

            // A network failure bills nothing, counts no request, and the page can be asked about again.
            val offline = Harness(this)
            offline.graph.ai.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            offline.ask("1: 2")
            assertEquals(KeyPhase.FAILED, offline.keys.phase)
            assertFalse(offline.keys.failedBilled)
            assertEquals(0, offline.keys.requests)
            assertEquals(0.0, offline.keys.spentUsd, 0.0)
            assertEquals(true, offline.keys.ready ?: true)
            assertTrue(offline.keys.asked.isEmpty())
            offline.graph.ai.failure = null
            offline.ask("1: 2")
            assertEquals(KeyPhase.DONE, offline.keys.phase)
            assertEquals(mapOf(1 to listOf(1)), offline.keys.picks)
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

    // ---- the automatic mode, and what is kept ---------------------------------------------------------------------------------

    /** Every paragraph asked about gets its second sentence. */
    private val seconds = (1..40).joinToString("\n") { "$it: 2" }

    @Test
    fun turningTheAutomaticModeOnAsksForThePageOnScreenThenForTheNextOneAndTheChoiceIsRemembered() =
        vmTest {
            val h = Harness(this)
            h.graph.ai.reply = seconds
            assertFalse(h.keys.auto)
            h.run(10_000)
            assertTrue("nothing leaves by itself until the person says so", h.graph.ai.requests.isEmpty())

            h.vm.setKeyAuto(true)
            h.run()
            // The page being read first, alone: its answer is the one the person is waiting for.
            assertEquals(1, h.graph.ai.requests.size)
            assertEquals((1..9).toList(), h.asked(0))
            assertTrue(h.keys.auto)
            assertEquals(KeySentenceSettings(auto = true), h.graph.settings.state.value.keySentences)
            assertEquals(9, h.keys.picks.size)
            assertEquals(KeyPhase.DONE, h.keys.phase)
            assertFalse(h.keys.stopped)

            // Then the next page, so that it is ready when the reader gets there.
            h.run(1_300)
            assertEquals(2, h.graph.ai.requests.size)
            assertEquals((11..19).toList(), h.asked(1))
            assertTrue(h.graph.ai.requests[1].prompt.startsWith("<page>\n## Chapitre 2\n"))
            assertEquals(18, h.keys.picks.size)
            assertEquals(listOf(1), h.keys.picks[19])

            // Nothing more is asked while the page stays where it is.
            h.run(60_000)
            assertEquals(2, h.graph.ai.requests.size)

            // Turned off: the page can move, nothing leaves.
            h.vm.setKeyAuto(false)
            h.vm.onViewport(30, 34)
            h.run(10_000)
            assertEquals(2, h.graph.ai.requests.size)
            assertEquals(KeySentenceSettings(auto = false), h.graph.settings.state.value.keySentences)
        }

    @Test
    fun aReaderGoingForwardFindsTheNextPageReadyAndIsAskedForAgainOnlyWhenTheyReachItAndOnceThePageHasSettled() =
        vmTest {
            val h = Harness(this)
            h.graph.ai.reply = seconds
            h.vm.setKeyAuto(true)
            h.run()
            h.run(1_300)
            assertEquals(2, h.graph.ai.requests.size)

            // Further down the first page: the second is ready, nothing leaves.
            h.vm.onViewport(3, 7)
            h.run(10_000)
            assertEquals(2, h.graph.ai.requests.size)

            // The top of the second page comes on screen: the third is asked for. The request waits for the page to stop moving.
            h.vm.onViewport(6, 10)
            h.run(1_000)
            assertEquals(2, h.graph.ai.requests.size)
            h.run(300)
            assertEquals(3, h.graph.ai.requests.size)
            assertEquals((21..29).toList(), h.asked(2))
            h.run(10_000)
            assertEquals(3, h.graph.ai.requests.size)

            // Pages only passed through are not sent: the wait starts again each time the page moves.
            h.vm.onViewport(30, 34)
            h.run(800)
            h.vm.onViewport(50, 54)
            h.run(800)
            assertEquals(3, h.graph.ai.requests.size)
            h.run(600)
            assertEquals(4, h.graph.ai.requests.size)
            assertEquals((51..59).toList(), h.asked(3))
            // It is the last page: there is none to prepare after it.
            h.run(10_000)
            assertEquals(4, h.graph.ai.requests.size)

            // The person who put the first sentences back to compare is not contradicted by an answer that arrives by itself.
            // Two pages on screen that were only passed through: one request for both.
            h.vm.showKeySentences(false)
            h.vm.onViewport(38, 42)
            h.run(1_300)
            assertEquals(5, h.graph.ai.requests.size)
            assertEquals((31..39) + (41..49), h.asked(4))
            assertFalse(h.keys.shown)
            assertTrue(h.keys.drawn.isEmpty())
            assertEquals(listOf(1), h.keys.picks[41])
            h.run(10_000)
            assertEquals(5, h.graph.ai.requests.size)
        }

    @Test
    fun nothingLeavesByItselfOutsideTheSkimModeOrWithoutAKey() =
        vmTest {
            val plain = Harness(this, skim = false)
            plain.graph.ai.reply = seconds
            plain.vm.setKeyAuto(true)
            plain.run(10_000)
            assertTrue(plain.graph.ai.requests.isEmpty())
            // Turning the skim mode on is what starts it.
            plain.vm.toggleSkim()
            plain.run(1_300)
            assertEquals(1, plain.graph.ai.requests.size)

            val keyless = Harness(this, cloud = false)
            keyless.vm.setKeyAuto(true)
            keyless.run(10_000)
            assertTrue(keyless.graph.ai.requests.isEmpty())
            assertEquals(false, keyless.keys.ready)
            assertEquals(KeyPhase.IDLE, keyless.keys.phase)
            // The key and the agreement given meanwhile (in the settings): the next page is asked about, without going through the sheet.
            keyless.graph.ai.set(AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true))
            keyless.graph.ai.reply = seconds
            keyless.vm.onViewport(1, 5)
            keyless.run(1_300)
            assertEquals(1, keyless.graph.ai.requests.size)
            assertEquals(true, keyless.keys.ready)
        }

    @Test
    fun whatWasChosenIsKeptWithTheDocumentAndComingBackCostsNothing() =
        vmTest {
            val first = Harness(this)
            first.graph.ai.reply = seconds
            first.vm.setKeyAuto(true)
            first.vm.setKeyModel(CloudModel.SMALL)
            first.run()
            first.run(1_300)
            // The page on screen and the one after it.
            assertEquals(2, first.graph.ai.requests.size)
            val kept = first.stored()
            assertEquals(((1..9) + (11..19)).toSet(), kept.picks.keys)
            assertEquals(listOf(1), kept.picks.getValue(1).sentences)
            assertEquals(2 * cost, kept.spentUsd, 1e-12)
            assertEquals(2, kept.requests)

            // The same document opened again, later: the choices, what they cost and the person's settings are there before any request.
            val again = Harness(this, graph = first.graph)
            assertEquals(first.keys.picks, again.keys.picks)
            assertEquals(first.keys.asked, again.keys.asked)
            assertEquals(2 * cost, again.keys.spentUsd, 1e-12)
            assertEquals(2, again.keys.requests)
            assertTrue(again.keys.auto)
            assertEquals(CloudModel.SMALL, again.keys.model)
            assertEquals(again.keys.picks, again.keys.drawn)
            again.run(60_000)
            assertEquals("the pages already paid for are not asked about again", 2, again.graph.ai.requests.size)
            again.vm.openKeySentences()
            again.run()
            assertEquals(0, again.keys.offerBlocks)

            // A paragraph whose text is no longer the one that was sent is not believed, and is asked about again.
            again.graph.keySentences.update(DOC) { it.copy(picks = it.picks + (1 to it.picks.getValue(1).copy(text = keyTextMark("un autre texte")))) }
            val changed = Harness(this, graph = first.graph)
            assertFalse(1 in changed.keys.picks)
            assertFalse(1 in changed.keys.asked)
            assertTrue(2 in changed.keys.picks)
        }

    @Test
    fun theAutomaticModePausesAtEachDollarAndCarriesOnWhenThePersonSaysSo() =
        vmTest {
            val h = Harness(this)
            h.graph.ai.reply = seconds
            // Sixty cents a request, to get there quickly.
            h.graph.ai.usage = LlmUsage(inputTokens = 100_000, outputTokens = 10_000)
            h.vm.setKeyAuto(true)
            h.run()
            assertEquals(0.6, h.keys.spentUsd, 1e-9)
            assertFalse(h.keys.paused)

            // The next page, asked for ahead, passes the dollar.
            h.run(1_300)
            assertEquals(2, h.graph.ai.requests.size)
            assertEquals(1.2, h.keys.spentUsd, 1e-9)
            assertTrue(h.keys.paused)
            assertTrue(h.keys.stopped)

            // Paused: the reading goes on, nothing leaves by itself.
            h.vm.onViewport(25, 29)
            h.run(60_000)
            assertEquals(2, h.graph.ai.requests.size)
            // The button still asks, for the page on screen: the person is the one asking. The pause stays.
            h.vm.askKeySentences()
            h.run()
            assertEquals(3, h.graph.ai.requests.size)
            assertEquals((21..29).toList(), h.asked(2))
            assertEquals(1.8, h.keys.spentUsd, 1e-9)
            assertTrue(h.keys.paused)
            // It is still paused when the document is opened again.
            assertTrue(Harness(this, graph = h.graph).keys.paused)
            assertEquals(3, h.graph.ai.requests.size)

            // « Continuer » accepts what was spent, and the reader asks at once for the page after the one being read.
            h.vm.resumeKeySentences()
            h.run()
            assertEquals(4, h.graph.ai.requests.size)
            assertEquals((31..39).toList(), h.asked(3))
            assertEquals(1.8, h.stored().acceptedUsd, 1e-9)
            // 2,40 $ now: the next dollar has been passed, and it pauses again.
            assertEquals(2.4, h.keys.spentUsd, 1e-9)
            assertTrue(h.keys.paused)
        }

    @Test
    fun aFailureStopsTheAutomaticModeUntilThePersonSaysToCarryOn() =
        vmTest {
            val h = Harness(this)
            h.graph.ai.reply = seconds
            h.graph.ai.failure = LlmException(LlmFailure.OTHER, "La réponse a été coupée.", detail = LlmDetail.TRUNCATED, usage = LlmUsage(1_000, 100))
            h.vm.setKeyAuto(true)
            h.run()
            assertEquals(1, h.graph.ai.requests.size)
            assertEquals(KeyPhase.FAILED, h.keys.phase)
            assertTrue(h.keys.held)
            assertTrue(h.keys.stopped)
            // Billed, counted, and kept with the document: the nine paragraphs of the page are not to be asked about again.
            assertEquals((1_000 * 4.0 + 100 * 20.0) / 1_000_000, h.stored().spentUsd, 1e-12)
            assertEquals(1, h.stored().requests)
            assertEquals(9, h.stored().picks.size)
            assertTrue(h.stored().picks.values.all { it.sentences.isEmpty() })
            assertTrue(h.keys.picks.isEmpty())

            // A request that fails is not sent again and again, wherever the reader goes.
            h.vm.onViewport(10, 14)
            h.run(60_000)
            h.vm.onViewport(20, 24)
            h.run(600_000)
            assertEquals(1, h.graph.ai.requests.size)

            h.graph.ai.failure = null
            h.vm.resumeKeySentences()
            h.run()
            assertEquals(2, h.graph.ai.requests.size)
            assertEquals(KeyPhase.DONE, h.keys.phase)
            assertFalse(h.keys.held)
            assertTrue(h.keys.picks.isNotEmpty())
        }

    @Test
    fun erasingForgetsTheChoicesAndKeepsWhatTheyCost() =
        vmTest {
            val h = Harness(this)
            h.vm.openKeySentences()
            h.run()
            h.ask("1: 2\n2: 3")
            assertEquals(2, h.keys.picks.size)
            assertEquals(0, h.keys.offerBlocks)

            h.vm.clearKeySentences()
            h.run()
            assertTrue(h.keys.picks.isEmpty())
            assertTrue(h.keys.asked.isEmpty())
            assertNull(h.keys.last)
            assertEquals(cost, h.keys.spentUsd, 1e-12)
            assertEquals(1, h.keys.requests)
            assertTrue(h.stored().picks.isEmpty())
            assertEquals(cost, h.stored().spentUsd, 1e-12)
            // The page can be asked about again, by the other model for instance; it is paid for again.
            assertEquals(9, h.keys.offerBlocks)
            assertEquals(1, h.graph.ai.requests.size)
            h.vm.setKeyModel(CloudModel.SMALL)
            h.ask("1: 3")
            assertEquals(CloudModel.SMALL, h.graph.ai.requests.last().cloudModel)
            assertEquals(mapOf(1 to listOf(2)), h.keys.picks)
            assertEquals(2, h.keys.requests)
        }

    // ---- the controller alone, where the time and the model are the test's ------------------------------------------------------

    /** A model that answers when the test lets it. */
    private class Gated(private val answer: String) : LlmClient {
        val gate = CompletableDeferred<Unit>()
        var calls = 0

        override suspend fun ready(): AiEngineKind? = AiEngineKind.CLOUD

        override suspend fun complete(request: LlmRequest): LlmReply {
            calls++
            gate.await()
            return LlmReply(answer, AiEngineKind.CLOUD, "claude-opus-5-5", usage = LlmUsage(inputTokens = 1_000, outputTokens = 400))
        }
    }

    private inner class Alone(testScope: TestScope, llm: LlmClient?, val graph: FakeGraph = FakeGraph()) {
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
        val lasting = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
        private val content = manual()
        var state = ReaderState(content = content, skeleton = graph.coach.skeleton(content), skim = true)
        var now = 0L
        var viewport = 0..4
        val controller =
            KeySentenceController(
                documentId = DOC, llm = llm ?: graph.ai, store = graph.keySentences, settings = graph.settings, scope = scope, lasting = lasting,
                state = { state }, update = { change -> state = change(state) }, viewport = { viewport }, compute = dispatcher,
                clock = { now }, settleMillis = 100, retryMillis = 60_000,
            )

        init {
            graph.ai.set(AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true))
        }

        fun run(millis: Long = 0) {
            scheduler.advanceTimeBy(millis)
            scheduler.runCurrent()
        }
    }

    @Test
    fun aLostNetworkIsTriedAgainByItselfAfterAMomentAtTheNextPage() =
        vmTest {
            val a = Alone(this, llm = null)
            a.graph.ai.reply = seconds
            a.graph.ai.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            a.controller.setAuto(true)
            a.run()
            assertEquals(1, a.graph.ai.requests.size)
            assertTrue(a.state.keys.held)
            assertEquals(0, a.state.keys.requests)

            // Too soon: the page moves, nothing leaves.
            a.now = 30_000
            a.viewport = 1..5
            a.controller.follow()
            a.run(1_000)
            assertEquals(1, a.graph.ai.requests.size)

            // A minute later the network is back: the next page asks, and the automatic mode is itself again.
            a.now = 61_000
            a.graph.ai.failure = null
            a.viewport = 2..6
            a.controller.follow()
            a.run(150)
            assertEquals(2, a.graph.ai.requests.size)
            assertFalse(a.state.keys.held)
            assertTrue(a.state.keys.picks.isNotEmpty())
        }

    @Test
    fun anAnswerOnItsWayWhenTheScreenIsLeftIsStillKeptAndCounted() =
        vmTest {
            val model = Gated("1: 2\n2: 3")
            val a = Alone(this, llm = model)
            a.controller.ask()
            a.run()
            assertEquals(1, model.calls)
            assertEquals(KeyPhase.ASKING, a.state.keys.phase)

            // The reader is closed while the model is answering.
            a.scope.cancel()
            a.run()
            model.gate.complete(Unit)
            a.run()

            val kept = kotlinx.coroutines.runBlocking { a.graph.keySentences.read(DOC) }
            assertEquals((1..9).toSet(), kept.picks.keys)
            assertEquals(listOf(1), kept.picks.getValue(1).sentences)
            assertEquals(listOf(2), kept.picks.getValue(2).sentences)
            assertTrue(kept.picks.getValue(3).sentences.isEmpty())
            assertEquals(cost, kept.spentUsd, 1e-12)
            assertEquals(1, kept.requests)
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

        /** Six pages of ten blocks, a heading at the top of each. */
        fun manual() = syntheticContent(60, sectionEvery = 10, pageEvery = 10)

        /** A paragraph the message asks about: its number, then its first sentence, numbered. */
        val ASKED = Regex("""\[\d+]\n\(1\) Première phrase du bloc (\d+)\.""")
    }
}
