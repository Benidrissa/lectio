package io.github.benidrissa.lectio.feature.reviews

import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.ReviewScheduler
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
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
import java.time.ZoneOffset

/**
 * The logic of the tab without any screen. The main dispatcher runs everything at once, so a call returns when its effects are
 * visible. Nothing here advances virtual time: the voice waits are ended by changing the state of the fake player.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewsViewModelTest {
    private val now = 1_700_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(graph: FakeGraph, reviews: ReviewRepository = graph.reviews): ReviewsViewModel =
        ReviewsViewModel(
            reviews = reviews,
            documents = graph.documents,
            questions = graph.questions,
            audio = graph.audio,
            voices = graph.voices,
            dictation = graph.dictation,
            audioTitle = AUDIO_TITLE,
            clock = { now },
            zone = { ZoneOffset.UTC },
        )

    private fun seeded(dueAt: Long = 0): FakeGraph = FakeGraph().also { it.reviews.seed(dueAt) }

    /** Nine cards of the sample document, all due. */
    private fun nineCards(graph: FakeGraph) {
        val base = Samples.questions()
        graph.reviews.all.value =
            (1L..9L).map { i ->
                val question = base[((i - 1) % base.size).toInt()]
                ReviewCard(i, i, question.documentId, Samples.article().title, question.text, question.answer, question.quote, question.passage, dueAt = 0)
            }
    }

    private fun ReviewsViewModel.session(): ReviewSession = requireNotNull(state.value.session) { "no session" }

    private fun readyVoice(graph: FakeGraph) {
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
    }

    private fun questionEnded(graph: FakeGraph, documentId: String = Samples.ARTICLE_ID) {
        graph.audio.set(AudioState(status = AudioStatus.ENDED, documentId = documentId, title = AUDIO_TITLE, total = 1))
    }

    // ---------------------------------------------------------------------------------------------------------- overview

    @Test
    fun `due cards are counted, with an estimated duration and the documents they belong to`() {
        val vm = viewModel(seeded())
        val state = vm.state.value
        assertTrue(state.loaded)
        assertEquals(3, state.cardsTotal)
        assertEquals(3, state.dueCount)
        assertEquals(2, state.estimatedMinutes)
        assertEquals(listOf(DocumentDue(Samples.ARTICLE_ID, Samples.article().title, 3)), state.dueByDocument)
        assertNull(state.next)
    }

    @Test
    fun `only the cards due now are counted, and the next date is said when nothing is due`() {
        val vm = viewModel(seeded(dueAt = now + 3 * day))
        val state = vm.state.value
        assertEquals(3, state.cardsTotal)
        assertEquals(0, state.dueCount)
        assertEquals(WhenLabel(WhenKind.DAYS, 3), state.next)
    }

    @Test
    fun `a card due tomorrow is announced as demain`() {
        val vm = viewModel(seeded(dueAt = now + day))
        assertEquals(WhenLabel(WhenKind.TOMORROW), vm.state.value.next)
    }

    @Test
    fun `without any card nothing is due and there is no next date`() {
        val vm = viewModel(FakeGraph())
        val state = vm.state.value
        assertTrue(state.loaded)
        assertEquals(0, state.cardsTotal)
        assertEquals(0, state.dueCount)
        assertNull(state.next)
    }

    @Test
    fun `the overview follows the deck`() {
        val graph = seeded()
        val vm = viewModel(graph)
        runBlocking { graph.reviews.remove(1) }
        assertEquals(2, vm.state.value.dueCount)
    }

    // ----------------------------------------------------------------------------------------------------------- a review

    @Test
    fun `the answer stays hidden until it is asked for`() {
        val vm = viewModel(seeded())
        vm.start()
        assertFalse(vm.session().revealed)
        assertEquals(0, vm.session().position)
        assertEquals(3, vm.session().total)
        vm.reveal()
        assertTrue(vm.session().revealed)
    }

    @Test
    fun `a session starts with the oldest card`() {
        val graph = seeded()
        graph.reviews.all.value = graph.reviews.all.value.mapIndexed { i, card -> card.copy(dueAt = 1_000L * (3 - i)) }
        val vm = viewModel(graph)
        vm.start()
        assertEquals(3L, vm.session().card.id)
    }

    @Test
    fun `grading saves the card and moves to the next one`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.start()
        vm.reveal()
        vm.grade(ReviewGrade.GOOD)
        val saved = graph.reviews.all.value.first { it.id == 1L }
        assertEquals(1, saved.step)
        assertEquals(now + 7 * day, saved.dueAt)
        assertEquals(1, vm.session().position)
        assertFalse(vm.session().revealed)
        assertEquals(1, vm.session().good)
    }

    @Test
    fun `a card cannot be graded before its answer was seen`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.start()
        vm.grade(ReviewGrade.EASY)
        assertEquals(0, graph.reviews.all.value.first { it.id == 1L }.reviews)
        assertEquals(0, vm.session().position)
    }

    @Test
    fun `each grade announces when the card comes back`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.start()
        val first = vm.session()
        assertEquals(1, first.returnInDays(ReviewGrade.FORGOT))
        assertEquals(7, first.returnInDays(ReviewGrade.GOOD))
        assertEquals(30, first.returnInDays(ReviewGrade.EASY))

        graph.reviews.all.value = graph.reviews.all.value.map { it.copy(step = 2) }
        val vm2 = viewModel(graph)
        vm2.start()
        val later = vm2.session()
        assertEquals(1, later.returnInDays(ReviewGrade.FORGOT))
        assertEquals(ReviewScheduler.intervalDays(3), later.returnInDays(ReviewGrade.GOOD))
        assertEquals(ReviewScheduler.intervalDays(4), later.returnInDays(ReviewGrade.EASY))
    }

    @Test
    fun `forgetting a card sends it back to the next day`() {
        val graph = seeded()
        graph.reviews.all.value = graph.reviews.all.value.map { it.copy(step = 2) }
        val vm = viewModel(graph)
        vm.start()
        vm.reveal()
        vm.grade(ReviewGrade.FORGOT)
        val saved = graph.reviews.all.value.first { it.id == 1L }
        assertEquals(0, saved.step)
        assertEquals(1, saved.lapses)
        assertEquals(now + day, saved.dueAt)
    }

    @Test
    fun `removing a card asks first and changes nothing until confirmed`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.start()
        vm.requestRemove()
        assertTrue(vm.session().confirmRemove)
        assertEquals(3, graph.reviews.all.value.size)
        vm.cancelRemove()
        assertFalse(vm.session().confirmRemove)
        assertEquals(3, graph.reviews.all.value.size)
        assertEquals(0, vm.session().position)
    }

    @Test
    fun `a confirmed removal deletes the card, flags the question and goes on`() {
        val graph = seeded()
        graph.questions.all.value = Samples.questions()
        val vm = viewModel(graph)
        vm.start()
        vm.requestRemove()
        vm.confirmRemove()
        assertEquals(listOf(2L, 3L), graph.reviews.all.value.map { it.id })
        assertTrue(graph.questions.all.value.first { it.id == 1L }.flagged)
        assertEquals(1, vm.session().position)
        assertEquals(1, vm.session().removed)
    }

    @Test
    fun `the last card ends the session with a sober summary`() {
        val graph = FakeGraph()
        nineCards(graph)
        val vm = viewModel(graph)
        vm.start()
        repeat(9) { i ->
            vm.reveal()
            vm.grade(if (i < 7) ReviewGrade.GOOD else ReviewGrade.FORGOT)
        }
        assertNull(vm.state.value.session)
        val summary = requireNotNull(vm.state.value.summary)
        assertEquals(9, summary.reviewed)
        assertEquals(7, summary.known)
        assertEquals(0, summary.remainingDue)
        assertEquals(WhenLabel(WhenKind.TOMORROW), summary.next)
    }

    @Test
    fun `leaving early keeps what was graded and shows the summary`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.start()
        vm.reveal()
        vm.grade(ReviewGrade.EASY)
        vm.finish()
        assertNull(vm.state.value.session)
        val summary = requireNotNull(vm.state.value.summary)
        assertEquals(1, summary.reviewed)
        assertEquals(1, summary.known)
        assertEquals(2, summary.remainingDue)
        assertEquals(2, vm.state.value.dueCount)
        assertEquals(2, graph.reviews.all.value.count { it.reviews == 0 })
    }

    @Test
    fun `leaving before grading anything goes back to the overview without a summary`() {
        val vm = viewModel(seeded())
        vm.start()
        vm.finish()
        assertNull(vm.state.value.session)
        assertNull(vm.state.value.summary)
        assertEquals(3, vm.state.value.dueCount)
    }

    @Test
    fun `closing the summary goes back to the overview`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.start()
        vm.reveal()
        vm.grade(ReviewGrade.GOOD)
        vm.finish()
        vm.closeSummary()
        assertNull(vm.state.value.summary)
        assertNull(vm.state.value.session)
    }

    @Test
    fun `nothing starts when nothing is due`() {
        val vm = viewModel(seeded(dueAt = now + day))
        vm.start()
        assertNull(vm.state.value.session)
    }

    @Test
    fun `a grade that cannot be saved keeps the card and says so`() {
        val graph = seeded()
        val flaky =
            object : ReviewRepository by graph.reviews {
                override suspend fun review(cardId: Long, grade: ReviewGrade, now: Long): Unit {
                    throw IllegalStateException("disk full")
                }
            }
        val vm = viewModel(graph, flaky)
        vm.start()
        vm.reveal()
        vm.grade(ReviewGrade.GOOD)
        assertTrue(vm.state.value.problem)
        assertEquals(0, vm.session().position)
        assertTrue(vm.session().revealed)
        assertFalse(vm.session().busy)
    }

    @Test
    fun `typing an answer keeps it for the comparison`() {
        val vm = viewModel(seeded())
        vm.start()
        vm.setAnswer("Les idées importantes")
        vm.reveal()
        assertEquals("Les idées importantes", vm.session().answer)
    }

    // ------------------------------------------------------------------------------------------------ dictation by touch

    @Test
    fun `the dictation button writes what was heard into the answer without showing it`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.setMicGranted(true)
        vm.start()
        vm.dictate()
        assertEquals("Le survol aide à retenir les idées importantes.", vm.session().answer)
        assertFalse(vm.session().revealed)
        assertFalse(vm.session().dictating)
    }

    @Test
    fun `the microphone permission is asked before listening and a refusal keeps the touch way`() {
        val vm = viewModel(seeded())
        vm.start()
        vm.dictate()
        assertTrue(vm.state.value.micRequest)
        assertEquals("", vm.session().answer)
        vm.onMicPermission(false)
        assertFalse(vm.state.value.micRequest)
        assertEquals(DictationNotice.PERMISSION_DENIED, vm.session().dictation)
        assertEquals("", vm.session().answer)
    }

    @Test
    fun `a granted permission goes on with the dictation`() {
        val vm = viewModel(seeded())
        vm.start()
        vm.dictate()
        vm.onMicPermission(true)
        assertEquals("Le survol aide à retenir les idées importantes.", vm.session().answer)
        assertNull(vm.session().dictation)
    }

    @Test
    fun `dictated words are added to what was typed`() {
        val vm = viewModel(seeded())
        vm.setMicGranted(true)
        vm.start()
        vm.setAnswer("Les idées")
        vm.dictate()
        assertEquals("Les idées Le survol aide à retenir les idées importantes.", vm.session().answer)
    }

    @Test
    fun `a missing offline pack and a silence are told apart`() {
        val graph = seeded()
        graph.dictation.result = DictationEvent.Failed(offlineMissing = true)
        val vm = viewModel(graph)
        vm.setMicGranted(true)
        vm.start()
        vm.dictate()
        assertEquals(DictationNotice.OFFLINE_PACK_MISSING, vm.session().dictation)

        graph.dictation.result = DictationEvent.Failed()
        vm.dictate()
        assertEquals(DictationNotice.NOTHING_HEARD, vm.session().dictation)
    }

    @Test
    fun `without a speech recogniser the state says so`() {
        val graph = seeded()
        graph.dictation.available = false
        val vm = viewModel(graph)
        assertFalse(vm.state.value.dictationAvailable)
        vm.start()
        vm.dictate()
        assertEquals(DictationNotice.UNAVAILABLE, vm.session().dictation)
    }

    // ------------------------------------------------------------------------------------------------------- voice recall

    @Test
    fun `voice mode without a natural voice offers to choose one and never starts the voice`() {
        val graph = seeded()
        graph.voices.set(emptyList())
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        assertEquals(VoiceNotice.NO_NATURAL_VOICE, vm.state.value.voiceNotice)
        vm.start()
        assertNull(graph.audio.request)
        assertEquals(VoiceStep.NONE, vm.session().voice)
        assertEquals(VoiceNotice.NO_NATURAL_VOICE, vm.state.value.voiceNotice)
        // The touch way still works.
        vm.reveal()
        vm.grade(ReviewGrade.GOOD)
        assertEquals(1, vm.session().position)
        assertNull(graph.audio.request)
    }

    @Test
    fun `a voice that was never accepted is not used either`() {
        val graph = seeded()
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        assertEquals(VoiceNotice.NEEDS_VALIDATION, vm.state.value.voiceNotice)
        vm.start()
        assertNull(graph.audio.request)
    }

    @Test
    fun `switching voice mode off removes the notice`() {
        val graph = seeded()
        graph.voices.set(emptyList())
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.setVoiceMode(false)
        assertNull(vm.state.value.voiceNotice)
        assertFalse(vm.state.value.voiceMode)
    }

    @Test
    fun `voice mode reads the question, listens, shows the spoken answer and reads the right one`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setMicGranted(true)
        vm.setVoiceMode(true)
        assertNull(vm.state.value.voiceNotice)
        vm.start()

        // 1. The question is read, as a notice without block, in the document's language.
        val request = requireNotNull(graph.audio.request)
        val card = vm.session().card
        assertEquals(Samples.ARTICLE_ID, request.documentId)
        assertEquals(AUDIO_TITLE, request.title)
        assertEquals("fr", request.language)
        assertEquals(1, request.items.size)
        assertEquals(card.question, request.items[0].text)
        assertEquals(SpeechKind.NOTICE, request.items[0].kind)
        assertEquals(-1, request.items[0].block)
        assertEquals(-1, request.items[0].sentence)
        assertEquals(VoiceStep.SPEAKING_QUESTION, vm.session().voice)
        assertFalse(vm.session().revealed)

        // 2. When the voice has finished, the microphone listens, the spoken answer is shown, and the right answer is read.
        questionEnded(graph)
        assertTrue(vm.session().revealed)
        assertEquals("Le survol aide à retenir les idées importantes.", vm.session().answer)
        assertEquals(card.answer, requireNotNull(graph.audio.request).items[0].text)
        assertEquals(VoiceStep.SPEAKING_ANSWER, vm.session().voice)

        // 3. The person grades by touch, and the next question is read.
        vm.grade(ReviewGrade.GOOD)
        assertEquals(1, vm.session().position)
        assertEquals(vm.session().card.question, requireNotNull(graph.audio.request).items[0].text)
        assertEquals(VoiceStep.SPEAKING_QUESTION, vm.session().voice)
    }

    @Test
    fun `the microphone permission is asked once the question has been read`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        assertFalse(vm.state.value.micRequest)
        questionEnded(graph)
        assertTrue(vm.state.value.micRequest)
        assertFalse(vm.session().revealed)
        vm.onMicPermission(true)
        assertTrue(vm.session().revealed)
        assertFalse(vm.state.value.micRequest)
    }

    @Test
    fun `a refused microphone keeps the question read and the touch way`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        questionEnded(graph)
        vm.onMicPermission(false)
        assertEquals(DictationNotice.PERMISSION_DENIED, vm.session().dictation)
        assertEquals(VoiceStep.NONE, vm.session().voice)
        assertFalse(vm.session().revealed)
        vm.reveal()
        assertTrue(vm.session().revealed)
    }

    @Test
    fun `without dictation the question is still read and the person answers by touch`() {
        val graph = seeded()
        readyVoice(graph)
        graph.dictation.available = false
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        questionEnded(graph)
        assertEquals(DictationNotice.UNAVAILABLE, vm.session().dictation)
        assertFalse(vm.session().revealed)
        assertEquals(VoiceStep.NONE, vm.session().voice)
    }

    @Test
    fun `a missing offline pack in voice mode is reported and nothing is revealed`() {
        val graph = seeded()
        readyVoice(graph)
        graph.dictation.result = DictationEvent.Failed(offlineMissing = true)
        val vm = viewModel(graph)
        vm.setMicGranted(true)
        vm.setVoiceMode(true)
        vm.start()
        questionEnded(graph)
        assertEquals(DictationNotice.OFFLINE_PACK_MISSING, vm.session().dictation)
        assertFalse(vm.session().revealed)
    }

    @Test
    fun `answering now skips the end of the question and opens the microphone`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setMicGranted(true)
        vm.setVoiceMode(true)
        vm.start()
        assertEquals(VoiceStep.SPEAKING_QUESTION, vm.session().voice)
        vm.answerNow()
        assertTrue(vm.session().revealed)
        assertEquals("Le survol aide à retenir les idées importantes.", vm.session().answer)
    }

    @Test
    fun `touching the answer during the question reads the right answer instead`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        vm.reveal()
        assertTrue(vm.session().revealed)
        assertEquals(vm.session().card.answer, requireNotNull(graph.audio.request).items[0].text)
        assertEquals(VoiceStep.SPEAKING_ANSWER, vm.session().voice)
    }

    @Test
    fun `the voice failing for want of a voice is reported and the card stays usable by touch`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        graph.audio.set(AudioState(status = AudioStatus.ERROR, error = AudioError.NO_VOICE))
        assertEquals(VoiceNotice.NO_NATURAL_VOICE, vm.state.value.voiceNotice)
        assertEquals(VoiceStep.NONE, vm.session().voice)
        vm.reveal()
        vm.grade(ReviewGrade.EASY)
        assertEquals(1, vm.session().position)
    }

    @Test
    fun `leaving the screen stops our voice`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        assertEquals(AudioStatus.PLAYING, graph.audio.state.value.status)
        vm.onScreenLeft()
        assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
        assertEquals(VoiceStep.NONE, vm.session().voice)
    }

    @Test
    fun `coming back to a question that was being read says it again`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        assertEquals(AudioStatus.PLAYING, graph.audio.state.value.status)
        vm.onScreenLeft()
        assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
        vm.voicesMayHaveChanged()
        assertEquals(AudioStatus.PLAYING, graph.audio.state.value.status)
        assertEquals(VoiceStep.SPEAKING_QUESTION, vm.session().voice)
        assertEquals(0, vm.session().position)
    }

    @Test
    fun `coming back does not start a voice that was not running`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.start()
        vm.onScreenLeft()
        vm.voicesMayHaveChanged()
        assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
    }

    @Test
    fun `leaving the screen leaves another screen's voice alone`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        // The player of the reader takes over the voice.
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.REPORT_ID, title = "Rapport annuel"))
        vm.onScreenLeft()
        assertEquals(AudioStatus.PLAYING, graph.audio.state.value.status)
        assertEquals(Samples.REPORT_ID, graph.audio.state.value.documentId)
    }

    @Test
    fun `without voice mode the player is never touched`() {
        val graph = seeded()
        graph.audio.set(AudioState(status = AudioStatus.PLAYING, documentId = Samples.REPORT_ID, title = "Rapport annuel"))
        val vm = viewModel(graph)
        vm.start()
        vm.reveal()
        vm.grade(ReviewGrade.GOOD)
        vm.onScreenLeft()
        assertNull(graph.audio.request)
        assertEquals(AudioStatus.PLAYING, graph.audio.state.value.status)
    }

    @Test
    fun `finishing the session stops the voice`() {
        val graph = seeded()
        readyVoice(graph)
        val vm = viewModel(graph)
        vm.setVoiceMode(true)
        vm.start()
        vm.finish()
        assertNull(vm.state.value.session)
        assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
        assertNotNull(graph.audio.request)
    }

    private companion object {
        const val AUDIO_TITLE = "Révision"
    }
}
