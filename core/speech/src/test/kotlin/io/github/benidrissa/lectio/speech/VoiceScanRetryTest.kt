package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.speech.audio.AudioCache
import io.github.benidrissa.lectio.speech.embedded.DownloadResult
import io.github.benidrissa.lectio.speech.catalog.ModelPackage
import io.github.benidrissa.lectio.speech.embedded.ModelStore
import io.github.benidrissa.lectio.speech.embedded.NetworkMonitor
import io.github.benidrissa.lectio.speech.embedded.PackageDownloader
import io.github.benidrissa.lectio.speech.system.EngineSummary
import io.github.benidrissa.lectio.speech.system.ScanResult
import io.github.benidrissa.lectio.speech.system.SystemVoiceCandidate
import io.github.benidrissa.lectio.speech.system.SystemVoicePolicy
import io.github.benidrissa.lectio.speech.system.SystemVoiceScanner
import io.github.benidrissa.lectio.speech.system.over
import io.github.benidrissa.lectio.speech.voices.BenchmarkStore
import io.github.benidrissa.lectio.speech.voices.SamplePlayer
import io.github.benidrissa.lectio.speech.voices.SystemSettingsOpener
import io.github.benidrissa.lectio.speech.voices.VoiceRepositoryImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A look at the phone's engines that could not see the voices (the speech service or an engine did not answer in time, or the
 * look failed) must not be trusted for ever: the voices would stay hidden until the app is restarted. The next question looks
 * again, 20 seconds after a first failure and twice as long after each further one in a row. The new look is made in the
 * background: the question that finds the look stale is answered at once with what is known, the next one sees the new look.
 * An engine that does not answer in a look keeps the voices it had.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceScanRetryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val google = SystemVoicePolicy.GOOGLE_ENGINE
    private val frenchId = "sys:$google:fr-fr-x-vlf-local"
    private val secondNanos = 1_000_000_000L

    /** The speech service of the phone did not answer. */
    private val noAnswer = ScanResult(emptyList(), emptyList(), incomplete = true)

    /** The engine is listed, but it did not answer when its voices were asked for. */
    private val silentEngine =
        ScanResult(listOf(EngineSummary(google, "Services vocaux Google")), emptyList(), incomplete = true, silentEngines = setOf(google))

    /** A phone that truly has no speech engine: the look is complete. */
    private val noEngineAtAll = ScanResult(emptyList(), emptyList())
    private val healthy =
        ScanResult(
            listOf(EngineSummary(google, "Services vocaux Google")),
            listOf(SystemVoiceCandidate(google, "Services vocaux Google", "fr-fr-x-vlf-local", "fr-FR", 400, false, false)),
        )

    /**
     * Answers the given results one after the other (the last one is repeated); a [Throwable] is thrown, and a
     * [CompletableDeferred] is waited for.
     */
    private class ScriptedScanner(private val answers: List<Any>) : SystemVoiceScanner {
        var scans = 0

        override suspend fun scan(): ScanResult {
            val answer = answers[minOf(scans, answers.lastIndex)]
            scans++
            if (answer is Throwable) throw answer
            if (answer is CompletableDeferred<*>) return answer.await() as ScanResult
            return answer as ScanResult
        }
    }

    private object NoDownloads : PackageDownloader {
        override suspend fun download(pack: ModelPackage, allowMetered: Boolean, onProgress: (Float) -> Unit): DownloadResult =
            DownloadResult.Success
    }

    private class NoSamples : SamplePlayer {
        override suspend fun play(file: File) = Unit

        override fun stop() = Unit
    }

    private class NoBenchmarks : BenchmarkStore {
        override fun all(): Map<String, Float> = emptyMap()

        override fun put(voiceId: String, realTimeFactor: Float) = Unit

        override fun remove(voiceId: String) = Unit
    }

    private class NoOpener : SystemSettingsOpener {
        override fun openVoiceSettings(enginePackage: String?) = Unit
    }

    private class OnlineNetwork : NetworkMonitor {
        override fun isUnmetered() = true

        override fun isOnline() = true
    }

    private inner class Harness(private val scope: TestScope, vararg answers: Any) {
        val scanner = ScriptedScanner(answers.toList())

        /** The clock of the repository: it only moves when the test says so. */
        var now = 5 * secondNanos

        val settings = FakeSettings(AppSettings(selectedVoices = mapOf("fr" to frenchId), validatedVoices = setOf(frenchId)))
        private val engineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scope.testScheduler))
        val repo =
            VoiceRepositoryImpl(
                scope = engineScope,
                texts = FakeTexts,
                settings = settings,
                scanner = scanner,
                store = ModelStore(File(temp.root, "voices")),
                downloader = NoDownloads,
                synthesiser = FakeSynthesiser(),
                cache = AudioCache(File(temp.root, "cache")),
                benchmarks = NoBenchmarks(),
                samples = NoSamples(),
                network = OnlineNetwork(),
                settingsOpener = NoOpener(),
                workDir = File(temp.root, "work"),
                io = StandardTestDispatcher(scope.testScheduler),
                scanClock = { now },
            )

        fun advanceSeconds(seconds: Long) {
            now += seconds * secondNanos
        }

        /** Lets the look that a stale question started in the background run as far as it can. */
        fun settle() = scope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun `a look that got no answer is repeated once 20 seconds have passed`() =
        runTest {
            val h = Harness(this, noAnswer, healthy)

            val first = h.repo.readiness("fr")
            assertTrue(first.availability != AudioAvailability.READY)
            assertTrue(first.chosenVoiceMissing)
            assertEquals(1, h.scanner.scans)

            h.advanceSeconds(19)
            val early = h.repo.readiness("fr")
            assertTrue(early.availability != AudioAvailability.READY)
            assertEquals(1, h.scanner.scans)

            // The question that finds the look stale is answered with what is known; the new look is made after it.
            h.advanceSeconds(1)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(2, h.scanner.scans)
            val later = h.repo.readiness("fr")
            assertEquals(AudioAvailability.READY, later.availability)
            assertEquals("fr", later.language)
            assertEquals(listOf("fr"), later.chosenLanguages)
            assertFalse(later.chosenVoiceMissing)
            assertEquals(2, h.scanner.scans)
        }

    @Test
    fun `a healthy look is never repeated however much time passes`() =
        runTest {
            val h = Harness(this, healthy)

            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            repeat(3) {
                h.advanceSeconds(3_600)
                assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
                assertEquals(AudioAvailability.READY, h.repo.availability("und"))
            }
            assertEquals(1, h.scanner.scans)
        }

    @Test
    fun `a scanner that throws is treated like one that finds nothing`() =
        runTest {
            val h = Harness(this, IllegalStateException("the engine did not answer"), healthy)

            val first = h.repo.readiness("fr")
            assertTrue(first.availability != AudioAvailability.READY)
            assertEquals(1, h.scanner.scans)

            h.advanceSeconds(10)
            assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
            assertEquals(1, h.scanner.scans)

            h.advanceSeconds(10)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(2, h.scanner.scans)
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            assertEquals(2, h.scanner.scans)
        }

    @Test
    fun `an engine that is listed but did not answer is asked again`() =
        runTest {
            val h = Harness(this, silentEngine, healthy)

            assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
            assertEquals(1, h.scanner.scans)

            h.advanceSeconds(19)
            assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
            assertEquals(1, h.scanner.scans)

            h.advanceSeconds(1)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(2, h.scanner.scans)
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            assertEquals(2, h.scanner.scans)
        }

    @Test
    fun `a complete look that found no engine at all is not repeated`() =
        runTest {
            val h = Harness(this, noEngineAtAll, healthy)

            assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
            repeat(3) {
                h.advanceSeconds(3_600)
                assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
                h.settle()
            }
            assertEquals(1, h.scanner.scans)
        }

    @Test
    fun `the wait doubles after each failure in a row and stops growing at 320 seconds`() =
        runTest {
            val h = Harness(this, noAnswer, noAnswer, noAnswer, noAnswer, noAnswer, noAnswer, noAnswer, healthy)

            h.repo.readiness("fr")
            var scans = 1
            for (wait in listOf(20L, 40L, 80L, 160L, 320L, 320L)) {
                h.advanceSeconds(wait - 1)
                h.repo.readiness("fr")
                h.settle()
                assertEquals("one second before $wait s", scans, h.scanner.scans)

                h.advanceSeconds(1)
                h.repo.readiness("fr")
                h.settle()
                scans++
                assertEquals("after $wait s", scans, h.scanner.scans)
                assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
            }

            h.advanceSeconds(320)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            assertEquals(scans + 1, h.scanner.scans)
        }

    @Test
    fun `after a look that worked the wait starts again at 20 seconds`() =
        runTest {
            val h = Harness(this, noAnswer, noAnswer, healthy, noAnswer, healthy)

            h.repo.readiness("fr")
            h.advanceSeconds(20)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(2, h.scanner.scans)
            h.advanceSeconds(40)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            assertEquals(3, h.scanner.scans)

            // The person opens the list of voices: the phone is looked at again, and this time it does not answer.
            h.repo.refresh()
            assertEquals(4, h.scanner.scans)
            h.advanceSeconds(19)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(4, h.scanner.scans)

            h.advanceSeconds(1)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(5, h.scanner.scans)
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
        }

    @Test
    fun `a question is answered at once while the phone is being looked at again`() =
        runTest {
            val release = CompletableDeferred<ScanResult>()
            val h = Harness(this, noAnswer, release, healthy)

            h.repo.readiness("fr")
            assertEquals(1, h.scanner.scans)

            // The look is stale: the second one starts, and waits for the engine.
            h.advanceSeconds(20)
            val during = h.repo.readiness("fr")
            assertTrue(during.availability != AudioAvailability.READY)
            h.settle()
            assertEquals(2, h.scanner.scans)

            // Both ways in return with what is known, and none starts a third look.
            val again = h.repo.readiness("fr")
            assertTrue(again.availability != AudioAvailability.READY)
            assertNull(h.repo.voiceForPlayback("fr"))
            assertEquals(2, h.scanner.scans)

            release.complete(healthy)
            h.settle()
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            assertEquals(frenchId, h.repo.voiceForPlayback("fr")?.id)
            assertEquals(2, h.scanner.scans)
        }

    @Test
    fun `an engine that is listed but silent keeps the voices it had`() =
        runTest {
            val h = Harness(this, healthy, silentEngine)

            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            h.repo.refresh()
            assertEquals(2, h.scanner.scans)

            val after = h.repo.readiness("fr")
            assertEquals(AudioAvailability.READY, after.availability)
            assertFalse(after.chosenVoiceMissing)
            assertEquals(frenchId, h.repo.voiceForPlayback("fr")?.id)

            // The look is still to be made again: the retry follows the look as it was.
            h.advanceSeconds(20)
            h.repo.readiness("fr")
            h.settle()
            assertEquals(3, h.scanner.scans)
        }

    @Test
    fun `a look that got no answer at all keeps the voices of the previous one`() =
        runTest {
            val h = Harness(this, healthy, noAnswer)

            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            h.repo.refresh()
            assertEquals(2, h.scanner.scans)

            val after = h.repo.readiness("fr")
            assertEquals(AudioAvailability.READY, after.availability)
            assertFalse(after.chosenVoiceMissing)
            assertEquals(frenchId, h.repo.voiceForPlayback("fr")?.id)
        }

    // ------------------------------------------------------------------------------------------------ ScanResult.over

    private val samsung = "com.samsung.SMT"
    private fun voiceOf(engine: String, name: String) = SystemVoiceCandidate(engine, engine, name, "fr-FR", 400, false, false)
    private val googleFrench = voiceOf(google, "fr-fr-x-vlf-local")
    private val samsungFrench = voiceOf(samsung, "fr-FR-smtf00")
    private val bothEngines = listOf(EngineSummary(google, "Google"), EngineSummary(samsung, "Samsung"))
    private val previous = ScanResult(bothEngines, listOf(googleFrench, samsungFrench))

    @Test
    fun `over keeps the voices of an engine that was silent`() {
        val look = ScanResult(bothEngines, listOf(googleFrench), incomplete = true, silentEngines = setOf(samsung))
        val merged = look.over(previous)
        assertEquals(listOf(googleFrench, samsungFrench), merged.candidates)
        assertTrue(merged.incomplete)
        assertEquals(bothEngines, merged.engines)
    }

    @Test
    fun `over never lists a voice twice`() {
        val look = ScanResult(bothEngines, listOf(googleFrench, samsungFrench), incomplete = true, silentEngines = setOf(samsung))
        assertEquals(listOf(googleFrench, samsungFrench), look.over(previous).candidates)
    }

    @Test
    fun `over shows only the fresh voices of an engine that answered`() {
        val renamed = voiceOf(samsung, "fr-FR-smtf01")
        val look = ScanResult(bothEngines, listOf(renamed), incomplete = true, silentEngines = setOf(google))
        assertEquals(listOf(renamed, googleFrench), look.over(previous).candidates)
    }

    @Test
    fun `over drops the voices of an engine that is no longer listed`() {
        val vendor = "com.vendor.engine"
        val look =
            ScanResult(
                listOf(EngineSummary(google, "Google"), EngineSummary(vendor, "Vendeur")),
                listOf(googleFrench),
                incomplete = true,
                silentEngines = setOf(vendor),
            )
        assertEquals(listOf(googleFrench), look.over(previous).candidates)
    }

    @Test
    fun `over keeps everything when nothing answered`() {
        val merged = noAnswer.over(previous)
        assertEquals(previous.candidates, merged.candidates)
        assertEquals(previous.engines, merged.engines)
        assertTrue(merged.incomplete)
    }

    @Test
    fun `over leaves a complete look and a first look as they are`() {
        val complete = ScanResult(listOf(EngineSummary(google, "Google")), listOf(googleFrench))
        assertSame(complete, complete.over(previous))
        assertSame(noAnswer, noAnswer.over(null))
        val partial = ScanResult(bothEngines, listOf(googleFrench), incomplete = true, silentEngines = setOf(samsung))
        assertSame(partial, partial.over(null))
    }
}
