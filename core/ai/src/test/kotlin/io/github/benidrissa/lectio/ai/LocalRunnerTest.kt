package io.github.benidrissa.lectio.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LocalRunnerTest {
    private val texts = AiTexts(ApplicationProvider.getApplicationContext())
    private val directory = Files.createTempDirectory("lectio-runner").toFile()
    private val model = File(directory, "model.litertlm")
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "test-worker").apply { isDaemon = true } }
    private val engines = FakeEngineFactory()

    @Before
    fun setUp() {
        model.writeBytes(modelBytes(2048))
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
        directory.deleteRecursively()
    }

    private fun runner(timeoutMillis: Long = 60_000) = LocalRunner({ engines }, executor.asCoroutineDispatcher(), texts, timeoutMillis)

    private fun failureOf(block: suspend () -> Unit): LlmException =
        runBlocking {
            try {
                block()
                throw AssertionError("expected an LlmException")
            } catch (e: LlmException) {
                e
            }
        }

    private val request = LlmRequest(system = "Réponds en français.", prompt = "Bonjour", maxOutputTokens = 300)

    @Test
    fun `the model is loaded on the first answer, kept for the next, and always used from the one worker thread`() {
        val runner = runner()
        assertEquals(0, engines.opens.get())

        runBlocking {
            assertEquals("Réponse du modèle.", runner.complete(model, null, request))
            runner.complete(model, null, request)
        }

        assertEquals(1, engines.opens.get())
        assertEquals(setOf("test-worker"), engines.threads.toSet())
        assertEquals(listOf(Triple<String?, String, Int>("Réponds en français.", "Bonjour", 300)), engines.requests.distinct())
    }

    @Test
    fun `the context size is handed to the engine`() {
        runBlocking { runner().complete(model, 4096, request) }
        assertEquals(4096, engines.contextTokens)
    }

    @Test
    fun `letting go frees the model and the next answer loads it again`() {
        val runner = runner()
        runBlocking {
            runner.complete(model, null, request)
            assertTrue(runner.unloadIfIdle())
            assertEquals(1, engines.closes.get())
            runner.complete(model, null, request)
        }
        assertEquals(2, engines.opens.get())
        assertEquals(setOf("test-worker"), engines.threads.toSet())
    }

    @Test
    fun `an answer in progress is not interrupted by a request to free memory`() {
        val runner = runner()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        engines.generateGate = {
            started.complete(Unit)
            release.await()
        }
        runBlocking {
            val answer = async(Dispatchers.Default) { runner.complete(model, null, request) }
            withTimeout(10_000) { started.await() }
            assertFalse(runner.unloadIfIdle())
            assertEquals(0, engines.closes.get())
            release.complete(Unit)
            withTimeout(10_000) { answer.await() }
            assertTrue(runner.unloadIfIdle())
            assertEquals(1, engines.closes.get())
        }
    }

    @Test
    fun `answers never overlap`() {
        val runner = runner()
        val inside = AtomicInteger()
        val most = AtomicInteger()
        engines.generateGate = {
            most.accumulateAndGet(inside.incrementAndGet()) { a, b -> maxOf(a, b) }
            delay(50)
            inside.decrementAndGet()
        }
        runBlocking {
            withTimeout(20_000) { List(4) { async(Dispatchers.Default) { runner.complete(model, null, request) } }.forEach { it.await() } }
        }
        assertEquals(1, most.get())
        assertEquals(1, engines.opens.get())
    }

    @Test
    fun `a replaced model file is loaded again`() {
        val runner = runner()
        runBlocking { runner.complete(model, null, request) }
        model.writeBytes(modelBytes(4096, seed = 3))
        runBlocking { runner.complete(model, null, request) }
        assertEquals(2, engines.opens.get())
        assertEquals(1, engines.closes.get())
    }

    @Test
    fun `a native library that does not load is reported once and remembered`() {
        engines.openFailure = UnsatisfiedLinkError("liblitertlm_jni.so not found")
        val runner = runner()
        val failure = failureOf { runner.complete(model, null, request) }
        assertEquals(LlmFailure.NOT_READY, failure.failure)
        assertEquals(texts.get(R.string.ai_error_local_engine), failure.message)
        assertTrue(runner.engineMissing)
    }

    @Test
    fun `a model that cannot be opened is a load failure, then it can be tried again`() {
        engines.openFailure = IllegalStateException("bad file")
        val runner = runner()
        val failure = failureOf { runner.complete(model, null, request) }
        assertEquals(LlmFailure.OTHER, failure.failure)
        assertEquals(texts.get(R.string.ai_error_local_load), failure.message)
        assertFalse(runner.engineMissing)

        engines.openFailure = null
        assertEquals("Réponse du modèle.", runBlocking { runner.complete(model, null, request) })
    }

    @Test
    fun `a failure while answering closes the engine and the next answer starts clean`() {
        val runner = runner()
        engines.generateFailure = IllegalStateException("native error")
        val failure = failureOf { runner.complete(model, null, request) }
        assertEquals(LlmFailure.OTHER, failure.failure)
        assertEquals("the model had loaded: this is not a load failure", texts.get(R.string.ai_error_local_reply), failure.message)
        assertEquals(1, engines.closes.get())

        engines.generateFailure = null
        runBlocking { runner.complete(model, null, request) }
        assertEquals(2, engines.opens.get())
    }

    @Test
    fun `running out of memory is told apart from other failures`() {
        val runner = runner()
        engines.generateFailure = OutOfMemoryError("Java heap")
        assertEquals(LlmFailure.OUT_OF_MEMORY, failureOf { runner.complete(model, null, request) }.failure)

        engines.generateFailure = RuntimeException("Failed: std::bad_alloc")
        val failure = failureOf { runner.complete(model, null, request) }
        assertEquals(LlmFailure.OUT_OF_MEMORY, failure.failure)
        assertEquals(texts.get(R.string.ai_error_local_oom), failure.message)

        engines.generateFailure = null
        engines.openFailure = RuntimeException("load", RuntimeException("mmap: Cannot allocate memory"))
        assertEquals(LlmFailure.OUT_OF_MEMORY, failureOf { runner.complete(model, null, request) }.failure)
    }

    @Test
    fun `a prompt too long for the engine's memory is refused before loading anything`() {
        val runner = runner()
        val long = request.copy(prompt = "mot ".repeat(2_000))
        val failure = failureOf { runner.complete(model, 2048, long) }
        assertEquals(LlmFailure.OTHER, failure.failure)
        assertEquals(texts.get(R.string.ai_error_local_too_long), failure.message)
        assertEquals(LlmDetail.TOO_LONG, failure.detail)
        assertEquals(0, engines.opens.get())

        // The same text fits a larger memory.
        assertEquals("Réponse du modèle.", runBlocking { runner.complete(model, 8192, long) })
    }

    @Test
    fun `an empty reply is an error and replies are trimmed`() {
        val runner = runner()
        engines.reply = { _, _ -> "   \n" }
        failureOf { runner.complete(model, null, request) }.also {
            assertEquals(texts.get(R.string.ai_error_local_empty), it.message)
            assertEquals(LlmDetail.EMPTY, it.detail)
        }
        engines.reply = { _, _ -> "  Bonjour.\n" }
        assertEquals("Bonjour.", runBlocking { runner.complete(model, null, request) })
    }

    @Test
    fun `the output cap is kept within what a phone can do`() {
        val runner = runner()
        runBlocking {
            runner.complete(model, null, request.copy(maxOutputTokens = 1))
            runner.complete(model, null, request.copy(maxOutputTokens = 1_000_000))
        }
        assertEquals(listOf(16, 4096), engines.requests.map { it.third })
    }

    @Test
    fun `an answer that never ends times out, and the engine is reloaded after it`() {
        val runner = runner(timeoutMillis = 300)
        engines.generateGate = { awaitCancellation() }
        val failure = failureOf { runner.complete(model, null, request) }
        assertEquals(LlmFailure.OTHER, failure.failure)
        assertEquals(texts.get(R.string.ai_error_local_timeout), failure.message)
        assertEquals(LlmDetail.TIMEOUT, failure.detail)
        assertEquals(1, engines.closes.get())

        engines.generateGate = null
        runBlocking { runner.complete(model, null, request) }
        assertEquals(2, engines.opens.get())
    }

    @Test
    fun `cancelling the caller stops the answer and leaves the engine usable`() {
        val runner = runner()
        val started = CompletableDeferred<Unit>()
        engines.generateGate = {
            started.complete(Unit)
            awaitCancellation()
        }
        runBlocking {
            val job = launch(Dispatchers.Default) { runner.complete(model, null, request) }
            withTimeout(10_000) { started.await() }
            job.cancel()
            withTimeout(5_000) { job.join() }
            assertTrue(job.isCancelled)

            engines.generateGate = null
            assertEquals("Réponse du modèle.", withTimeout(10_000) { runner.complete(model, null, request) })
        }
        assertEquals(1, engines.opens.get())
    }
}
