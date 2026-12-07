package io.github.benidrissa.lectio.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A neural voice for real: the smallest French embedded voice of the catalogue is downloaded and benchmarked, which runs sherpa-onnx
 * on the device. Without a network the test skips itself.
 */
@RunWith(AndroidJUnit4::class)
class NeuralVoiceTest {
    private fun hasNetwork(): Boolean {
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    @Test
    fun theSmallestFrenchVoiceRunsFasterThanNothing() =
        runBlocking {
            val voices = realGraph.voices
            // The list of voices is only kept up to date while somebody observes it, as a screen does.
            val observing = launch { voices.voices.collect { } }
            voices.refresh()
            fun embeddedFrench(list: List<VoiceInfo>) = list.filter { it.engine == VoiceEngine.EMBEDDED && it.language == "fr" && it.sizeBytes != null }
            val candidates = withTimeoutOrNull(90_000L) { voices.voices.first { embeddedFrench(it).isNotEmpty() } }?.let(::embeddedFrench).orEmpty()
            if (candidates.isEmpty()) observing.cancel()
            assertTrue("No embedded French voice in the catalogue", candidates.isNotEmpty())
            val smallest = candidates.minBy { it.sizeBytes ?: Long.MAX_VALUE }
            fun current(): VoiceInfo? = voices.voices.value.firstOrNull { it.id == smallest.id }

            var downloadedHere = false
            try {
                if (current()?.status != VoiceStatus.READY) {
                    assumeTrue("No network to download the voice", hasNetwork())
                    voices.download(smallest.id, allowMetered = true)
                    downloadedHere = true
                    waitUntilReady(::current)
                }
                // The first benchmark loads the model and speaks a short sentence: this is sherpa-onnx running for real.
                val factor = withTimeout(5 * 60_000L) { voices.benchmark(smallest.id) }
                assertNotNull("benchmark() returned null: the neural voice did not run on this device", factor)
                assertTrue("A real-time factor is a positive number, it was $factor", (factor ?: 0f) > 0f)
            } finally {
                if (downloadedHere) runCatching { voices.delete(smallest.id) }
                observing.cancel()
            }
        }

    private suspend fun waitUntilReady(current: () -> VoiceInfo?) {
        val started = System.currentTimeMillis()
        var sawProgress = false
        while (System.currentTimeMillis() - started < DOWNLOAD_TIMEOUT_MS) {
            when (current()?.status) {
                VoiceStatus.READY -> return
                VoiceStatus.DOWNLOADING -> sawProgress = true
                VoiceStatus.NOT_DOWNLOADED -> {
                    // Back to "not downloaded" without ever downloading: the download could not start (no route to the server).
                    if (!sawProgress && System.currentTimeMillis() - started > 60_000) assumeTrue("The download did not start", false)
                    if (sawProgress) fail("The download stopped before the voice was ready")
                }
                else -> Unit
            }
            delay(1_000)
        }
        fail("The voice was not ready after ${DOWNLOAD_TIMEOUT_MS / 60_000} minutes")
    }

    private companion object {
        const val DOWNLOAD_TIMEOUT_MS = 12 * 60_000L
    }
}
