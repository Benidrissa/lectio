package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.SpeechAnswer
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.SpeechSource
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.speech.audio.AudioCache
import io.github.benidrissa.lectio.speech.audio.ClipProvider
import io.github.benidrissa.lectio.speech.audio.SynthesisException
import io.github.benidrissa.lectio.speech.audio.Wav
import io.github.benidrissa.lectio.speech.playback.PlaybackEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class Harness(
        scope: TestScope,
        val cache: AudioCache,
        voice: VoiceInfo?,
    ) {
        val port = FakePlayerPort()
        val synth = FakeSynthesiser()
        val link = FakeLink()
        val savedSpeeds = mutableListOf<Float>()
        var idle = 0
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val engine =
            PlaybackEngine(
                scope = CoroutineScope(dispatcher),
                port = port,
                clips = ClipProvider(cache, synth, io = dispatcher),
                cache = cache,
                voiceFor = { voice },
                savedSpeed = { 1.25f },
                saveSpeed = { savedSpeeds += it },
                link = link,
                onIdle = { idle++ },
                io = dispatcher,
                clock = { scope.currentTime },
            )
    }

    private fun TestScope.harness(voice: VoiceInfo? = testVoice(), maxBytes: Long = AudioCache.DEFAULT_MAX_BYTES) =
        Harness(this, AudioCache(temp.newFolder("audio"), maxBytes), voice)

    /** Each sentence is 100 characters: 2 s of sound with a system voice. */
    private fun items(count: Int, kind: SpeechKind = SpeechKind.TEXT): List<SpeechItem> =
        List(count) { SpeechItem(block = it / 3, sentence = it % 3, text = "%03d".format(it) + "x".repeat(97), kind = kind) }

    private fun request(items: List<SpeechItem>, start: Int = 0, id: String = "doc", source: SpeechSource? = null) =
        AudioRequest(documentId = id, title = "Un document", language = "fr", items = items, startIndex = start, source = source)

    /**
     * A source of text that answers from a script. Unless told otherwise it gives, for item 7, a sentence of 100 characters that
     * starts with "dit 007" (2 s of sound, like the items) and is shown as "montré 7".
     */
    private class FakeSource(override val translates: Boolean = true) : SpeechSource {
        val asked = mutableListOf<Int>()
        var released = 0
        var answer: suspend (Int, SpeechItem) -> SpeechAnswer = { index, _ -> said(index) }

        override suspend fun textFor(index: Int, item: SpeechItem): SpeechAnswer {
            asked += index
            return answer(index, item)
        }

        override fun release() {
            released++
        }

        companion object {
            fun said(index: Int): SpeechAnswer = SpeechAnswer.Say("dit %03d".format(index) + "y".repeat(93), "montré $index")
        }
    }

    @Test
    fun `without a ready voice nothing is played and the state says NO_VOICE`() =
        runTest {
            val h = harness(voice = null)
            h.engine.start(request(items(5)))
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(AudioStatus.ERROR, s.status)
            assertEquals(AudioError.NO_VOICE, s.error)
            assertTrue(h.port.queue.isEmpty())
            assertTrue(h.synth.texts.isEmpty())
            assertEquals(h.link.connects, h.link.disconnects)
        }

    @Test
    fun `start makes the first sentences and plays them at the saved speed`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(AudioStatus.PLAYING, s.status)
            assertEquals(0, s.index)
            assertEquals(40, s.total)
            assertEquals("doc", s.documentId)
            assertEquals("Un document", s.title)
            assertEquals(1.25f, s.speed)
            assertEquals(1.25f, h.port.currentSpeed)
            assertNotNull(s.voice)
            // The listener hears sentence 0 and the generator keeps 15 sentences ready after it, and no more.
            assertEquals((0..15).toList(), h.port.queuedIndices)
            assertEquals(16, s.preparedItems)
            assertTrue(h.port.playWhenReady)
        }

    @Test
    fun `generation goes on as the listener advances`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            repeat(3) { h.port.finishCurrent() }
            advanceUntilIdle()
            assertEquals(3, h.engine.state.value.index)
            assertEquals(18, h.port.queuedIndices.last())
        }

    @Test
    fun `the highlight follows the sentence being spoken and headings and cues have none`() =
        runTest {
            val h = harness()
            val list =
                listOf(
                    SpeechItem(2, 1, "Une phrase assez longue pour le test.", SpeechKind.TEXT),
                    SpeechItem(3, -1, "Un titre", SpeechKind.HEADING),
                    SpeechItem(0, -1, "", SpeechKind.SECTION_CUE),
                    SpeechItem(4, 0, "Une autre phrase.", SpeechKind.TEXT),
                )
            h.engine.start(request(list))
            advanceUntilIdle()
            assertEquals(2, h.engine.state.value.block)
            assertEquals(1, h.engine.state.value.sentence)
            h.port.finishCurrent()
            // A heading is a whole block: the sentence is null.
            assertEquals(3, h.engine.state.value.block)
            assertNull(h.engine.state.value.sentence)
            h.port.finishCurrent()
            // The cue is a sound, not text.
            assertNull(h.engine.state.value.block)
            assertNull(h.engine.state.value.sentence)
            h.port.finishCurrent()
            assertEquals(4, h.engine.state.value.block)
            assertEquals(0, h.engine.state.value.sentence)
        }

    @Test
    fun `a section cue is made by the code and never reaches the voice`() =
        runTest {
            val h = harness()
            val list = listOf(SpeechItem(1, 0, "Première phrase.", SpeechKind.TEXT), SpeechItem(0, -1, "", SpeechKind.SECTION_CUE))
            h.engine.start(request(list))
            advanceUntilIdle()
            assertEquals(listOf("Première phrase."), h.synth.texts)
            val cue = h.port.queue[1].file
            assertTrue(cue.isFile)
            assertEquals(350.0, (Wav.durationMs(cue) ?: 0L).toDouble(), 2.0)
        }

    @Test
    fun `the state is BUFFERING when the player catches up with the generator, then it resumes by itself`() =
        runTest {
            val h = harness()
            val gate = CompletableDeferred<Unit>()
            h.synth.gate = gate
            h.synth.blockAtCall = 2
            h.engine.start(request(items(5)))
            advanceUntilIdle()
            assertEquals(listOf(0), h.port.queuedIndices)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            h.port.finishCurrent() // the only queued sentence ends; the second is still being made
            assertEquals(AudioStatus.BUFFERING, h.engine.state.value.status)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertEquals(1, h.engine.state.value.index)
            assertEquals(listOf(0, 1, 2, 3, 4), h.port.queuedIndices)
        }

    @Test
    fun `the end of the list gives ENDED and lets go of the service`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(3)))
            advanceUntilIdle()
            repeat(3) { h.port.finishCurrent() }
            val s = h.engine.state.value
            assertEquals(AudioStatus.ENDED, s.status)
            assertEquals(2, s.index)
            assertFalse(s.isActive)
            assertEquals(h.link.connects, h.link.disconnects)
            assertEquals(1, h.idle)
        }

    @Test
    fun `play after the end starts again from the first sentence`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(2)))
            advanceUntilIdle()
            repeat(2) { h.port.finishCurrent() }
            assertEquals(AudioStatus.ENDED, h.engine.state.value.status)
            h.engine.play()
            advanceUntilIdle()
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertEquals(0, h.engine.state.value.index)
        }

    @Test
    fun `pause and play`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(4)))
            advanceUntilIdle()
            h.engine.pause()
            advanceUntilIdle()
            assertEquals(AudioStatus.PAUSED, h.engine.state.value.status)
            assertFalse(h.port.playWhenReady)
            h.engine.play()
            advanceUntilIdle()
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
        }

    @Test
    fun `a pause from outside, like a phone call, shows as PAUSED`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(4)))
            advanceUntilIdle()
            h.port.externalPause()
            assertEquals(AudioStatus.PAUSED, h.engine.state.value.status)
        }

    @Test
    fun `seeking inside the queue only moves the player`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            h.engine.seekTo(7)
            advanceUntilIdle()
            assertEquals(7, h.engine.state.value.index)
            assertTrue("seek 7" in h.port.log)
            assertEquals(1, h.port.log.count { it == "clear" }) // the one of the start
        }

    @Test
    fun `seeking outside the queue restarts it at the target, generating on demand`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(60)))
            advanceUntilIdle()
            h.engine.seekTo(45)
            advanceUntilIdle()
            assertEquals(45, h.engine.state.value.index)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertEquals(45, h.port.queuedIndices.first())
            assertEquals(59, h.port.queuedIndices.last())
            assertTrue(h.synth.texts.any { it.startsWith("045") })
        }

    @Test
    fun `seeking back to a sentence that is in the cache does not make it again`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(60)))
            advanceUntilIdle()
            h.engine.seekTo(45)
            advanceUntilIdle()
            val made = h.synth.texts.size
            h.engine.seekTo(2) // outside the queue (45..59) but made at the start
            advanceUntilIdle()
            assertEquals(2, h.engine.state.value.index)
            assertEquals(2, h.port.queuedIndices.first())
            // Only what was never made is made: sentences 16 to 17 after the cached ones.
            assertTrue(h.synth.texts.size - made <= 2)
        }

    @Test
    fun `seekToBlock goes to the first item at or after the block and sentence`() =
        runTest {
            val h = harness()
            val list =
                listOf(
                    SpeechItem(0, -1, "Un titre", SpeechKind.HEADING),
                    SpeechItem(1, 0, "Phrase a.", SpeechKind.TEXT),
                    SpeechItem(1, 1, "Phrase b.", SpeechKind.TEXT),
                    SpeechItem(4, 0, "Phrase c.", SpeechKind.TEXT),
                )
            h.engine.start(request(list))
            advanceUntilIdle()
            h.engine.seekToBlock(1, 1)
            advanceUntilIdle()
            assertEquals(2, h.engine.state.value.index)
            h.engine.seekToBlock(2)
            advanceUntilIdle()
            assertEquals(3, h.engine.state.value.index)
            // Block 0 is a heading without a sentence: it counts as sentence 0 of its block.
            h.engine.seekToBlock(0)
            advanceUntilIdle()
            assertEquals(0, h.engine.state.value.index)
        }

    @Test
    fun `back goes to the sentence that started at least that long ago`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            repeat(5) { h.port.finishCurrent() }
            advanceUntilIdle()
            h.port.positionMs = 500
            h.engine.rewind(5) // sentences last 2 s: 0.5 s into #5, #4 began 2.5 s ago, #3 4.5 s, #2 6.5 s
            advanceUntilIdle()
            assertEquals(2, h.engine.state.value.index)
        }

    @Test
    fun `back 30 seconds from the first sentences stops at the first one`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            repeat(3) { h.port.finishCurrent() }
            advanceUntilIdle()
            h.engine.rewind(30)
            advanceUntilIdle()
            assertEquals(0, h.engine.state.value.index)
        }

    @Test
    fun `forward goes to the first sentence that starts at least that far ahead`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            repeat(5) { h.port.finishCurrent() }
            advanceUntilIdle()
            h.port.positionMs = 500
            h.engine.forward(10) // #6 starts in 1.5 s, #10 in 9.5 s, #11 in 11.5 s
            advanceUntilIdle()
            assertEquals(11, h.engine.state.value.index)
        }

    @Test
    fun `forward near the end goes to the last sentence`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(6)))
            advanceUntilIdle()
            h.engine.forward(30)
            advanceUntilIdle()
            assertEquals(5, h.engine.state.value.index)
        }

    @Test
    fun `repeat restarts the sentence being spoken`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(10)))
            advanceUntilIdle()
            repeat(2) { h.port.finishCurrent() }
            h.port.positionMs = 1500
            h.engine.repeatSentence()
            advanceUntilIdle()
            assertEquals(2, h.engine.state.value.index)
            assertEquals(0L, h.port.positionMs)
            assertEquals("seek 2", h.port.log.last())
        }

    @Test
    fun `speed is kept between 0,8 and 2 and remembered`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(4)))
            advanceUntilIdle()
            h.engine.setSpeed(3f)
            advanceUntilIdle()
            assertEquals(2.0f, h.engine.state.value.speed)
            assertEquals(2.0f, h.port.currentSpeed)
            h.engine.setSpeed(0.5f)
            advanceUntilIdle()
            assertEquals(0.8f, h.engine.state.value.speed)
            h.engine.setSpeed(1.5f)
            advanceUntilIdle()
            assertEquals(listOf(2.0f, 0.8f, 1.5f), h.savedSpeeds)
        }

    @Test
    fun `restoring the saved speed does not save it again`() =
        runTest {
            val h = harness()
            h.engine.restoreSpeed(1.75f)
            advanceUntilIdle()
            assertEquals(1.75f, h.engine.state.value.speed)
            assertTrue(h.savedSpeeds.isEmpty())
        }

    @Test
    fun `the sleep timer pauses at the end of the sentence once the time is up`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(10)))
            advanceUntilIdle()
            h.engine.setSleepTimer(1)
            advanceTimeBy(1_000)
            val ends = h.engine.state.value.sleepTimerEndsAt
            assertNotNull(ends)
            assertEquals(currentTime - 1_000 + 60_000, ends)
            advanceTimeBy(30_000)
            assertFalse(h.port.pauseAtEnd) // not yet
            advanceTimeBy(31_000)
            assertTrue(h.port.pauseAtEnd)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status) // the sentence is finished first
            h.port.finishCurrent()
            val s = h.engine.state.value
            assertEquals(AudioStatus.PAUSED, s.status)
            assertNull(s.sleepTimerEndsAt)
            assertFalse(h.port.pauseAtEnd)
            h.engine.play()
            advanceUntilIdle()
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertEquals(1, h.engine.state.value.index)
        }

    @Test
    fun `a sleep timer can be cancelled`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(10)))
            advanceUntilIdle()
            h.engine.setSleepTimer(1)
            advanceTimeBy(10_000)
            h.engine.setSleepTimer(null)
            advanceTimeBy(120_000)
            assertNull(h.engine.state.value.sleepTimerEndsAt)
            assertFalse(h.port.pauseAtEnd)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
        }

    @Test
    fun `prepare all makes the whole request, including what is before the start`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(20), start = 10))
            advanceUntilIdle()
            assertEquals(10, h.engine.state.value.preparedItems)
            h.engine.prepareAll()
            advanceUntilIdle()
            assertEquals(20, h.engine.state.value.preparedItems)
            assertEquals((10..19).toList(), h.port.queuedIndices)
            assertEquals(20, h.cache.documentDir("doc").listFiles { f -> f.name.endsWith(".wav") }?.size)
        }

    @Test
    fun `prepare all lifts the limit on how far ahead sentences are made`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            assertEquals(16, h.engine.state.value.preparedItems)
            h.engine.prepareAll()
            advanceUntilIdle()
            assertEquals(40, h.engine.state.value.preparedItems)
            assertEquals((0..39).toList(), h.port.queuedIndices)
        }

    @Test
    fun `prepare all stops with STORAGE_FULL when the cache is full, and the voice goes on`() =
        runTest {
            val h = harness(maxBytes = 2_000_000L)
            h.engine.start(request(items(40)))
            advanceUntilIdle()
            h.engine.prepareAll()
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(AudioError.STORAGE_FULL, s.error)
            assertEquals(AudioStatus.PLAYING, s.status)
            assertTrue(s.preparedItems < 40)
        }

    @Test
    fun `a new request replaces the current one`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(40), id = "a"))
            advanceUntilIdle()
            h.engine.start(request(items(5), start = 2, id = "b"))
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals("b", s.documentId)
            assertEquals(2, s.index)
            assertEquals(listOf(2, 3, 4), h.port.queuedIndices)
            assertEquals(AudioStatus.PLAYING, s.status)
        }

    @Test
    fun `stop returns to idle and lets go`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(10)))
            advanceUntilIdle()
            h.engine.stop()
            advanceUntilIdle()
            assertEquals(AudioStatus.IDLE, h.engine.state.value.status)
            assertTrue(h.port.queue.isEmpty())
            assertEquals(h.link.connects, h.link.disconnects)
            assertEquals(1, h.idle)
            assertNull(h.engine.state.value.documentId)
        }

    @Test
    fun `deleting the voice that speaks stops the player`() =
        runTest {
            val v = testVoice(id = "kokoro-fr-ff_siwis")
            val h = harness(voice = v)
            h.engine.start(request(items(10)))
            advanceUntilIdle()
            h.engine.voiceRemoved("another-voice")
            advanceUntilIdle()
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            h.engine.voiceRemoved("kokoro-fr-ff_siwis")
            advanceUntilIdle()
            assertEquals(AudioStatus.IDLE, h.engine.state.value.status)
        }

    @Test
    fun `an unreadable file is made again once, then it is an error`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(6)))
            advanceUntilIdle()
            val before = h.synth.texts.count { it.startsWith("000") }
            h.port.fail(0)
            advanceUntilIdle()
            assertEquals(before + 1, h.synth.texts.count { it.startsWith("000") })
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            h.port.fail(0)
            advanceUntilIdle()
            assertEquals(AudioStatus.ERROR, h.engine.state.value.status)
            assertEquals(AudioError.OTHER, h.engine.state.value.error)
        }

    @Test
    fun `a voice that fails gives VOICE_FAILED`() =
        runTest {
            val h = harness()
            h.synth.failWith = SynthesisException(AudioError.VOICE_FAILED, "boom")
            h.engine.start(request(items(6)))
            advanceUntilIdle()
            assertEquals(AudioStatus.ERROR, h.engine.state.value.status)
            assertEquals(AudioError.VOICE_FAILED, h.engine.state.value.error)
            assertTrue(h.port.queue.isEmpty())
        }

    @Test
    fun `an end that the player reports late, after the next sentence was queued, goes on with that sentence`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(6)))
            advanceUntilIdle()
            h.port.listener?.onEnded()
            advanceUntilIdle()
            assertEquals("seek 1", h.port.log.last())
            assertEquals(1, h.engine.state.value.index)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
        }

    @Test
    fun `a failure inside the player is an error of the request, not a crash`() =
        runTest {
            val h = harness()
            h.port.failOnAppend = true
            h.engine.start(request(items(6)))
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(AudioStatus.ERROR, s.status)
            assertEquals(AudioError.OTHER, s.error)
            h.engine.pause() // still callable
            advanceUntilIdle()
            assertEquals(AudioStatus.ERROR, h.engine.state.value.status)
        }

    @Test
    fun `the speed can be changed and restored while nothing plays, without waking the player`() =
        runTest {
            val h = harness()
            h.engine.restoreSpeed(1.5f)
            advanceUntilIdle()
            assertEquals(1.5f, h.engine.state.value.speed)
            h.engine.setSpeed(1.75f)
            advanceUntilIdle()
            assertEquals(1.75f, h.engine.state.value.speed)
            assertEquals(listOf(1.75f), h.savedSpeeds)
            assertTrue(h.port.log.none { it.startsWith("speed") })
            h.engine.start(request(items(3)))
            advanceUntilIdle()
            // The next request reads the saved speed.
            assertEquals(1.25f, h.engine.state.value.speed)
        }

    @Test
    fun `an empty request ends at once`() =
        runTest {
            val h = harness()
            h.engine.start(request(emptyList()))
            advanceUntilIdle()
            assertEquals(AudioStatus.ENDED, h.engine.state.value.status)
        }

    @Test
    fun `controls on an empty request change nothing and are no error`() =
        runTest {
            val h = harness()
            h.engine.start(request(emptyList()))
            advanceUntilIdle()
            h.engine.seekTo(3)
            h.engine.repeatSentence()
            h.engine.rewind(10)
            h.engine.forward(30)
            h.engine.seekToBlock(2)
            advanceUntilIdle()
            assertEquals(AudioStatus.ENDED, h.engine.state.value.status)
            assertNull(h.engine.state.value.error)
        }

    @Test
    fun `a speed that is not a number is ignored`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(5)))
            advanceUntilIdle()
            h.engine.setSpeed(Float.NaN)
            h.engine.setSpeed(Float.POSITIVE_INFINITY)
            advanceUntilIdle()
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertEquals(1.25f, h.engine.state.value.speed)
            assertTrue(h.savedSpeeds.isEmpty())
        }

    // ---- a source of text: the voice reads a translation made as the listening advances -------------------------------------

    @Test
    fun `with a source of text the voice says what the source gives, never the text of the items`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(5), source = source))
            advanceUntilIdle()
            assertEquals(listOf(0, 1, 2, 3, 4), source.asked)
            assertEquals(5, h.synth.texts.size)
            assertTrue(h.synth.texts.all { it.startsWith("dit ") })
            val s = h.engine.state.value
            assertEquals(AudioStatus.PLAYING, s.status)
            assertTrue(s.translated)
            assertEquals("montré 0", s.text)
            // The numbers of the document are kept: the highlight and the position do not change.
            assertEquals(0, s.block)
            assertEquals(0, s.sentence)
            assertEquals(5, s.total)
            h.port.finishCurrent()
            assertEquals("montré 1", h.engine.state.value.text)
            assertEquals(1, h.engine.state.value.sentence)
        }

    @Test
    fun `without a source the state carries no text of its own`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(5)))
            advanceUntilIdle()
            assertFalse(h.engine.state.value.translated)
            assertNull(h.engine.state.value.text)
        }

    @Test
    fun `the source is asked no further than the generator runs ahead of the listener`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(40), source = source))
            advanceUntilIdle()
            assertEquals((0..15).toList(), source.asked)
            repeat(2) { h.port.finishCurrent() }
            advanceUntilIdle()
            assertEquals((0..17).toList(), source.asked)
        }

    @Test
    fun `prepare all does nothing with a source of text`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(40), start = 5, source = source))
            advanceUntilIdle()
            h.engine.prepareAll()
            advanceUntilIdle()
            assertEquals((5..20).toList(), source.asked)
            assertEquals(16, h.engine.state.value.preparedItems)
        }

    @Test
    fun `an item the source skips keeps its place as a silence and the screen keeps the sentence before`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { index, _ -> if (index == 1) SpeechAnswer.Skip else FakeSource.said(index) }
            h.engine.start(request(items(3), source = source))
            advanceUntilIdle()
            assertEquals(listOf(0, 1, 2), h.port.queuedIndices)
            // Nothing was asked of the voice for the skipped item.
            assertEquals(2, h.synth.texts.size)
            h.port.finishCurrent()
            assertEquals(1, h.engine.state.value.index)
            assertEquals("montré 0", h.engine.state.value.text)
            h.port.finishCurrent()
            assertEquals("montré 2", h.engine.state.value.text)
        }

    @Test
    fun `while the source waits for a text the state is BUFFERING, and the voice goes on when it comes`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            val gate = CompletableDeferred<Unit>()
            source.answer = { index, _ ->
                if (index == 2) gate.await()
                FakeSource.said(index)
            }
            h.engine.start(request(items(5), source = source))
            advanceUntilIdle()
            assertEquals(listOf(0, 1), h.port.queuedIndices)
            repeat(2) { h.port.finishCurrent() }
            assertEquals(AudioStatus.BUFFERING, h.engine.state.value.status)
            assertNull(h.engine.state.value.error)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertEquals(2, h.engine.state.value.index)
            assertEquals(listOf(0, 1, 2, 3, 4), h.port.queuedIndices)
        }

    @Test
    fun `a source that stops lets the player say what it holds, then the request ends with TRANSLATION_STOPPED`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { index, _ -> if (index >= 3) SpeechAnswer.Stop else FakeSource.said(index) }
            h.engine.start(request(items(6), source = source))
            advanceUntilIdle()
            assertEquals(listOf(0, 1, 2), h.port.queuedIndices)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertNull(h.engine.state.value.error)
            repeat(2) { h.port.finishCurrent() }
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            h.port.finishCurrent()
            val s = h.engine.state.value
            assertEquals(AudioStatus.ERROR, s.status)
            assertEquals(AudioError.TRANSLATION_STOPPED, s.error)
            // The first sentence that was not said: playing again starts there.
            assertEquals(3, s.index)
            assertEquals(listOf(0, 1, 2, 3), source.asked)
            assertEquals(1, source.released)
            assertEquals(h.link.connects, h.link.disconnects)
        }

    @Test
    fun `a source that stops at the first sentence ends the request at once`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { _, _ -> SpeechAnswer.Stop }
            h.engine.start(request(items(6), start = 2, source = source))
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(AudioStatus.ERROR, s.status)
            assertEquals(AudioError.TRANSLATION_STOPPED, s.error)
            assertEquals(2, s.index)
            assertTrue(h.port.queue.isEmpty())
            assertTrue(h.synth.texts.isEmpty())
        }

    @Test
    fun `a source that stops after the player ran dry ends the request at once`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            val gate = CompletableDeferred<Unit>()
            source.answer = { index, _ ->
                if (index == 1) {
                    gate.await()
                    SpeechAnswer.Stop
                } else {
                    FakeSource.said(index)
                }
            }
            h.engine.start(request(items(4), source = source))
            advanceUntilIdle()
            h.port.finishCurrent()
            assertEquals(AudioStatus.BUFFERING, h.engine.state.value.status)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(AudioStatus.ERROR, h.engine.state.value.status)
            assertEquals(AudioError.TRANSLATION_STOPPED, h.engine.state.value.error)
            assertEquals(1, h.engine.state.value.index)
        }

    @Test
    fun `playing again after a stop asks the source again, from the first sentence that was not said`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            var stopped = true
            source.answer = { index, _ -> if (stopped && index >= 3) SpeechAnswer.Stop else FakeSource.said(index) }
            h.engine.start(request(items(6), source = source))
            advanceUntilIdle()
            repeat(3) { h.port.finishCurrent() }
            assertEquals(AudioError.TRANSLATION_STOPPED, h.engine.state.value.error)
            // The person has done what the translation waited for.
            stopped = false
            h.engine.play()
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(AudioStatus.PLAYING, s.status)
            assertNull(s.error)
            assertEquals(3, s.index)
            assertEquals("montré 3", s.text)
            assertEquals(listOf(3, 4, 5), h.port.queuedIndices)
            assertEquals(listOf(0, 1, 2, 3, 3, 4, 5), source.asked)
            // Let go once, when it stopped: the same source serves the request that is played again.
            assertEquals(1, source.released)
        }

    @Test
    fun `a jump outside the queue after a stop asks the source there and goes on`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { index, _ -> if (index in 3..9) SpeechAnswer.Stop else FakeSource.said(index) }
            h.engine.start(request(items(40), source = source))
            advanceUntilIdle()
            assertEquals(listOf(0, 1, 2), h.port.queuedIndices)
            h.engine.seekTo(20)
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(AudioStatus.PLAYING, s.status)
            assertNull(s.error)
            assertEquals(20, s.index)
            assertEquals("montré 20", s.text)
            assertEquals(20, h.port.queuedIndices.first())
        }

    @Test
    fun `a source that fails is a stop, not a crash`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { _, _ -> throw IllegalStateException("the translator broke") }
            h.engine.start(request(items(3), source = source))
            advanceUntilIdle()
            assertEquals(AudioStatus.ERROR, h.engine.state.value.status)
            assertEquals(AudioError.TRANSLATION_STOPPED, h.engine.state.value.error)
        }

    @Test
    fun `a source that runs out of its own time is a stop, and the player does not wait for ever`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { _, _ -> withTimeout(1_000) { CompletableDeferred<SpeechAnswer>().await() } }
            h.engine.start(request(items(3), source = source))
            advanceUntilIdle()
            assertEquals(AudioStatus.ERROR, h.engine.state.value.status)
            assertEquals(AudioError.TRANSLATION_STOPPED, h.engine.state.value.error)
        }

    @Test
    fun `back and forward do not ask the source for sentences that are not made`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(40), start = 20, source = source))
            advanceUntilIdle()
            assertEquals((20..35).toList(), source.asked)
            // Nothing before the start is made: each sentence of 100 characters is taken for 6,5 s, so 30 s are five sentences.
            h.engine.rewind(30)
            advanceUntilIdle()
            assertEquals(15, h.engine.state.value.index)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            // The source was asked from where the jump landed, and for nothing before it.
            assertEquals(15, source.asked.drop(16).min())
            assertEquals((20..35).toList() + (15..30).toList(), source.asked)
        }

    @Test
    fun `a request that ends lets go of its source`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(2), source = source))
            advanceUntilIdle()
            assertEquals(0, source.released)
            repeat(2) { h.port.finishCurrent() }
            assertEquals(AudioStatus.ENDED, h.engine.state.value.status)
            assertTrue(h.engine.state.value.translated)
            assertEquals(1, source.released)
        }

    @Test
    fun `a request that is stopped lets go of its source`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(5), source = source))
            advanceUntilIdle()
            h.engine.stop()
            advanceUntilIdle()
            assertEquals(1, source.released)
            assertFalse(h.engine.state.value.translated)
        }

    @Test
    fun `a request that is replaced lets go of its source`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(5), source = source))
            advanceUntilIdle()
            h.engine.start(request(items(5), id = "other"))
            advanceUntilIdle()
            assertEquals(1, source.released)
            assertFalse(h.engine.state.value.translated)
            assertNull(h.engine.state.value.text)
        }

    @Test
    fun `a request replaced while its source waits never speaks for it`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            val gate = CompletableDeferred<Unit>()
            source.answer = { index, _ ->
                gate.await()
                FakeSource.said(index)
            }
            h.engine.start(request(items(5), source = source))
            advanceUntilIdle()
            assertEquals(AudioStatus.PREPARING, h.engine.state.value.status)
            h.engine.start(request(items(5), id = "other"))
            advanceUntilIdle()
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals("other", h.engine.state.value.documentId)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertTrue(h.synth.texts.none { it.startsWith("dit ") })
            assertEquals(listOf(0), source.asked)
        }

    // ---- a source of text that says what the skim puts forward -------------------------------------------------------------

    @Test
    fun `an item the source leaves as it is is said as the request holds it, and the screen is given no text`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { index, _ -> if (index == 1) SpeechAnswer.AsIs else FakeSource.said(index) }
            val list = items(3)
            h.engine.start(request(list, source = source))
            advanceUntilIdle()
            assertEquals(list[1].text, h.synth.texts[1])
            h.port.finishCurrent()
            assertEquals(1, h.engine.state.value.index)
            assertNull(h.engine.state.value.text)
            assertEquals(list[1].sentence, h.engine.state.value.sentence)
            h.port.finishCurrent()
            assertEquals("montré 2", h.engine.state.value.text)
        }

    @Test
    fun `a source that says another sentence of the block than the item names moves the highlight to it`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            source.answer = { index, _ -> if (index == 0) SpeechAnswer.Say("dit une autre phrase du paragraphe", "montré autre", sentence = 7) else FakeSource.said(index) }
            h.engine.start(request(items(3), source = source))
            advanceUntilIdle()
            val s = h.engine.state.value
            assertEquals(0, s.block)
            assertEquals(7, s.sentence)
            assertEquals("montré autre", s.text)
            h.port.finishCurrent()
            // The next item says the sentence it names.
            assertEquals(1, h.engine.state.value.sentence)
        }

    @Test
    fun `a source that does not translate leaves the state untranslated, and the request cannot be prepared whole`() =
        runTest {
            val h = harness()
            val source = FakeSource(translates = false)
            h.engine.start(request(items(40), source = source))
            advanceUntilIdle()
            assertFalse(h.engine.state.value.translated)
            assertFalse(h.engine.state.value.preparable)
            h.engine.prepareAll()
            advanceUntilIdle()
            assertEquals((0..15).toList(), source.asked)
        }

    @Test
    fun `a request without a source can be prepared whole`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(5)))
            advanceUntilIdle()
            assertTrue(h.engine.state.value.preparable)
        }

    @Test
    fun `refresh ahead asks again for what is made but not said, and leaves the sentence being spoken alone`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            h.engine.start(request(items(40), source = source))
            advanceUntilIdle()
            assertEquals((0..15).toList(), h.port.queuedIndices)
            val clears = h.port.log.count { it == "clear" }
            // What the source gives has changed.
            source.answer = { index, _ -> SpeechAnswer.Say("redit %03d".format(index) + "z".repeat(91), "remontré $index") }
            h.engine.refreshAhead()
            advanceUntilIdle()
            assertEquals((0..15).toList() + (1..15).toList(), source.asked)
            assertEquals((0..15).toList(), h.port.queuedIndices)
            assertTrue("truncate 0" in h.port.log)
            // The player was not emptied: the sentence being spoken went on.
            assertEquals(clears, h.port.log.count { it == "clear" })
            val s = h.engine.state.value
            assertEquals(AudioStatus.PLAYING, s.status)
            assertEquals(0, s.index)
            assertEquals("montré 0", s.text)
            assertEquals(16, s.preparedItems)
            h.port.finishCurrent()
            assertEquals("remontré 1", h.engine.state.value.text)
            assertTrue(h.synth.texts.drop(16).all { it.startsWith("redit ") })
        }

    @Test
    fun `refresh ahead before the first sentence is made asks for it again`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            val gate = CompletableDeferred<Unit>()
            var held = true
            source.answer = { index, _ ->
                if (held) gate.await()
                FakeSource.said(index)
            }
            h.engine.start(request(items(3), source = source))
            advanceUntilIdle()
            assertEquals(AudioStatus.PREPARING, h.engine.state.value.status)
            held = false
            h.engine.refreshAhead()
            advanceUntilIdle()
            assertEquals(listOf(0, 0, 1, 2), source.asked)
            assertEquals(AudioStatus.PLAYING, h.engine.state.value.status)
            assertEquals(listOf(0, 1, 2), h.port.queuedIndices)
        }

    @Test
    fun `refresh ahead after the source stopped asks it again, and the voice goes on if it can`() =
        runTest {
            val h = harness()
            val source = FakeSource()
            var stopped = true
            source.answer = { index, _ -> if (stopped && index >= 2) SpeechAnswer.Stop else FakeSource.said(index) }
            h.engine.start(request(items(5), source = source))
            advanceUntilIdle()
            assertEquals(listOf(0, 1), h.port.queuedIndices)
            stopped = false
            h.engine.refreshAhead()
            advanceUntilIdle()
            assertEquals(listOf(0, 1, 2, 3, 4), h.port.queuedIndices)
            repeat(4) { h.port.finishCurrent() }
            assertEquals(4, h.engine.state.value.index)
            assertNull(h.engine.state.value.error)
        }

    @Test
    fun `refresh ahead does nothing for a request without a source`() =
        runTest {
            val h = harness()
            h.engine.start(request(items(5)))
            advanceUntilIdle()
            val made = h.synth.texts.size
            h.engine.refreshAhead()
            advanceUntilIdle()
            assertEquals(made, h.synth.texts.size)
            assertTrue(h.port.log.none { it.startsWith("truncate") })
            assertEquals(listOf(0, 1, 2, 3, 4), h.port.queuedIndices)
        }
}
