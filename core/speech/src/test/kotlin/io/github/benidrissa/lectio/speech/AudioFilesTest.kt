package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.speech.audio.AudioCache
import io.github.benidrissa.lectio.speech.audio.ClipProvider
import io.github.benidrissa.lectio.speech.audio.CueSound
import io.github.benidrissa.lectio.speech.audio.SleepTimer
import io.github.benidrissa.lectio.speech.audio.SynthesisException
import io.github.benidrissa.lectio.speech.audio.TextChunker
import io.github.benidrissa.lectio.speech.audio.Timeline
import io.github.benidrissa.lectio.speech.audio.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WavTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a written file reads back with its format and duration`() {
        val f = temp.newFile("a.wav")
        Wav.writePcm16(f, floatArrayOf(0f, 0.5f, -0.5f, 1f, -1f, 2f), 24_000)
        val info = Wav.parse(f)
        assertNotNull(info)
        assertEquals(24_000, info?.sampleRate)
        assertEquals(1, info?.channels)
        assertEquals(16, info?.bitsPerSample)
        assertEquals(12L, info?.dataLength)
        assertEquals(44L, info?.dataOffset)
        assertEquals(44L + 12L, f.length())
    }

    /** A 32-bit float WAV laid out like the clips of the Pocket voices: fmt, then "fact" and "PEAK" chunks before the data. */
    private fun floatWav(f: File, samples: FloatArray, rate: Int) {
        val b = java.nio.ByteBuffer.allocate(12 + 24 + 12 + 24 + 8 + samples.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(b.capacity() - 8).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(3).putShort(1).putInt(rate).putInt(rate * 4).putShort(4).putShort(32)
        b.put("fact".toByteArray()).putInt(4).putInt(samples.size)
        b.put("PEAK".toByteArray()).putInt(16).putInt(1).putInt(0).putFloat(1f).putInt(0)
        b.put("data".toByteArray()).putInt(samples.size * 4)
        for (x in samples) b.putFloat(x)
        f.writeBytes(b.array())
    }

    @Test
    fun `a 32-bit float file is read back, past the chunks before its data`() {
        val f = temp.newFile("clip.wav")
        floatWav(f, floatArrayOf(0f, 0.25f, -0.5f, 1.5f), 24_000)
        val read = Wav.readSamples(f)
        assertNotNull(read)
        assertEquals(24_000, read!!.sampleRate)
        assertEquals(listOf(0f, 0.25f, -0.5f, 1f), read.samples.toList())
    }

    @Test
    fun `a 16-bit file is read back as floats`() {
        val f = temp.newFile("b.wav")
        Wav.writePcm16(f, floatArrayOf(0f, 0.5f, -1f), 22_050)
        val read = Wav.readSamples(f)!!
        assertEquals(22_050, read.sampleRate)
        assertEquals(0f, read.samples[0], 0f)
        assertEquals(0.5f, read.samples[1], 0.001f)
        assertEquals(-1f, read.samples[2], 0.001f)
    }

    @Test
    fun `what is not a readable WAV gives null`() {
        val f = temp.newFile("junk.wav")
        f.writeText("not a wave")
        assertNull(Wav.readSamples(f))
        assertNull(Wav.readSamples(File(temp.root, "absent.wav")))
    }

    @Test
    fun `samples are clipped and scaled to 16 bits`() {
        val f = temp.newFile("b.wav")
        Wav.writePcm16(f, floatArrayOf(0.5f, -2f, 2f), 22_050)
        val bytes = f.readBytes()
        fun sample(i: Int) = ((bytes[44 + 2 * i + 1].toInt() shl 8) or (bytes[44 + 2 * i].toInt() and 0xFF)).toShort().toInt()
        assertEquals(16384, sample(0))
        assertEquals(-32767, sample(1))
        assertEquals(32767, sample(2))
    }

    @Test
    fun `one second at the rate lasts one second`() {
        val f = temp.newFile("c.wav")
        Wav.writePcm16(f, ShortArray(22_050), 22_050)
        assertEquals(1000L, Wav.durationMs(f))
    }

    @Test
    fun `silence is appended and the header follows`() {
        val f = temp.newFile("d.wav")
        Wav.writePcm16(f, ShortArray(22_050), 22_050)
        assertTrue(Wav.appendSilence(f, 500))
        assertEquals(1500L, Wav.durationMs(f))
        val bytes = f.readBytes()
        val riff = (bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8) or ((bytes[6].toInt() and 0xFF) shl 16) or ((bytes[7].toInt() and 0xFF) shl 24)
        assertEquals(f.length() - 8, riff.toLong())
        // The padding is silence.
        assertTrue(bytes.drop(44 + 44_100).all { it.toInt() == 0 })
    }

    @Test
    fun `a file with an odd format is left alone`() {
        val f = temp.newFile("e.txt")
        f.writeText("not a wave file at all, but longer than a header would be")
        assertNull(Wav.parse(f))
        assertFalse(Wav.appendSilence(f, 100))
        assertEquals("not a wave file at all, but longer than a header would be", f.readText())
    }

    @Test
    fun `a streamed header that was never patched runs to the end of the file`() {
        val f = temp.newFile("f.wav")
        Wav.writePcm16(f, ShortArray(22_050), 22_050)
        val bytes = f.readBytes()
        // Data size 0 and RIFF size 0, as some engines leave them.
        for (i in 4..7) bytes[i] = 0
        for (i in 40..43) bytes[i] = 0
        f.writeBytes(bytes)
        assertEquals(1000L, Wav.durationMs(f))
    }

    @Test
    fun `files of one format are joined`() {
        val a = temp.newFile("g1.wav")
        val b = temp.newFile("g2.wav")
        Wav.writePcm16(a, ShortArray(11_025) { 1 }, 22_050)
        Wav.writePcm16(b, ShortArray(22_050) { 2 }, 22_050)
        val out = File(temp.root, "g.wav")
        assertTrue(Wav.concatenate(listOf(a, b), out))
        assertEquals(1500L, Wav.durationMs(out))
    }

    @Test
    fun `files of different formats are not joined`() {
        val a = temp.newFile("h1.wav")
        val b = temp.newFile("h2.wav")
        Wav.writePcm16(a, ShortArray(100), 22_050)
        Wav.writePcm16(b, ShortArray(100), 24_000)
        assertFalse(Wav.concatenate(listOf(a, b), File(temp.root, "h.wav")))
    }
}

class CueSoundTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `the cue lasts about 350 ms, is soft and starts and ends in silence`() {
        val samples = CueSound.samples()
        assertEquals(350.0, samples.size * 1000.0 / CueSound.SAMPLE_RATE, 1.0)
        assertTrue("soft", samples.maxOf { kotlin.math.abs(it.toInt()) } < 0.3 * 32767)
        assertTrue("loud enough to hear", samples.maxOf { kotlin.math.abs(it.toInt()) } > 0.1 * 32767)
        assertTrue("fade in", kotlin.math.abs(samples.first().toInt()) < 300)
        assertTrue("fade out", kotlin.math.abs(samples.last().toInt()) < 300)
    }

    @Test
    fun `the cue is a playable file`() {
        val f = File(temp.root, "cue.wav")
        CueSound.write(f)
        val d = Wav.durationMs(f)
        assertNotNull(d)
        assertEquals(350.0, d!!.toDouble(), 2.0)
    }
}

class AudioCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun cache(max: Long = 1_000_000L) = AudioCache(File(temp.root, "audio"), max)

    private fun put(c: AudioCache, doc: String, name: String, bytes: Int, age: Long): File {
        val f = File(c.documentDir(doc), name)
        f.parentFile?.mkdirs()
        f.writeBytes(ByteArray(bytes))
        f.setLastModified(System.currentTimeMillis() - age)
        return f
    }

    @Test
    fun `files live under cache audio document id and are named by a hash of voice and text`() {
        val c = cache()
        val f = c.fileFor("doc-1", "voice-a", SpeechKind.TEXT, "Bonjour.")
        assertEquals(File(temp.root, "audio/doc-1"), f.parentFile)
        assertTrue(f.name.matches(Regex("[0-9a-f]{8}_[0-9a-f]{16}\\.wav")))
        // Same input, same file.
        assertEquals(f, c.fileFor("doc-1", "voice-a", SpeechKind.TEXT, "Bonjour."))
    }

    @Test
    fun `another voice, another text or another kind gives another file`() {
        val c = cache()
        val base = c.fileFor("d", "voice-a", SpeechKind.TEXT, "Bonjour.")
        assertNotEquals(base, c.fileFor("d", "voice-b", SpeechKind.TEXT, "Bonjour."))
        assertNotEquals(base, c.fileFor("d", "voice-a", SpeechKind.TEXT, "Bonsoir."))
        assertNotEquals(base, c.fileFor("d", "voice-a", SpeechKind.HEADING, "Bonjour."))
        assertEquals(AudioCache.voiceKey("voice-a"), base.name.substringBefore('_'))
    }

    @Test
    fun `a document id cannot climb out of the cache`() {
        val c = cache()
        for (evil in listOf("..", "../x", "a/b", "", ".")) {
            val dir = c.documentDir(evil).canonicalFile
            assertTrue(evil, dir.path.startsWith(File(temp.root, "audio").canonicalPath + File.separator))
        }
        assertEquals("doc-1_a.b", AudioCache.safeName("doc-1_a.b"))
    }

    @Test
    fun `trimming deletes the least recently used files first`() {
        val c = cache(max = 1_000)
        val old = put(c, "d1", "old.wav", 400, age = 10_000)
        val mid = put(c, "d2", "mid.wav", 400, age = 5_000)
        val fresh = put(c, "d2", "fresh.wav", 400, age = 1_000)
        val used = c.trim()
        assertFalse(old.exists())
        assertTrue(mid.exists())
        assertTrue(fresh.exists())
        assertEquals(800L, used)
        assertEquals(800L, c.totalBytes())
    }

    @Test
    fun `trimming keeps what is protected, even over the limit`() {
        val c = cache(max = 500)
        val a = put(c, "d", "a.wav", 400, age = 10_000)
        val b = put(c, "d", "b.wav", 400, age = 5_000)
        val used = c.trim(protect = setOf(a, b))
        assertTrue(a.exists() && b.exists())
        assertEquals(800L, used)
    }

    @Test
    fun `trimming leaves room for the next sentence`() {
        val c = cache(max = 1_000)
        val a = put(c, "d", "a.wav", 400, age = 10_000)
        val b = put(c, "d", "b.wav", 400, age = 5_000)
        c.trim(reserve = 300)
        assertFalse(a.exists())
        assertTrue(b.exists())
    }

    @Test
    fun `old half-written files are swept`() {
        val c = cache(max = 10_000)
        val stale = put(c, "d", "x.wav.tmp", 100, age = 2 * 60 * 60 * 1000L)
        val recent = put(c, "d", "y.wav.tmp", 100, age = 1_000)
        c.trim()
        assertFalse(stale.exists())
        assertTrue(recent.exists())
    }

    @Test
    fun `a voice's files are deleted in every document`() {
        val c = cache()
        val fa = c.fileFor("d1", "voice-a", SpeechKind.TEXT, "un")
        val fb = c.fileFor("d2", "voice-a", SpeechKind.TEXT, "deux")
        val other = c.fileFor("d1", "voice-b", SpeechKind.TEXT, "un")
        for (f in listOf(fa, fb, other)) {
            f.parentFile?.mkdirs()
            f.writeBytes(ByteArray(10))
        }
        assertEquals(2, c.deleteVoice("voice-a"))
        assertFalse(fa.exists() || fb.exists())
        assertTrue(other.exists())
    }

    @Test
    fun `deleting a document removes its directory`() {
        val c = cache()
        val f = c.fileFor("d1", "v", SpeechKind.TEXT, "un")
        f.parentFile?.mkdirs()
        f.writeBytes(ByteArray(10))
        c.deleteDocument("d1")
        assertFalse(c.documentDir("d1").exists())
    }

    @Test
    fun `committing a file counts it in the total`() {
        val c = cache()
        assertEquals(0L, c.totalBytes())
        val target = c.fileFor("d", "v", SpeechKind.TEXT, "un")
        val tmp = c.tempFor(target)
        tmp.parentFile?.mkdirs()
        tmp.writeBytes(ByteArray(123))
        assertTrue(c.commit(tmp, target))
        assertEquals(123L, c.totalBytes())
        assertFalse(tmp.exists())
    }
}

