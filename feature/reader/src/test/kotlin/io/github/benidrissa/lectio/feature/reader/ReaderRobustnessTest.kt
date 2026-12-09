package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.TextRange
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a phone shows that the happy path does not: failing audio, a screen left in the middle of a write, files closing late. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderRobustnessTest {
    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private fun TestScope.viewModel(
        graph: FakeGraph,
        documents: DocumentRepository = graph.documents,
        audio: AudioController = graph.audio,
    ): ReaderViewModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
        val vm =
            ReaderViewModel(
                Samples.ARTICLE_ID, null, null,
                documents, graph.coach, graph.sessions, graph.questions, audio, graph.voices, graph.pronunciation, graph.settings,
                scopeOverride = scope, compute = dispatcher,
            )
        testScheduler.runCurrent()
        return vm
    }

    private fun TestScope.step(millis: Long = 0) {
        testScheduler.advanceTimeBy(millis)
        testScheduler.runCurrent()
    }

    private fun readyVoice(graph: FakeGraph) {
        kotlinx.coroutines.runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
    }

    @Test
    fun anAudioControllerThatThrowsOnStartIsSaidWithoutCrashing() =
        runTest {
            val graph = FakeGraph()
            readyVoice(graph)
            val broken =
                object : AudioController by graph.audio {
                    override fun start(request: io.github.benidrissa.lectio.model.AudioRequest) {
                        throw IllegalStateException("service gone")
                    }
                }
            val vm = viewModel(graph, audio = broken)
            vm.onAudioClicked()
            step()
            assertEquals(ReaderNotice.AUDIO_FAILED, vm.state.value.notice)
            assertFalse(vm.state.value.audioActive)
            scopes.forEach { it.cancel() }
        }

    @Test
    fun anAudioControllerThatThrowsOnSeekIsSaidWithoutCrashing() =
        runTest {
            val graph = FakeGraph()
            val broken =
                object : AudioController by graph.audio {
                    override fun seekToBlock(block: Int, sentence: Int) {
                        throw IllegalStateException("service gone")
                    }
                }
            val vm = viewModel(graph, audio = broken)
            vm.onSentenceTap(3, 1)
            step()
            assertEquals(ReaderNotice.AUDIO_FAILED, vm.state.value.notice)
            scopes.forEach { it.cancel() }
        }

    @Test
    fun aPositionWriteInFlightWhenTheScreenIsLeftStillFinishes() =
        runTest {
            val graph = FakeGraph()
            val saved = ArrayList<Int>()
            val slow =
                object : DocumentRepository by graph.documents {
                    override suspend fun setPosition(id: String, block: Int) {
                        delay(100)
                        saved.add(block)
                        graph.documents.setPosition(id, block)
                    }
                }
            val vm = viewModel(graph, documents = slow)
            vm.onViewport(5, 8)
            // The delay of 1.5 s has passed and the write has begun, but not ended.
            step(1_550)
            assertTrue("the write is still running", saved.isEmpty())
            vm.leave()
            step(500)
            assertEquals(listOf(5), saved)
            assertEquals(5, graph.documents.get(Samples.ARTICLE_ID)?.lastBlock)
            scopes.forEach { it.cancel() }
        }

    @Test
    fun blocksSeenBeingWrittenWhenTheScreenIsLeftAreNotLost() =
        runTest {
            val graph = FakeGraph()
            val written = ArrayList<Collection<Int>>()
            val slow =
                object : DocumentRepository by graph.documents {
                    override suspend fun markSeen(id: String, blocks: Collection<Int>) {
                        delay(100)
                        written.add(blocks)
                        graph.documents.markSeen(id, blocks)
                    }
                }
            val vm = viewModel(graph, documents = slow)
            vm.onBlockDwell(4)
            step(1_550)
            assertTrue(written.isEmpty())
            vm.leave()
            step(500)
            assertEquals(listOf(setOf(4)), written.map { it.toSet() })
            scopes.forEach { it.cancel() }
        }

    @Test
    fun theListeningEvidenceIsKeptForTheVoiceSheet() =
        runTest {
            val graph = FakeGraph()
            val vm = viewModel(graph)
            assertEquals(io.github.benidrissa.lectio.model.Technique.LISTENING, vm.state.value.listeningEvidence?.technique)
            scopes.forEach { it.cancel() }
        }

    @Test
    fun aFileThatOpensAfterTheScreenWasLeftIsClosedAtOnce() {
        val holder = ResourceHolder<FakeResource>()
        holder.close()
        val late = FakeResource()
        holder.offer(late)
        assertTrue(late.closed)
        assertNull(holder.value)
    }

    @Test
    fun aFileThatOpensInTimeIsHeldThenClosedWithTheScreen() {
        val holder = ResourceHolder<FakeResource>()
        val file = FakeResource()
        holder.offer(file)
        assertEquals(file, holder.value)
        assertFalse(file.closed)
        holder.close()
        assertTrue(file.closed)
        assertNull(holder.value)
    }

    private class FakeResource : AutoCloseable {
        var closed = false

        override fun close() {
            closed = true
        }
    }

    // ---- skim touches ------------------------------------------------------------------------------------------------------

    private fun env(
        level: SkimLevel,
        part: IntRange? = null,
        keys: Map<Int, List<Int>> = emptyMap(),
        revealed: Set<Int> = emptySet(),
        marks: Map<Int, List<AnswerMark>> = emptyMap(),
        skim: Boolean = true,
    ) =
        BlockEnv(
            style = buildReaderStyle(ReaderSettings(), "fr"),
            palette = BlockPalette(Color.Gray, Color.Yellow, Color.Cyan, Color.Red, Color.Blue, Color.Blue, Color.LightGray),
            skim = skim,
            skeleton = Skeleton(List(20) { level }),
            part = part,
            keys = keys,
            revealed = revealed,
            marks = marks,
            spoken = null,
            audioActive = false,
            follow = false,
            followToken = 0,
            search = null,
            topMarginPx = 0f,
            bottomMarginPx = 0f,
            linkListener = LinkInteractionListener { },
            imagePath = { it },
            isOnScreen = { true },
            onToggleReveal = {},
            onSeek = { _, _ -> },
            onShowMarks = {},
            onDwell = {},
        )

    private fun paragraph(vararg starts: Int) = Block(0, BlockKind.PARAGRAPH, "Une phrase. Une autre phrase.", starts.toList())

    @Test
    fun aParagraphOfOneSentenceHasNothingToDimSoItsTouchIsLeftFree() {
        val single = paragraph(0)
        assertFalse(env(SkimLevel.FIRST_SENTENCE).skimManaged(single))
        assertNull(env(SkimLevel.FIRST_SENTENCE).dimFrom(single))
    }

    @Test
    fun skimPutsTheFirstSentenceOfEveryParagraphOfTheSkeletonForward() {
        // "Une phrase. Une autre phrase.": the first sentence, without the space that follows it.
        assertEquals(listOf(TextRange(0, 11)), env(SkimLevel.FIRST_SENTENCE).emphasis(paragraph(0, 12)))
        // A paragraph of one sentence is on the path of the skim too: all of it is put forward.
        assertEquals(listOf(TextRange(0, 29)), env(SkimLevel.FIRST_SENTENCE).emphasis(paragraph(0)))
        // Sections shown in full and blocks left aside have no sentence to put forward; nor has a listing.
        assertTrue(env(SkimLevel.FULL).emphasis(paragraph(0, 12)).isEmpty())
        assertTrue(env(SkimLevel.DIMMED).emphasis(paragraph(0, 12)).isEmpty())
        assertTrue(env(SkimLevel.FIRST_SENTENCE).emphasis(Block(0, BlockKind.CODE, "x = 1", listOf(0))).isEmpty())
    }

    // 0         1         2         3
    // 0123456789012345678901234567890123456789
    // Voyons cela. Le survol aide. Voir ici.
    private val three = Block(0, BlockKind.PARAGRAPH, "Voyons cela. Le survol aide. Voir ici.", listOf(0, 13, 29))

    @Test
    fun aSentenceChosenByTheAiTakesThePlaceOfTheFirstOne() {
        val chosen = env(SkimLevel.FIRST_SENTENCE, keys = mapOf(0 to listOf(1)))
        // The whole paragraph is dimmed, the chosen sentence is kept out of it and carries the weight; the first one no longer does.
        assertEquals(0, chosen.dimFrom(three))
        assertEquals(listOf(TextRange(13, 28)), chosen.kept(three))
        assertEquals(listOf(TextRange(13, 28)), chosen.emphasis(three))
        assertTrue(chosen.skimManaged(three))
        // Two sentences, in the order the model named them.
        val two = env(SkimLevel.FIRST_SENTENCE, keys = mapOf(0 to listOf(2, 0)))
        assertEquals(listOf(TextRange(29, 38), TextRange(0, 12)), two.emphasis(three))
        assertEquals(two.emphasis(three), two.kept(three))
        // Another paragraph of the same page, about which nothing was asked, keeps its first sentence.
        val other = three.copy(index = 1)
        assertEquals(13, chosen.dimFrom(other))
        assertTrue(chosen.kept(other).isEmpty())
        assertEquals(listOf(TextRange(0, 12)), chosen.emphasis(other))
    }

    @Test
    fun aChoiceThatIsTheFirstSentenceOrCannotBeDrawnChangesNothing() {
        val plain = env(SkimLevel.FIRST_SENTENCE)
        for (keys in listOf(mapOf(0 to listOf(0)), mapOf(0 to listOf(7)), mapOf(0 to listOf(-1, 0)), mapOf(0 to emptyList()))) {
            val same = env(SkimLevel.FIRST_SENTENCE, keys = keys)
            assertEquals("$keys", plain.dimFrom(three), same.dimFrom(three))
            assertEquals("$keys", plain.emphasis(three), same.emphasis(three))
            assertTrue("$keys", same.kept(three).isEmpty())
        }
        // Where the skeleton shows the block whole or leaves it aside, the AI has no say; nor in a listing.
        assertNull(env(SkimLevel.FULL, keys = mapOf(0 to listOf(1))).dimFrom(three))
        assertTrue(env(SkimLevel.FULL, keys = mapOf(0 to listOf(1))).emphasis(three).isEmpty())
        assertEquals(0, env(SkimLevel.DIMMED, keys = mapOf(0 to listOf(1))).dimFrom(three))
        assertTrue(env(SkimLevel.DIMMED, keys = mapOf(0 to listOf(1))).kept(three).isEmpty())
        assertTrue(env(SkimLevel.FIRST_SENTENCE, keys = mapOf(0 to listOf(1))).kept(three.copy(kind = BlockKind.CODE)).isEmpty())
        // With the skim mode off nothing is drawn at all.
        val off = env(SkimLevel.FIRST_SENTENCE, keys = mapOf(0 to listOf(1)), skim = false)
        assertNull(off.dimFrom(three))
        assertTrue(off.emphasis(three).isEmpty())
    }

    @Test
    fun anOpenedParagraphKeepsItsChosenSentenceForwardAndNothingDimmed() {
        val opened = env(SkimLevel.FIRST_SENTENCE, keys = mapOf(0 to listOf(1)), revealed = setOf(0))
        assertNull(opened.dimFrom(three))
        assertTrue(opened.kept(three).isEmpty())
        assertEquals(listOf(TextRange(13, 28)), opened.emphasis(three))
        // A paragraph that answers one of the person's questions is shown whole, whatever the AI chose in it.
        val answering = env(SkimLevel.FIRST_SENTENCE, keys = mapOf(0 to listOf(1)), marks = mapOf(0 to listOf(AnswerMark(1, 0, TextRange(0, 5), "Pourquoi ?"))))
        assertNull(answering.dimFrom(three))
        assertFalse(answering.skimManaged(three))
    }

    @Test
    fun skimIsDrawnBeforeAndAfterThePartOfASessionAsInsideIt() {
        // A session on blocks 3 to 9 of a longer document, in skim mode.
        val session = env(SkimLevel.FIRST_SENTENCE, part = 3..9)
        for (index in listOf(0, 5, 9, 10, 15)) {
            val block = Block(index, BlockKind.PARAGRAPH, "Une phrase. Une autre phrase.", listOf(0, 12))
            assertEquals("block $index", SkimLevel.FIRST_SENTENCE, session.levelOf(block))
            assertEquals("block $index", 12, session.dimFrom(block))
            assertEquals("block $index", listOf(TextRange(0, 11)), session.emphasis(block))
            assertTrue("block $index opens on a touch", session.skimManaged(block))
        }
        // What the skim leaves whole stays whole outside the part too: a picture, a listing.
        assertEquals(SkimLevel.FULL, session.levelOf(Block(12, BlockKind.IMAGE, "", emptyList())))
        assertEquals(SkimLevel.FULL, session.levelOf(Block(13, BlockKind.CODE, "x = 1", listOf(0))))
        // And a block the skeleton leaves aside is dimmed whole wherever it stands.
        assertEquals(0, env(SkimLevel.DIMMED, part = 3..9).dimFrom(Block(15, BlockKind.REFERENCE, "Une référence.", listOf(0))))
    }

    @Test
    fun aParagraphOfSeveralSentencesAndADimmedBlockAreManagedBySkim() {
        assertTrue(env(SkimLevel.FIRST_SENTENCE).skimManaged(paragraph(0, 13)))
        assertTrue(env(SkimLevel.DIMMED).skimManaged(paragraph(0)))
        assertFalse(env(SkimLevel.FULL).skimManaged(paragraph(0, 13)))
    }
}
