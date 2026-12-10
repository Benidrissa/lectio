package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentTranslation
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.SpeechAnswer
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationAvailability
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSession
import io.github.benidrissa.lectio.model.TranslationState
import io.github.benidrissa.lectio.model.TranslationView
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.WordMeaning
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the voice says when it reads the translation, against a translator that a test scripts block by block. */
@OptIn(ExperimentalCoroutinesApi::class)
class TranslatedSpeechTest {
    private class StubView : TranslationView {
        val blocks = HashMap<Int, TranslatedBlock>()
        val failures = HashMap<Int, TranslationFailure>()
        override var revision = 0L

        override fun get(block: Int): TranslatedBlock? = blocks[block]

        override fun failure(block: Int): TranslationFailure? = failures[block]
    }

    private class StubSession(val view: StubView) : TranslationSession {
        val calls = ArrayList<String>()
        override val state = MutableStateFlow(TranslationState(view))
        var closed = false

        /** Puts the view and the phase in the state, as a session does after it worked. */
        fun publish(phase: TranslationPhase = TranslationPhase.IDLE, problem: TranslationProblem? = null) {
            view.revision++
            state.value = TranslationState(view, phase, AiEngineKind.CLOUD, problem)
        }

        override fun follow(firstVisible: Int, lastVisible: Int) {
            calls.add("follow $firstVisible $lastVisible")
        }

        override fun translateBlock(block: Int) {
            calls.add("translateBlock $block")
        }

        override fun pause() {
            calls.add("pause")
        }

        override fun resume() {
            calls.add("resume")
        }

        override fun continueOnPhone() {
            calls.add("continueOnPhone")
        }

        override fun retranslate(block: Int) {
            calls.add("retranslate $block")
        }

        override fun close() {
            closed = true
            calls.add("close")
        }
    }

    private class StubTranslator(var cloudReady: Boolean = false) : Translator {
        /** The sessions opened so far, the last one last. */
        val sessions = ArrayList<StubSession>()

        /** The session the next [open] gives, so that a test can script it before the speech asks for it. */
        var next: StubSession? = null

        override suspend fun availability() = TranslationAvailability(AiEngineKind.CLOUD, cloudReady, localReady = false, hint = TranslationHint.NONE)

        override fun document(documentId: String): Flow<DocumentTranslation> = flowOf(DocumentTranslation())

        override suspend fun setDisplay(documentId: String, display: io.github.benidrissa.lectio.model.TranslationDisplay) = Unit

        override suspend fun setSourceLanguage(documentId: String, language: String?) = Unit

        override fun open(documentId: String, direction: TranslationDirection): TranslationSession {
            val session = next ?: StubSession(StubView())
            next = null
            sessions.add(session)
            return session
        }

        override suspend fun lookup(request: LookupRequest): Result<WordMeaning> = Result.failure(IllegalStateException("not used"))

        override suspend fun storedBytes(): Long = 0

        override suspend fun clear(documentId: String?) = Unit
    }

    private val sourceText = "One two. Three four. Five six."
    private val content =
        DocumentContent(
            listOf(
                Block(0, BlockKind.HEADING, "Title", listOf(0), level = 1, section = 0, page = 1),
                Block(1, BlockKind.PARAGRAPH, sourceText, listOf(0, 9, 21), section = 0, page = 1),
                Block(2, BlockKind.PARAGRAPH, "Seven eight.", listOf(0), section = 0, page = 1),
                Block(3, BlockKind.PARAGRAPH, "Nine ten.", listOf(0), section = 0, page = 1),
            ),
            listOf(Section(0, "Title", 1, SectionRole.BODY, 0, 3, 10)),
        )
    private val items =
        listOf(
            SpeechItem(0, 0, "Title", SpeechKind.HEADING),
            SpeechItem(1, 0, "One two."),
            SpeechItem(1, 1, "Three four."),
            SpeechItem(1, 2, "Five six."),
            SpeechItem(2, 0, "Seven eight."),
            SpeechItem(3, 0, "Nine ten."),
        )

    private fun mine(block: Int, text: String, starts: List<Int>, map: List<Int>, origin: TranslatedOrigin = TranslatedOrigin.MODEL) =
        TranslatedBlock(block, text, starts, map, origin)

    private class Rig(val translator: StubTranslator, val speech: TranslatedSpeech)