class TimelineTest {
    private val two: suspend (Int) -> Long = { 2_000L }

    @Test
    fun `back finds the latest sentence that began at least that long ago`() =
        runTest {
            assertEquals(2, Timeline.backTarget(5, 500, 5_000, two))
            assertEquals(0, Timeline.backTarget(5, 500, 10_000, two))
        }

    @Test
    fun `back from deep inside a long sentence is the same sentence`() =
        runTest {
            assertEquals(5, Timeline.backTarget(5, 12_000, 10_000, two))
        }

    @Test
    fun `back stops at the first sentence`() =
        runTest {
            assertEquals(0, Timeline.backTarget(2, 0, 30_000, two))
            assertEquals(0, Timeline.backTarget(0, 0, 10_000, two))
        }

    @Test
    fun `back uses the real durations of the sentences`() =
        runTest {
            val durations = listOf(1_000L, 4_000L, 2_500L, 3_000L)
            // At the start of #3: #2 began 2.5 s ago, #1 began 4.5 s ago.
            assertEquals(1, Timeline.backTarget(3, 0, 4_000, { durations[it] }))
        }

    @Test
    fun `forward finds the first sentence that starts at least that far ahead`() =
        runTest {
            assertEquals(11, Timeline.forwardTarget(5, 500, 10_000, 39, two))
            assertEquals(6, Timeline.forwardTarget(5, 500, 1_000, 39, two))
        }

