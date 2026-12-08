package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {
    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    /**
     * Runs a test on the virtual clock. The reader's session clock is a loop that never ends, so every scope is cancelled before the
     * test body returns: otherwise `runTest` would wait for the loop for ever.
     */
    private fun vmTest(body: suspend TestScope.() -> Unit): TestResult =
        runTest {
            try {
                body()
            } finally {
                scopes.forEach { it.cancel() }
                scopes.clear()
            }
        }

    /** A view model on the test clock, so that every delay of the reader can be stepped through. */
    private inner class Harness(
        testScope: TestScope,
        val graph: FakeGraph = FakeGraph(),
        documentId: String = Samples.ARTICLE_ID,
        sessionId: Long? = null,
        startBlock: Int? = null,
    ) {
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val vm: ReaderViewModel

        init {
            val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
            vm =
                ReaderViewModel(
                    documentId, sessionId, startBlock,
                    graph.documents, graph.coach, graph.sessions, graph.questions, graph.audio, graph.voices, graph.pronunciation, graph.settings,
                    scopeOverride = scope, compute = dispatcher,
                )
            run()
        }

        val state: ReaderState get() = vm.state.value

        /** Lets [millis] of virtual time pass and runs everything that was waiting for it. */
        fun run(millis: Long = 0) {
            scheduler.advanceTimeBy(millis)
            scheduler.runCurrent()
        }

        fun readyVoice() {
            kotlinx.coroutines.runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        }
    }

    // ---- opening -----------------------------------------------------------------------------------------------------------

    @Test
    fun opensOnTheSavedPosition() =
        vmTest {
            val graph = FakeGraph()
            graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(lastBlock = 7) else it }
            val h = Harness(this, graph)
            assertEquals(ReaderPhase.READY, h.state.phase)
            assertEquals(7, h.state.initialBlock)
            assertEquals(Samples.articleContent().blocks.size, h.state.content?.blocks?.size)
        }

    @Test
    fun aStartBlockWinsOverTheSavedPositionAndIsKeptInRange() =
        vmTest {
            val graph = FakeGraph()
            graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(lastBlock = 7) else it }
            assertEquals(11, Harness(this, graph, startBlock = 11).state.initialBlock)
            assertEquals(Samples.articleContent().blocks.lastIndex, Harness(this, graph, startBlock = 5000).state.initialBlock)
        }

    @Test
    fun aDocumentThatIsGoneIsReportedAsUnavailable() =
        vmTest {
            val h = Harness(this, documentId = "absent")
            assertEquals(ReaderPhase.UNAVAILABLE, h.state.phase)
        }

    @Test
    fun plainReadingStartsWithoutSkimAndWithoutBudget() =
        vmTest {
            val h = Harness(this)
            assertFalse(h.state.skim)
            assertNull(h.state.skeleton)
            assertNull(h.state.budget)
            assertFalse(h.state.skimWarning)
            assertEquals(0, h.state.sessionPartSize())
        }

    // ---- skim --------------------------------------------------------------------------------------------------------------

    @Test
    fun aSkimPlanStartsInSkimModeWithSkeletonBudgetAndTheWarning() =
        vmTest {
            val graph = FakeGraph()
            val session = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM), minutes = 15)
            val h = Harness(this, graph, sessionId = session)
            assertTrue(h.state.skim)
            assertNotNull(h.state.skeleton)
            assertEquals(900, h.state.budget?.totalSeconds)
            assertTrue(h.state.skimWarning)
            assertEquals("pour les idées principales", h.state.skimEvidence?.scope)
        }

    @Test
    fun skimThenTargetedAlsoStartsInSkimMode() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM_THEN_TARGETED)))
            assertTrue(h.state.skim)
        }

    @Test
    fun theSkimButtonSwitchesTheModeAtAnyTimeAndTheWarningComesOnce() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(ReadingPlan(), minutes = 30))
            assertFalse(h.state.skim)
            h.vm.toggleSkim()
            h.run()
            assertTrue(h.state.skim)
            assertNotNull(h.state.skeleton)
            assertEquals(1800, h.state.budget?.totalSeconds)
            assertTrue(h.state.skimWarning)
            h.vm.setSkimWarning(false)
            h.vm.toggleSkim()
            h.run()
            assertFalse(h.state.skim)
            h.vm.toggleSkim()
            h.run()
            assertTrue(h.state.skim)
            assertFalse("the warning is shown once", h.state.skimWarning)
            h.vm.setSkimWarning(true)
            assertTrue(h.state.skimWarning)
        }

    @Test
    fun withoutASessionThereIsNoBudget() =
        vmTest {
            val h = Harness(this)
            h.vm.toggleSkim()
            h.run()
            assertTrue(h.state.skim)
            assertNull(h.state.budget)
        }

    @Test
    fun touchingAParagraphOpensItAndTouchingAgainDimsItAgain() =
        vmTest {
            val h = Harness(this)
            h.vm.toggleReveal(4)
            assertEquals(setOf(4), h.state.revealed)
            h.vm.toggleReveal(5)
            assertEquals(setOf(4, 5), h.state.revealed)
            h.vm.toggleReveal(4)
            assertEquals(setOf(5), h.state.revealed)
        }

    @Test
    fun theTimerCanBeHidden() =
        vmTest {
            val h = Harness(this)
            assertFalse(h.state.timerHidden)
            h.vm.toggleTimer()
            assertTrue(h.state.timerHidden)
        }

    @Test
    fun skimTimerRunsOnlyWhileTheScreenIsInFrontAndSkimIsOn() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(ReadingPlan(reading = ReadingMode.SKIM)))
            h.run(5_000)
            assertEquals(0, h.vm.skimElapsed.value)
            h.vm.setInFront(true)
            h.run(10_000)
            assertEquals(10, h.vm.skimElapsed.value)
            h.vm.setInFront(false)
            h.run(10_000)
            assertEquals(10, h.vm.skimElapsed.value)
        }

    // ---- blocks seen, position, finishing ----------------------------------------------------------------------------------

    @Test
    fun blocksSeenAreReportedInOneBatchAndTheCoverageFollows() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            assertEquals(0f, h.state.coverage.overall, 0f)
            h.vm.onBlockDwell(2)
            h.vm.onBlockDwell(3)
            h.vm.onBlockDwell(3)
            h.vm.onBlockDwell(4)
            h.run(300)
            assertEquals(3, h.state.coverage.seenBlocks)
            assertTrue("nothing is written on every block", graph.documents.seen[Samples.ARTICLE_ID].orEmpty().isEmpty())
            h.run(1_600)
            assertEquals(setOf(2, 3, 4), graph.documents.seen[Samples.ARTICLE_ID])
        }

    @Test
    fun theCoverageStartsFromWhatWasSeenBefore() =
        vmTest {
            val graph = FakeGraph()
            graph.documents.seen[Samples.ARTICLE_ID] = hashSetOf(0, 1, 2, 3)
            val h = Harness(this, graph)
            assertEquals(4, h.state.coverage.seenBlocks)
            h.vm.onBlockDwell(3)
            h.run(3_000)
            assertEquals("a block seen before is not reported again", setOf(0, 1, 2, 3), graph.documents.seen[Samples.ARTICLE_ID])
        }

    @Test
    fun thePositionIsSavedOnceTheListStopsMovingAndNotOnEveryFrame() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            for (first in 1..8) {
                h.vm.onViewport(first, first + 3)
                h.run(200)
            }
            assertEquals("still scrolling", 0, graph.documents.get(Samples.ARTICLE_ID)?.lastBlock)
            h.run(1_600)
            assertEquals(8, graph.documents.get(Samples.ARTICLE_ID)?.lastBlock)
        }

    @Test
    fun leavingTheScreenSavesPositionBlocksSeenAndSeconds() =
        vmTest {
            val graph = FakeGraph()
            val session = graph.startSession(ReadingPlan())
            val h = Harness(this, graph, sessionId = session)
            h.vm.setInFront(true)
            h.run(7_000)
            h.vm.onViewport(6, 9)
            h.vm.onBlockDwell(6)
            h.vm.leave()
            h.run()
            assertEquals(6, graph.documents.get(Samples.ARTICLE_ID)?.lastBlock)
            assertEquals(setOf(6), graph.documents.seen[Samples.ARTICLE_ID])
            assertEquals(7, graph.sessions.get(session)?.activeSeconds)
        }

    @Test
    fun leavingBeforeTheTextIsLoadedDoesNotOverwriteThePositionWithTheStart() =
        vmTest {
            val graph = FakeGraph()
            graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(lastBlock = 9) else it }
            val h = Harness(this, graph, documentId = "absent")
            h.vm.leave()
            h.run()
            assertEquals(9, graph.documents.get(Samples.ARTICLE_ID)?.lastBlock)
        }

    @Test
    fun finishingTheDocumentMarksItFinishedThenCallsBack() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            var called = false
            h.vm.finishDocument { called = true }
            h.run()
            assertTrue(called)
            assertNotNull(graph.documents.get(Samples.ARTICLE_ID)?.finishedAt)
        }

    @Test
    fun finishingWithoutAPartIsFinishingTheDocument() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            var called = false
            h.vm.finish { called = true }
            h.run()
            assertTrue(called)
            assertNotNull(graph.documents.get(Samples.ARTICLE_ID)?.finishedAt)
        }

    // ---- session clock -----------------------------------------------------------------------------------------------------

    @Test
    fun secondsAreAddedToTheSessionEveryFifteenWhileTheScreenIsInFront() =
        vmTest {
            val graph = FakeGraph()
            val session = graph.startSession(ReadingPlan())
            val h = Harness(this, graph, sessionId = session)
            h.run(20_000)
            assertEquals("not in front: nothing counted", 0, graph.sessions.get(session)?.activeSeconds)
            h.vm.setInFront(true)
            h.run(14_000)
            assertEquals(0, graph.sessions.get(session)?.activeSeconds)
            h.run(1_000)
            assertEquals(15, graph.sessions.get(session)?.activeSeconds)
            h.run(15_000)
            assertEquals(30, graph.sessions.get(session)?.activeSeconds)
        }

    @Test
    fun secondsAreAlsoCountedWhileTheVoiceReadsThisDocumentWithTheScreenOff() =
        vmTest {
            val graph = FakeGraph()
            val session = graph.startSession(ReadingPlan())
            val h = Harness(this, graph, sessionId = session)
            h.vm.setInFront(false)
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 2, sentence = 0))
            h.run()
            h.vm.setInFront(true)
            h.vm.setInFront(false)
            h.run(15_000)
            assertEquals(15, graph.sessions.get(session)?.activeSeconds)
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.NOVEL_ID, block = 2, sentence = 0))
            h.run(15_000)
            assertEquals("a voice reading another document does not count", 15, graph.sessions.get(session)?.activeSeconds)
        }

    @Test
    fun withoutASessionNothingIsWritten() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.vm.setInFront(true)
            h.run(40_000)
            assertTrue(graph.sessions.all.value.isEmpty())
        }

    // ---- the voice ---------------------------------------------------------------------------------------------------------

    @Test
    fun withoutAReadyVoiceTheAudioButtonExplainsAndNeverStartsTheVoice() =
        vmTest {
            val graph = FakeGraph()
            graph.voices.set(emptyList())
            val h = Harness(this, graph)
            h.vm.onAudioClicked()
            h.run()
            assertEquals(AudioAvailability.NEEDS_DOWNLOAD, (h.state.sheet as ReaderSheet.NoVoice).availability)
            assertNull(graph.audio.request)
            assertFalse(h.state.audioActive)
        }

    @Test
    fun voicesThatWaitToBeAcceptedGetTheirOwnExplanation() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            // The phone's voice is there but nobody has listened to it and accepted it yet: that is what FakeGraph starts with.
            h.vm.onAudioClicked()
            h.run()
            assertEquals(AudioAvailability.NEEDS_VALIDATION, (h.state.sheet as ReaderSheet.NoVoice).availability)
            assertNull(graph.audio.request)
        }

    @Test
    fun withAReadyVoiceTheVoiceStartsWithTheListOfTheDocument() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.readyVoice()
            h.vm.onAudioClicked()
            h.run()
            val request = graph.audio.request
            assertNotNull(request)
            assertEquals(Samples.ARTICLE_ID, request?.documentId)
            assertEquals(Samples.article().title, request?.title)
            assertEquals("fr", request?.language)
            assertEquals(0, request?.startIndex)
            assertFalse(request?.skim == true)
            val expected = graph.coach.speech(Samples.articleContent(), "fr", false, emptyList(), 0)
            assertEquals(expected, request?.items)
            assertNull(h.state.sheet)
            assertTrue(h.state.audioActive)
        }

    @Test
    fun theVoiceStartsFromTheFirstBlockOnScreen() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.readyVoice()
            h.vm.onViewport(10, 13)
            h.vm.onAudioClicked()
            h.run()
            val items = graph.audio.request?.items.orEmpty()
            assertTrue(items.isNotEmpty())
            assertTrue(items.all { it.block >= 10 })
            assertEquals(10, items.first().block)
        }

    @Test
    fun pronunciationsAreHandedToTheCoach() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.readyVoice()
            var seen: List<io.github.benidrissa.lectio.model.PronunciationEntry>? = null
            val recording = object : io.github.benidrissa.lectio.model.Coach by graph.coach {
                override fun speech(
                    content: io.github.benidrissa.lectio.model.DocumentContent,
                    language: String,
                    skimOnly: Boolean,
                    dictionary: List<io.github.benidrissa.lectio.model.PronunciationEntry>,
                    fromBlock: Int,
                ): List<io.github.benidrissa.lectio.model.SpeechItem> {
                    seen = dictionary
                    return graph.coach.speech(content, language, skimOnly, dictionary, fromBlock)
                }
            }
            graph.pronunciation.save(io.github.benidrissa.lectio.model.PronunciationEntry(written = "RSVP", spoken = "erre esse vé pé"))
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes.add(it) }
            val vm = ReaderViewModel(
                Samples.ARTICLE_ID, null, null, graph.documents, recording, graph.sessions, graph.questions, graph.audio, graph.voices,
                graph.pronunciation, graph.settings, scopeOverride = scope, compute = StandardTestDispatcher(testScheduler),
            )
            testScheduler.runCurrent()
            vm.onAudioClicked()
            testScheduler.runCurrent()
            assertEquals(listOf("RSVP"), seen?.map { it.written })
        }

    @Test
    fun theSpokenSentenceIsFollowedFromTheAudioState() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            assertNull(h.state.spoken)
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 1))
            h.run()
            assertEquals(Spoken(4, 1), h.state.spoken)
            assertTrue(h.state.audioActive)
            graph.audio.set(AudioState(status = AudioStatus.PAUSED, documentId = Samples.ARTICLE_ID, block = 5, sentence = null))
            h.run()
            assertEquals("a pause keeps the highlight; a block read whole is sentence -1", Spoken(5, -1), h.state.spoken)
            graph.audio.stop()
            h.run()
            assertNull(h.state.spoken)
            assertFalse(h.state.audioActive)
        }

    @Test
    fun aVoiceReadingAnotherDocumentHighlightsNothingHere() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.NOVEL_ID, block = 1, sentence = 0))
            h.run()
            assertNull(h.state.spoken)
            assertFalse(h.state.audioActive)
        }

    @Test
    fun theListStopsFollowingWhenTheReaderScrollsAndFollowsAgainOnRequest() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 0))
            h.run()
            assertTrue(h.state.followVoice)
            h.vm.onUserScrolled()
            assertFalse(h.state.followVoice)
            val token = h.state.followToken
            h.vm.followVoiceAgain()
            assertTrue(h.state.followVoice)
            assertTrue(h.state.followToken > token)
        }

    @Test
    fun touchingASentenceMakesTheVoiceJumpThereAndFollowsAgain() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.readyVoice()
            h.vm.onAudioClicked()
            h.run()
            h.vm.onUserScrolled()
            h.vm.onSentenceTap(block = 11, sentence = 1)
            h.run()
            assertEquals(11, graph.audio.state.value.block)
            assertEquals(1, graph.audio.state.value.sentence)
            assertTrue(h.state.followVoice)
        }

    @Test
    fun switchingSkimWhileTheVoiceReadsRestartsItWithTheMatchingListAtTheCurrentPlace() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.readyVoice()
            h.vm.onAudioClicked()
            h.run()
            assertFalse(graph.audio.request?.skim == true)
            graph.audio.seekToBlock(11, 0)
            h.run()
            h.vm.toggleSkim()
            h.run()
            val request = graph.audio.request
            assertTrue(request?.skim == true)
            assertTrue(request?.items.orEmpty().all { it.block >= 11 })
            assertEquals(graph.coach.speech(Samples.articleContent(), "fr", true, emptyList(), 11), request?.items)
        }

    @Test
    fun switchingSkimWithoutTheVoiceStartsNothing() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.readyVoice()
            h.vm.toggleSkim()
            h.run()
            assertNull(graph.audio.request)
        }

    @Test
    fun aListenPlanProposesTheVoiceAndStartsItWhenOneIsReady() =
        vmTest {
            val withVoice = FakeGraph()
            val session = withVoice.startSession(ReadingPlan(listen = true))
            kotlinx.coroutines.runBlocking { withVoice.voices.select("system:fr-fr-x-vlf-local") }
            Harness(this, withVoice, sessionId = session)
            assertNotNull(withVoice.audio.request)

            val without = FakeGraph()
            without.voices.set(emptyList())
            val h = Harness(this, without, sessionId = without.startSession(ReadingPlan(listen = true)))
            assertNull(without.audio.request)
            assertEquals(AudioAvailability.NEEDS_DOWNLOAD, (h.state.sheet as ReaderSheet.NoVoice).availability)
        }

    @Test
    fun aListenPlanDoesNotRestartAVoiceAlreadyReadingThisDocument() =
        vmTest {
            val graph = FakeGraph()
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 0))
            val h = Harness(this, graph, sessionId = graph.startSession(ReadingPlan(listen = true)))
            assertNull(graph.audio.request)
            assertNull(h.state.sheet)
        }

    @Test
    fun theAudioButtonOpensThePlayerWhileTheVoiceIsOn() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.ARTICLE_ID, block = 4, sentence = 0))
            h.run()
            h.vm.onAudioClicked()
            h.run()
            assertTrue(h.state.showPlayer)
            assertNull(h.state.sheet)
            h.vm.showPlayer(false)
            assertFalse(h.state.showPlayer)
        }

    @Test
    fun aVoiceThatCannotStartIsSaidWithoutBlame() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.VOICE_FAILED))
            h.run()
            assertEquals(ReaderNotice.AUDIO_FAILED, h.state.notice)
            graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.NO_VOICE))
            h.run()
            assertEquals(AudioAvailability.NEEDS_VALIDATION, (h.state.sheet as ReaderSheet.NoVoice).availability)
        }

    @Test
    fun aDocumentWithNothingToSpeakFromHereSaysSo() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.readyVoice()
            h.vm.onViewport(Samples.articleContent().blocks.lastIndex, Samples.articleContent().blocks.lastIndex)
            h.vm.onAudioClicked()
            h.run()
            // The last block is a reference, which the voice does not read.
            assertEquals(ReaderNotice.NOTHING_TO_READ, h.state.notice)
            assertNull(graph.audio.request)
        }

    // ---- marks of the questions --------------------------------------------------------------------------------------------

    @Test
    fun passagesOfUnflaggedQuestionsAreMarkedAndNeverCarryTheAnswer() =
        vmTest {
            val graph = FakeGraph()
            val questions = Samples.questions()
            graph.questions.all.value = questions
            val h = Harness(this, graph)
            h.run()
            val marks = h.state.marks.values.flatten()
            assertEquals(3, marks.size)
            for (question in questions) {
                val mark = marks.single { it.questionId == question.id }
                assertEquals(question.passage.block, mark.block)
                assertEquals(question.passage.start, mark.range.start)
                assertEquals(question.passage.end, mark.range.end)
                assertEquals(question.text, mark.question)
            }
            assertTrue(marks.none { it.question == questions.first().answer })
        }

    @Test
    fun aFlaggedQuestionLeavesNoMark() =
        vmTest {
            val graph = FakeGraph()
            graph.questions.all.value = Samples.questions().map { if (it.id == 2L) it.copy(flagged = true) else it }
            val h = Harness(this, graph)
            h.run()
            assertEquals(setOf(1L, 3L), h.state.marks.values.flatten().map { it.questionId }.toSet())
            graph.questions.flag(1)
            h.run()
            assertEquals(setOf(3L), h.state.marks.values.flatten().map { it.questionId }.toSet())
        }

    @Test
    fun aPassageOutsideTheTextIsIgnoredAndOneBeyondTheEndIsClamped() =
        vmTest {
            val graph = FakeGraph()
            val base = Samples.questions().first()
            val blockLength = Samples.articleContent().blocks[base.passage.block].text.length
            graph.questions.all.value =
                listOf(
                    base.copy(id = 10, passage = base.passage.copy(block = 999)),
                    base.copy(id = 11, passage = base.passage.copy(start = 5, end = blockLength + 100)),
                    base.copy(id = 12, passage = base.passage.copy(start = 7, end = 7)),
                )
            val h = Harness(this, graph)
            h.run()
            val marks = h.state.marks.values.flatten()
            assertEquals(listOf(11L), marks.map { it.questionId })
            assertEquals(blockLength, marks.single().range.end)
        }

    @Test
    fun theHintOfAMarkedPassageAppearsOnlyTheFirstTimeOneComesOnScreen() =
        vmTest {
            val graph = FakeGraph()
            graph.questions.all.value = Samples.questions()
            val h = Harness(this, graph)
            h.run()
            val marked = h.state.marks.keys.sorted()
            h.vm.onBlockDwell(0)
            assertNull(h.state.notice)
            h.vm.onBlockDwell(marked.first())
            assertEquals(ReaderNotice.MARK_HINT, h.state.notice)
            val token = h.state.noticeToken
            h.vm.clearNotice(token)
            assertNull(h.state.notice)
            h.vm.onBlockDwell(marked.last())
            assertNull("once is enough", h.state.notice)
        }

    @Test
    fun aStaleNoticeClearDoesNotRemoveANewerNotice() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            graph.audio.set(AudioState(status = AudioStatus.ERROR, documentId = Samples.ARTICLE_ID, error = AudioError.VOICE_FAILED))
            h.run()
            val first = h.state.noticeToken
            h.vm.clearNotice(first - 1)
            assertEquals(ReaderNotice.AUDIO_FAILED, h.state.notice)
        }

    @Test
    fun touchingAMarkShowsItsQuestions() =
        vmTest {
            val graph = FakeGraph()
            graph.questions.all.value = Samples.questions()
            val h = Harness(this, graph)
            h.run()
            val marks = h.state.marks.values.first()
            h.vm.showMarks(marks)
            assertEquals(ReaderSheet.Questions(marks), h.state.sheet)
            h.vm.closeSheet()
            assertNull(h.state.sheet)
        }

    // ---- a session on a part -----------------------------------------------------------------------------------------------

    private val partPlan = ReadingPlan(reading = ReadingMode.SKIM, firstBlock = 3, lastBlock = 9)

    @Test
    fun aSessionOnAPartOpensAtTheStartOfThePartUnlessThePositionSavedIsInsideIt() =
        vmTest {
            val graph = FakeGraph()
            val session = graph.startSession(partPlan)
            assertEquals(3, Harness(this, graph, sessionId = session).state.initialBlock)

            graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(lastBlock = 6) else it }
            assertEquals(6, Harness(this, graph, sessionId = session).state.initialBlock)

            graph.documents.all.value = graph.documents.all.value.map { if (it.id == Samples.ARTICLE_ID) it.copy(lastBlock = 14) else it }
            assertEquals(3, Harness(this, graph, sessionId = session).state.initialBlock)
            assertEquals(5, Harness(this, graph, sessionId = session, startBlock = 5).state.initialBlock)
        }

    @Test
    fun theCoverageBarOfAPartShowsOnlyTheSectionsOfThePart() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(partPlan))
            val coverage = h.state.coverage
            assertEquals(7, coverage.totalBlocks)
            assertEquals(listOf(0f, 0f, 3f, 4f, 0f, 0f, 0f), coverage.weights)
            h.vm.onBlockDwell(1)
            h.vm.onBlockDwell(4)
            h.run(3_000)
            assertEquals("a block outside the part is not counted in the session", 1, h.state.coverage.seenBlocks)
            assertEquals("but it is reported: the library counts everything seen", setOf(1, 4), graph.documents.seen[Samples.ARTICLE_ID])
        }

    @Test
    fun theTimeBudgetOfAPartGivesNothingToTheSectionsOutsideIt() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(partPlan, minutes = 10))
            val budget = h.state.budget
            assertNotNull(budget)
            assertEquals(600, budget?.totalSeconds)
            assertEquals(0, budget?.secondsBySection?.get(0))
            assertEquals(0, budget?.secondsBySection?.get(4))
            assertTrue((budget?.secondsBySection?.get(2) ?: 0) > 0)
            assertTrue((budget?.secondsBySection?.get(3) ?: 0) > 0)
        }

    @Test
    fun theVoiceReadsThePartAndStopsAtItsEnd() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(partPlan))
            h.readyVoice()
            h.vm.onViewport(3, 5)
            h.vm.onAudioClicked()
            h.run()
            val items = graph.audio.request?.items.orEmpty()
            assertTrue(items.isNotEmpty())
            assertTrue(items.all { it.block in 3..9 })
            assertTrue("the skim list of the part", graph.audio.request?.skim == true)
        }

    @Test
    fun theVoiceNeverStartsBeforeThePart() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(partPlan.copy(reading = ReadingMode.FULL)))
            h.readyVoice()
            h.vm.onViewport(0, 2)
            h.vm.onAudioClicked()
            h.run()
            val items = graph.audio.request?.items.orEmpty()
            assertEquals(3, items.first().block)
            assertTrue(items.all { it.block <= 9 })
        }

    @Test
    fun readingOnBeyondThePartTheVoiceIsNotCut() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(partPlan.copy(reading = ReadingMode.FULL)))
            h.readyVoice()
            h.vm.onViewport(11, 12)
            h.vm.onAudioClicked()
            h.run()
            val items = graph.audio.request?.items.orEmpty()
            assertEquals(11, items.first().block)
            assertTrue(items.any { it.block > 9 })
        }

    @Test
    fun finishingAPartDoesNotFinishTheDocument() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(partPlan))
            var called = 0
            h.vm.finishPart { called++ }
            h.run()
            assertEquals(1, called)
            assertNull(graph.documents.get(Samples.ARTICLE_ID)?.finishedAt)
            h.vm.finish { called++ }
            h.run()
            assertEquals("the menu action is the part's too", 2, called)
            assertNull(graph.documents.get(Samples.ARTICLE_ID)?.finishedAt)
        }

    @Test
    fun readingOnAfterThePartKeepsTheReadingGoingBeyondIt() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph, sessionId = graph.startSession(partPlan))
            assertFalse(h.state.partContinued)
            h.vm.continueBeyondPart()
            assertTrue(h.state.partContinued)
            assertEquals(10, h.state.scrollRequest?.block)
            assertTrue(h.state.scrollRequest?.exact == true)
        }

    @Test
    fun aPartThatMakesNoSenseBecomesTheWholeDocument() =
        vmTest {
            val graph = FakeGraph()
            val backwards = Harness(this, graph, sessionId = graph.startSession(ReadingPlan(firstBlock = 9, lastBlock = 3)))
            assertNull(backwards.state.part)
            val beyond = Harness(this, graph, sessionId = graph.startSession(ReadingPlan(firstBlock = 12, lastBlock = 900)))
            assertEquals(12..Samples.articleContent().blocks.lastIndex, beyond.state.part)
        }

    // ---- search, jumps, display settings -----------------------------------------------------------------------------------

    @Test
    fun searchCountsTheMatchesAndJumpsBetweenThemGoingRound() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.vm.openSearch()
            assertNotNull(h.state.search)
            h.vm.setQuery("survol")
            assertTrue(h.state.search?.searching == true)
            h.run(300)
            val search = h.state.search
            assertNotNull(search)
            assertTrue((search?.matches?.size ?: 0) >= 5)
            assertEquals(0, search?.current)
            val first = search?.matches?.first()
            assertEquals(first?.block, h.state.scrollRequest?.block)
            assertFalse(h.state.scrollRequest?.exact == true)
            h.vm.moveMatch(1)
            assertEquals(1, h.state.search?.current)
            h.vm.moveMatch(-1)
            h.vm.moveMatch(-1)
            assertEquals((search?.matches?.size ?: 0) - 1, h.state.search?.current)
            h.vm.moveMatch(1)
            assertEquals(0, h.state.search?.current)
        }

    @Test
    fun searchStartsFromTheMatchAtOrAfterTheTopOfTheScreen() =
        vmTest {
            val h = Harness(this)
            h.vm.onViewport(12, 14)
            h.vm.openSearch()
            h.vm.setQuery("survol")
            h.run(300)
            val search = h.state.search
            assertTrue((search?.currentMatch?.block ?: -1) >= 12)
        }

    @Test
    fun aShortOrUnmatchedQueryFindsNothingAndTypingFastSearchesOnlyOnce() =
        vmTest {
            val h = Harness(this)
            h.vm.openSearch()
            h.vm.setQuery("s")
            h.run(500)
            assertTrue(h.state.search?.matches.isNullOrEmpty())
            assertFalse(h.state.search?.searching == true)
            h.vm.setQuery("zzzzqq")
            h.run(300)
            assertTrue(h.state.search?.matches.isNullOrEmpty())
            assertEquals(-1, h.state.search?.current)
            h.vm.moveMatch(1)
            assertEquals(-1, h.state.search?.current)
            h.vm.closeSearch()
            assertNull(h.state.search)
        }

    @Test
    fun theTableOfContentsJumpPutsTheSectionAtTheTop() =
        vmTest {
            val h = Harness(this)
            h.vm.openToc()
            assertEquals(ReaderSheet.Toc, h.state.sheet)
            h.vm.jumpTo(10)
            assertNull(h.state.sheet)
            assertEquals(10, h.state.scrollRequest?.block)
            assertTrue(h.state.scrollRequest?.exact == true)
            h.vm.consumeScrollRequest(h.state.scrollRequest?.token ?: -1)
            assertNull(h.state.scrollRequest)
        }

    @Test
    fun displaySettingsApplyAtOnceAndPersist() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.vm.updateReader { it.copy(fontScale = 1.4f, justify = true) }
            assertEquals(1.4f, h.state.settings.reader.fontScale, 0f)
            h.run()
            assertEquals(1.4f, graph.settings.state.value.reader.fontScale, 0f)
            assertTrue(graph.settings.state.value.reader.justify)
            h.vm.updateTheme(ThemeMode.SEPIA)
            h.run()
            assertEquals(ThemeMode.SEPIA, graph.settings.state.value.theme)
            assertEquals(ThemeMode.SEPIA, h.state.settings.theme)
        }

    @Test
    fun aSliderBeingDraggedOnlyPersistsWhenReleased() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.vm.updateReader(persist = false) { it.copy(lineSpacing = 1.8f) }
            h.run()
            assertEquals(1.8f, h.state.settings.reader.lineSpacing, 0f)
            assertEquals(1.5f, graph.settings.state.value.reader.lineSpacing, 0f)
            h.vm.persistSettings()
            h.run()
            assertEquals(1.8f, graph.settings.state.value.reader.lineSpacing, 0f)
        }

    @Test
    fun settingsChangedElsewhereReachTheReader() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            graph.settings.state.value = graph.settings.state.value.copy(theme = ThemeMode.DARK)
            h.run()
            assertEquals(ThemeMode.DARK, h.state.settings.theme)
        }

    @Test
    fun theBarsAndSheetsAreDrivenByTheViewModel() =
        vmTest {
            val h = Harness(this)
            assertTrue(h.state.barsVisible)
            h.vm.setBarsVisible(false)
            assertFalse(h.state.barsVisible)
            h.vm.toggleBars()
            assertTrue(h.state.barsVisible)
            h.vm.openDisplaySheet()
            assertEquals(ReaderSheet.Display, h.state.sheet)
            h.vm.showOriginal(true)
            assertTrue(h.state.showOriginal)
            assertNull(h.state.sheet)
        }

    private fun ReaderState.sessionPartSize(): Int = part?.let { it.last - it.first + 1 } ?: 0

    @Test
    fun aHugeDocumentLoadsWithoutPerBlockWorkAndSearchesOffTheMainThread() =
        vmTest {
            val graph = FakeGraph()
            graph.addDocument("doc-big", syntheticContent(50_000))
            val start = System.nanoTime()
            val h = Harness(this, graph, documentId = "doc-big", startBlock = 40_000)
            val loadMillis = (System.nanoTime() - start) / 1_000_000
            assertEquals(ReaderPhase.READY, h.state.phase)
            assertEquals(40_000, h.state.initialBlock)
            assertEquals(50_000, h.state.coverage.totalBlocks)
            assertEquals(625, h.state.coverage.weights.size)
            // A guard against work that grows with every block (annotated strings, one object per block): it is not a benchmark.
            assertTrue("opening took $loadMillis ms", loadMillis < 20_000)
            h.vm.openSearch()
            h.vm.setQuery("bloc 40001")
            h.run(300)
            val search = h.state.search
            assertTrue((search?.matches?.size ?: 0) >= 3)
            assertTrue(search?.matches?.all { it.block == 40_001 } == true)
            assertEquals(40_001, h.state.scrollRequest?.block)
        }
}