    private fun TestScope.rig(
        noteSeen: Boolean = true,
        cloudReady: Boolean = false,
        patience: Long = 120_000L,
        items: List<SpeechItem> = this@TranslatedSpeechTest.items,
        picks: SkimPicks? = null,
    ): Rig {
        val graph = FakeGraph()
        if (noteSeen) graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = graph.settings.state.value.hintsSeen + AppSettings.HINT_TRANSLATION_NOTE)
        val translator = StubTranslator(cloudReady)
        val speech =
            TranslatedSpeech(
                "doc", TranslationDirection.EN_TO_FR, content, items, emptyList(), translator, graph.coach, graph.settings,
                StandardTestDispatcher(testScheduler), patience, picks,
            )
        return Rig(translator, speech)
    }

    @Test
    fun aNoticeAndASectionCuePassThroughWithoutASession() =
        runTest {
            val r = rig()
            val notice = SpeechItem(1, -1, "Formule, voir l'écran.", SpeechKind.NOTICE)
            assertEquals(SpeechAnswer.Say("Formule, voir l'écran."), r.speech.textFor(0, notice))
            assertEquals(SpeechAnswer.Say(""), r.speech.textFor(1, SpeechItem(1, -1, "", SpeechKind.SECTION_CUE)))
            assertTrue(r.translator.sessions.isEmpty())
        }

    @Test
    fun aTranslatedSentenceIsSaidWithItsShownText() =
        runTest {
            val r = rig()
            val text = "Un deux. Trois quatre. Cinq six."
            val session = openWith(r, 1, mine(1, text, listOf(0, 9, 23), listOf(0, 1, 2)))
            assertEquals(SpeechAnswer.Say("Trois quatre.", "Trois quatre."), r.speech.textFor(2, items[2]))
            assertEquals(listOf("follow 1 1"), session.calls)
        }

    @Test
    fun aHeadingIsSaidWhole() =
        runTest {
            val r = rig()
            openWith(r, 0, mine(0, "Titre", listOf(0), listOf(0)))
            assertEquals(SpeechAnswer.Say("Titre", "Titre"), r.speech.textFor(0, items[0]))
        }

    @Test
    fun twoSourceSentencesMergedIntoOneAreSaidOnce() =
        runTest {
            val r = rig()
            openWith(r, 1, mine(1, "Un deux et trois quatre. Cinq six.", listOf(0, 25), listOf(0, 0, 1)))
            assertEquals(SpeechAnswer.Say("Un deux et trois quatre.", "Un deux et trois quatre."), r.speech.textFor(1, items[1]))
            assertEquals(SpeechAnswer.Skip, r.speech.textFor(2, items[2]))
            assertEquals(SpeechAnswer.Say("Cinq six.", "Cinq six."), r.speech.textFor(3, items[3]))
        }

    @Test
    fun aBlockTranslatedAsOneSentenceIsSaidOnceWhole() =
        runTest {
            val r = rig()
            // The model could not be matched sentence by sentence: three sentences of the source, one of the translation.
            openWith(r, 1, mine(1, "Un deux, trois quatre, cinq six.", listOf(0), listOf(0, 0, 0)))
            assertEquals(SpeechAnswer.Say("Un deux, trois quatre, cinq six.", "Un deux, trois quatre, cinq six."), r.speech.textFor(1, items[1]))
            assertEquals(SpeechAnswer.Skip, r.speech.textFor(2, items[2]))
            assertEquals(SpeechAnswer.Skip, r.speech.textFor(3, items[3]))
        }

    @Test
    fun theVoiceThatStartsOnTheSecondOfTwoMergedSentencesSaysTheSentence() =
        runTest {
            val r = rig()
            openWith(r, 1, mine(1, "Un deux et trois quatre. Cinq six.", listOf(0, 25), listOf(0, 0, 1)))
            // A touch on that sentence, or a voice taken up there: the item before it was not said.
            assertEquals(SpeechAnswer.Say("Un deux et trois quatre.", "Un deux et trois quatre."), r.speech.textFor(2, items[2]))
            assertEquals(SpeechAnswer.Say("Cinq six.", "Cinq six."), r.speech.textFor(3, items[3]))
        }

    @Test
    fun theSentencesOfASkimAreSaidThoughTheirNeighboursAreNotInTheRequest() =
        runTest {
            // The skim keeps the first and the last sentence of the paragraph: they follow each other in the request.
            val skim = listOf(items[0], items[1], items[3], items[4])
            val r = rig(items = skim)
            openWith(r, 1, mine(1, "Un deux et trois quatre. Cinq six.", listOf(0, 25), listOf(0, 0, 1)))
            assertEquals(SpeechAnswer.Say("Un deux et trois quatre.", "Un deux et trois quatre."), r.speech.textFor(1, skim[1]))
            assertEquals(SpeechAnswer.Say("Cinq six.", "Cinq six."), r.speech.textFor(2, skim[2]))
        }

    @Test
    fun inSkimModeTheSentencesAnAiChoseAreSaidInTheTranslationToo() =
        runTest {
            // The request of a skim: one item for each paragraph, its first sentence.
            val skim = listOf(items[0], items[1], items[4], items[5])
            val picks = SkimPicks(Skeleton(listOf(SkimLevel.FULL, SkimLevel.FIRST_SENTENCE, SkimLevel.FIRST_SENTENCE, SkimLevel.FIRST_SENTENCE)))
            picks.drawn = mapOf(1 to listOf(2))
            val r = rig(items = skim, picks = picks)
            val session = openWith(r, 1, mine(1, "Un deux. Trois quatre. Cinq six.", listOf(0, 9, 23), listOf(0, 1, 2)))
            session.view.blocks[2] = mine(2, "Sept huit.", listOf(0), listOf(0))
            session.publish()
            // The third sentence of the source was chosen: its translation is said, and the highlight keeps the number of the source.
            assertEquals(SpeechAnswer.Say("Cinq six.", "Cinq six.", 2), r.speech.textFor(1, skim[1]))
            // Nothing chosen in the next paragraph: its first sentence, as before.
            assertEquals(SpeechAnswer.Say("Sept huit.", "Sept huit."), r.speech.textFor(2, skim[2]))
            // Two sentences chosen, which the translation made into one: it is said once.
            picks.drawn = mapOf(1 to listOf(1, 0))
            session.view.blocks[1] = mine(1, "Un deux et trois quatre. Cinq six.", listOf(0, 25), listOf(0, 0, 1))
            session.publish()
            assertEquals(SpeechAnswer.Say("Un deux et trois quatre.", "Un deux et trois quatre.", 0), r.speech.textFor(1, skim[1]))
        }

    @Test
    fun aKeptBlockIsSaid() =
        runTest {
            val r = rig()
            openWith(r, 2, mine(2, "Seven eight.", listOf(0), listOf(0), TranslatedOrigin.KEPT))
            assertEquals(SpeechAnswer.Say("Seven eight.", "Seven eight."), r.speech.textFor(4, items[4]))
        }

    @Test
    fun aFailedBlockGivesTheNoticeOnceThenSkips() =
        runTest {
            val two = listOf(items[1], items[2])
            val r = rig(items = two)
            val session = openFor(r)
            session.view.failures[1] = TranslationFailure.REFUSED
            session.publish()
            assertEquals(SpeechAnswer.Say("Passage non traduit, voir l'écran."), r.speech.textFor(0, two[0]))
            assertEquals(SpeechAnswer.Skip, r.speech.textFor(1, two[1]))
        }

    @Test
    fun aFailedBlockIsAnnouncedWhereTheVoiceLandsInIt() =
        runTest {
            val r = rig()
            val session = openFor(r)
            session.view.failures[1] = TranslationFailure.CHECKS_FAILED
            session.publish()
            // The voice starts in the middle of the block: it is told about there, not passed over in silence.
            assertEquals(SpeechAnswer.Say("Passage non traduit, voir l'écran."), r.speech.textFor(2, items[2]))
            assertEquals(SpeechAnswer.Skip, r.speech.textFor(3, items[3]))
        }

    @Test
    fun aBlockAlreadyInTheLanguageOfTheTranslationIsSaidAsWrittenAndTheNextBlockGetsItsOwnSession() =
        runTest {
            val r = rig()
            val first = openFor(r)
            val answer = async { r.speech.textFor(1, items[1]) }
            runCurrent()
            // The session looked at the block, found it in the target language already, and stopped to ask the person.
            first.publish(TranslationPhase.STOPPED, TranslationProblem.SAME_LANGUAGE)
            runCurrent()
            assertEquals(SpeechAnswer.Say("One two.", "One two."), answer.await())
            assertTrue(first.closed)
            assertFalse(first.calls.contains("resume"))
            // The rest of the block needs no session.
            assertEquals(SpeechAnswer.Say("Three four.", "Three four."), r.speech.textFor(2, items[2]))
            assertEquals(SpeechAnswer.Say("Five six.", "Five six."), r.speech.textFor(3, items[3]))
            assertEquals(1, r.translator.sessions.size)
            // The next block is asked of a session of its own, which translates as usual.
            val second = openWith(r, 2, mine(2, "Sept huit.", listOf(0), listOf(0)))
            assertEquals(SpeechAnswer.Say("Sept huit.", "Sept huit."), r.speech.textFor(4, items[4]))
            assertEquals(listOf("follow 2 2"), second.calls)
        }

    @Test
    fun aSameLanguageStopFromASessionThatKnowsOtherBlocksIsAskedAgainOfANewSession() =
        runTest {
            val r = rig()
            val first = openWith(r, 2, mine(2, "Sept huit.", listOf(0), listOf(0)))
            assertEquals(SpeechAnswer.Say("Sept huit.", "Sept huit."), r.speech.textFor(4, items[4]))
            // The stop may be about the block before: it does not name its block. This block is not taken for French on its word.
            val answer = async { r.speech.textFor(5, items[5]) }
            runCurrent()
            val second = openWith(r, 3, mine(3, "Neuf dix.", listOf(0), listOf(0)))
            first.publish(TranslationPhase.STOPPED, TranslationProblem.SAME_LANGUAGE)
            runCurrent()
            assertEquals(SpeechAnswer.Say("Neuf dix.", "Neuf dix."), answer.await())
            assertTrue(first.closed)
            assertEquals(listOf("follow 3 3"), second.calls)
        }

    @Test
    fun aWaitThatIsCancelledLeavesItsSentenceUnsaid() =
        runTest {
            val r = rig()
            val session = openFor(r)
            // The voice waits for the first of two merged sentences; a jump cancels the wait and lands on the second.
            val waiting = async { r.speech.textFor(1, items[1]) }
            runCurrent()
            waiting.cancel()
            runCurrent()
            session.view.blocks[1] = mine(1, "Un deux et trois quatre. Cinq six.", listOf(0, 25), listOf(0, 0, 1))
            session.publish()
            assertEquals(SpeechAnswer.Say("Un deux et trois quatre.", "Un deux et trois quatre."), r.speech.textFor(2, items[2]))
        }

    @Test
    fun aStopForTheNetworkLeftByTheReadingAheadIsGivenAMomentBeforeItIsBelieved() =
        runTest {
            val r = rig()
            val session = openFor(r)
            session.publish(TranslationPhase.STOPPED, TranslationProblem.OFFLINE)
            val answer = async { r.speech.textFor(4, items[4]) }
            runCurrent()
            assertFalse(answer.isCompleted)
            // Told where the voice is, the session tries again, and the block comes.
            advanceTimeBy(600)
            session.view.blocks[2] = mine(2, "Sept huit.", listOf(0), listOf(0))
            session.publish(TranslationPhase.IDLE)
            assertEquals(SpeechAnswer.Say("Sept huit.", "Sept huit."), answer.await())
        }

    @Test
    fun aStopForTheNetworkThatLastsAnswersStop() =
        runTest {
            val r = rig()
            val session = openFor(r)
            session.publish(TranslationPhase.STOPPED, TranslationProblem.OFFLINE)
            val answer = async { r.speech.textFor(4, items[4]) }
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            assertFalse(answer.isCompleted)
            advanceTimeBy(600)
            runCurrent()
            assertTrue(answer.isCompleted)
            assertEquals(SpeechAnswer.Stop, answer.await())
        }

    @Test
    fun theCloudBecomingReadyBeforeThePersonSaidYesClosesTheSession() =
        runTest {
            val r = rig(noteSeen = false, cloudReady = false)
            val session = openWith(r, 2, mine(2, "Sept huit.", listOf(0), listOf(0)))
            assertTrue(r.speech.textFor(4, items[4]) is SpeechAnswer.Say)
            // A key and an agreement are given elsewhere while the phone's model was translating.
            r.translator.cloudReady = true
            assertEquals(SpeechAnswer.Stop, r.speech.textFor(5, items[5]))
            assertTrue(session.closed)
            assertEquals(1, r.translator.sessions.size)
        }

    @Test
    fun aBlockNotTranslatedYetMakesTheCallWaitUntilItArrives() =
        runTest {
            val r = rig()
            val session = openFor(r)
            val answer = async { r.speech.textFor(4, items[4]) }
            runCurrent()
            assertFalse(answer.isCompleted)
            session.view.blocks[2] = mine(2, "Sept huit.", listOf(0), listOf(0))
            session.publish(TranslationPhase.IDLE)
            runCurrent()
            assertEquals(SpeechAnswer.Say("Sept huit.", "Sept huit."), answer.await())
        }

    @Test
    fun aStoppedSessionWithAProblemAnswersStop() =
        runTest {
            val r = rig()
            val session = openFor(r)
            val answer = async { r.speech.textFor(4, items[4]) }
            runCurrent()
            session.publish(TranslationPhase.STOPPED, TranslationProblem.SPENDING_PAUSE)
            runCurrent()
            assertEquals(SpeechAnswer.Stop, answer.await())
            assertFalse(session.calls.any { it == "resume" })
        }

    @Test
    fun nothingInTheTimeOfPatienceAnswersStop() =
        runTest {
            val r = rig(patience = 5_000)
            openFor(r)
            val answer = async { r.speech.textFor(4, items[4]) }
            runCurrent()
            advanceTimeBy(4_999)
            assertFalse(answer.isCompleted)
            advanceTimeBy(2)
            runCurrent()
            assertEquals(SpeechAnswer.Stop, answer.await())
        }

    @Test
    fun theCloudReadyAndTheNoteNotSeenAnswersStopWithoutASession() =
        runTest {
            val r = rig(noteSeen = false, cloudReady = true)
            assertEquals(SpeechAnswer.Stop, r.speech.textFor(4, items[4]))
            assertTrue(r.translator.sessions.isEmpty())
        }

    @Test
    fun theNoteNotSeenButNoCloudLetsThePhoneWork() =
        runTest {
            val r = rig(noteSeen = false, cloudReady = false)
            val session = openFor(r)
            session.view.blocks[2] = mine(2, "Sept huit.", listOf(0), listOf(0))
            session.publish()
            assertTrue(r.speech.textFor(4, items[4]) is SpeechAnswer.Say)
        }

    @Test
    fun followIsCalledOnceForEachNewBlock() =
        runTest {
            val r = rig()
            val session = openWith(r, 1, mine(1, "Un deux. Trois quatre. Cinq six.", listOf(0, 9, 23), listOf(0, 1, 2)))
            session.view.blocks[2] = mine(2, "Sept huit.", listOf(0), listOf(0))
            session.publish()
            r.speech.textFor(1, items[1])
            r.speech.textFor(2, items[2])
            r.speech.textFor(3, items[3])
            r.speech.textFor(4, items[4])
            assertEquals(listOf("follow 1 1", "follow 2 2"), session.calls)
        }

    @Test
    fun releaseClosesTheSessionAndTheNextTextOpensANewOne() =
        runTest {
            val r = rig()
            val first = openWith(r, 2, mine(2, "Sept huit.", listOf(0), listOf(0)))
            r.speech.textFor(4, items[4])
            r.speech.release()
            assertTrue(first.closed)
            val answer = async { r.speech.textFor(4, items[4]) }
            runCurrent()
            assertEquals(2, r.translator.sessions.size)
            val second = r.translator.sessions[1]
            assertEquals(listOf("follow 2 2"), second.calls)
            second.view.blocks[2] = mine(2, "Sept huit.", listOf(0), listOf(0))
            second.publish()
            runCurrent()
            assertTrue(answer.await() is SpeechAnswer.Say)
        }

    @Test
    fun theSessionIsNeverResumedMovedToThePhoneOrAskedForOneBlock() =
        runTest {
            val r = rig()
            val session = openWith(r, 2, mine(2, "Sept huit.", listOf(0), listOf(0)))
            r.speech.textFor(4, items[4])
            val answer = async { r.speech.textFor(5, items[5]) }
            runCurrent()
            session.publish(TranslationPhase.STOPPED, TranslationProblem.OFFLINE)
            runCurrent()
            answer.await()
            r.speech.release()
            assertTrue(session.calls.none { it == "resume" || it == "continueOnPhone" || it.startsWith("translateBlock") || it.startsWith("retranslate") || it == "pause" })
        }

    /** Opens the session by a first call that waits, then puts [block] in it. Returns the session. */
    private fun openWith(r: Rig, index: Int, tb: TranslatedBlock): StubSession {
        val session = openFor(r)
        session.view.blocks[index] = tb
        session.publish()
        return session
    }

    /** Scripts the session that the speech opens at its first text that needs one. */
    private fun openFor(r: Rig): StubSession = StubSession(StubView()).also { r.translator.next = it }
}