    @Test
    fun `forward stops at the last sentence`() =
        runTest {
            assertEquals(5, Timeline.forwardTarget(0, 0, 60_000, 5, two))
            assertEquals(5, Timeline.forwardTarget(5, 0, 10_000, 5, two))
        }

    @Test
    fun `durations are asked only as far as needed`() =
        runTest {
            val asked = mutableListOf<Int>()
            Timeline.backTarget(10, 0, 5_000) { asked += it; 2_000L }
            assertEquals(listOf(9, 8, 7), asked)
        }
}

class SleepTimerTest {
    @Test
    fun `the timer ends after the minutes and is due then`() {
        var now = 1_000L
        val t = SleepTimer { now }
        assertNull(t.endsAt)
        assertFalse(t.isDue())
        assertEquals(1_000L + 15 * 60_000L, t.start(15))
        assertEquals(15 * 60_000L, t.remainingMs())
        now += 14 * 60_000L
        assertFalse(t.isDue())
        now += 60_000L
        assertTrue(t.isDue())
        assertEquals(0L, t.remainingMs())
    }

    @Test
    fun `null cancels`() {
        val t = SleepTimer { 0L }
        t.start(5)
        t.cancel()
        assertNull(t.endsAt)
        assertNull(t.remainingMs())
        assertFalse(t.isDue())
    }
}

