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
import io.github.benidrissa.lectio.speech.voices.BenchmarkStore
import io.github.benidrissa.lectio.speech.voices.SamplePlayer
import io.github.benidrissa.lectio.speech.voices.SystemSettingsOpener
import io.github.benidrissa.lectio.speech.voices.VoiceRepositoryImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A look at the phone's engines that could not see the voices (the speech service or an engine did not answer in time, or the
 * look failed) must not be trusted for ever: the voices would stay hidden until the app is restarted. The next question looks
 * again, 20 seconds after a first failure and twice as long after each further one in a row.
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
    private val silentEngine = ScanResult(listOf(EngineSummary(google, "Services vocaux Google")), emptyList(), incomplete = true)

    /** A phone that truly has no speech engine: the look is complete. */
    private val noEngineAtAll = ScanResult(emptyList(), emptyList())
    private val healthy =
        ScanResult(
            listOf(EngineSummary(google, "Services vocaux Google")),
            listOf(SystemVoiceCandidate(google, "Services vocaux Google", "fr-fr-x-vlf-local", "fr-FR", 400, false, false)),
        )

    /** Answers the given results one after the other (the last one is repeated); a [Throwable] is thrown. */
    private class ScriptedScanner(private val answers: List<Any>) : SystemVoiceScanner {
        var scans = 0

        override suspend fun scan(): ScanResult {
            val answer = answers[minOf(scans, answers.lastIndex)]
            scans++
            if (answer is Throwable) throw answer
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

    private inner class Harness(scope: TestScope, vararg answers: Any) {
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

            h.advanceSeconds(1)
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
                assertEquals("one second before $wait s", scans, h.scanner.scans)

                h.advanceSeconds(1)
                assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
                scans++
                assertEquals("after $wait s", scans, h.scanner.scans)
            }

            h.advanceSeconds(320)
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
            assertEquals(2, h.scanner.scans)
            h.advanceSeconds(40)
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            assertEquals(3, h.scanner.scans)

            // The person opens the list of voices: the phone is looked at again, and this time it does not answer.
            h.repo.refresh()
            assertEquals(4, h.scanner.scans)
            h.advanceSeconds(19)
            assertTrue(h.repo.readiness("fr").availability != AudioAvailability.READY)
            assertEquals(4, h.scanner.scans)

            h.advanceSeconds(1)
            assertEquals(AudioAvailability.READY, h.repo.readiness("fr").availability)
            assertEquals(5, h.scanner.scans)
        }
}