class TextChunkerTest {
    @Test
    fun `a short text is one piece`() {
        assertEquals(listOf("Bonjour."), TextChunker.split("  Bonjour. ", 100))
        assertTrue(TextChunker.split("   ", 100).isEmpty())
    }

    @Test
    fun `a long text is cut at sentence ends, and every piece fits`() {
        val text = (1..30).joinToString(" ") { "Phrase numéro $it du texte." }
        val pieces = TextChunker.split(text, 120)
        assertTrue(pieces.size > 1)
        assertTrue(pieces.all { it.length <= 120 })
        assertTrue(pieces.dropLast(1).all { it.endsWith(".") })
        assertEquals(text.replace(" ", ""), pieces.joinToString("").replace(" ", ""))
    }

    @Test
    fun `a text with no punctuation is cut at spaces, and one with no spaces is cut anywhere`() {
        val words = (1..80).joinToString(" ") { "mot$it" }
        val pieces = TextChunker.split(words, 100)
        assertTrue(pieces.all { it.length <= 100 && !it.endsWith(" ") })
        assertEquals(words.replace(" ", ""), pieces.joinToString("").replace(" ", ""))
        val solid = "x".repeat(450)
        assertEquals(solid, TextChunker.split(solid, 100).joinToString(""))
    }
}

class ClipProviderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val voice = testVoice()
    private val embedded = testVoice(id = "kokoro-fr-ff_siwis", engine = VoiceEngine.EMBEDDED)

    private fun provider(synth: FakeSynthesiser, free: Long = Long.MAX_VALUE) =
        ClipProvider(AudioCache(File(temp.root, "audio")), synth, freeBytes = { free }, io = Dispatchers.Unconfined)

    private fun item(text: String, kind: SpeechKind = SpeechKind.TEXT) = SpeechItem(0, 0, text, kind)

    @Test
    fun `a sentence is generated once and then read from the cache`() =
        runTest {
            val synth = FakeSynthesiser()
            val p = provider(synth)
            val first = p.clip("d", voice, item("x".repeat(100)))
            val second = p.clip("d", voice, item("x".repeat(100)))
            assertEquals(1, synth.texts.size)
            assertEquals(first.file, second.file)
            assertEquals(2_000L, first.durationMs) // 1.9 s of voice and 100 ms of pause
        }

    @Test
    fun `the same sentence with another voice is generated again`() =
        runTest {
            val synth = FakeSynthesiser()
            val p = provider(synth)
            p.clip("d", voice, item("x".repeat(100)))
            p.clip("d", embedded, item("x".repeat(100)))
            assertEquals(2, synth.texts.size)
        }

    @Test
    fun `a heading is followed by a longer pause than a sentence, an embedded voice by a longer one than the phone's`() =
        runTest {
            val synth = FakeSynthesiser()
            val p = provider(synth)
            val sentence = p.clip("d", voice, item("x".repeat(100)))
            val heading = p.clip("d", voice, item("x".repeat(100), SpeechKind.HEADING))
            val onModel = p.clip("d", embedded, item("x".repeat(100)))
            assertEquals(1_900L + 100, sentence.durationMs)
            assertEquals(1_900L + 700, heading.durationMs)
            assertEquals(1_900L + 220, onModel.durationMs)
        }

    @Test
    fun `a cue is made by the code without calling the voice, and shared by the document`() =
        runTest {
            val synth = FakeSynthesiser()
            val p = provider(synth)
            val cue = p.clip("d", voice, SpeechItem(0, -1, "", SpeechKind.SECTION_CUE))
            val again = p.clip("d", embedded, SpeechItem(1, -1, "", SpeechKind.SECTION_CUE))
            assertTrue(synth.texts.isEmpty())
            assertEquals(cue.file, again.file)
            assertEquals(350.0, cue.durationMs.toDouble(), 2.0)
        }

    @Test
    fun `an item with no text is a short silence`() =
        runTest {
            val synth = FakeSynthesiser()
            val clip = provider(synth).clip("d", voice, item("   "))
            assertTrue(synth.texts.isEmpty())
            assertTrue(clip.durationMs in 200L..600L)
        }

    @Test
    fun `an item with only punctuation is a short silence, not a failure of the whole request`() =
        runTest {
            val synth = FakeSynthesiser()
            synth.failWith = SynthesisException(AudioError.VOICE_FAILED, "no sound")
            for (text in listOf("—", "* * *", "(…)", "« »")) {
                val clip = provider(synth).clip("d", voice, item(text))
                assertTrue(clip.durationMs in 200L..600L)
            }
            assertTrue(synth.texts.isEmpty())
        }

    @Test
    fun `a voice that fails leaves nothing behind`() =
        runTest {
            val synth = FakeSynthesiser()
            synth.failWith = SynthesisException(AudioError.VOICE_FAILED, "boom")
            val cache = AudioCache(File(temp.root, "audio"))
            val p = ClipProvider(cache, synth, freeBytes = { Long.MAX_VALUE }, io = Dispatchers.Unconfined)
            try {
                p.clip("d", voice, item("x".repeat(100)))
                fail("should have failed")
            } catch (e: SynthesisException) {
                assertEquals(AudioError.VOICE_FAILED, e.error)
            }
            val left = cache.documentDir("d").listFiles().orEmpty()
            assertTrue(left.toString(), left.isEmpty())
        }

    @Test
    fun `a full disk is reported as STORAGE_FULL`() =
        runTest {
            val synth = FakeSynthesiser()
            try {
                provider(synth, free = 5_000_000L).clip("d", voice, item("x".repeat(100)))
                fail("should have failed")
            } catch (e: SynthesisException) {
                assertEquals(AudioError.STORAGE_FULL, e.error)
            }
            assertTrue(synth.texts.isEmpty())
        }

    @Test
    fun `a damaged cached file is made again`() =
        runTest {
            val synth = FakeSynthesiser()
            val cache = AudioCache(File(temp.root, "audio"))
            val p = ClipProvider(cache, synth, freeBytes = { Long.MAX_VALUE }, io = Dispatchers.Unconfined)
            val clip = p.clip("d", voice, item("x".repeat(100)))
            clip.file.writeText("garbage that is not a wave file, long enough to pass for a file")
            val again = p.clip("d", voice, item("x".repeat(100)))
            assertEquals(2, synth.texts.size)
            assertEquals(2_000L, again.durationMs)
        }
}
