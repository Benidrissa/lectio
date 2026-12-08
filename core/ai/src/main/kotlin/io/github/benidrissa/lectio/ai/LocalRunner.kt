package io.github.benidrissa.lectio.ai

import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.ceil

/**
 * Runs the model that is on the phone. The engine is loaded on the first request, kept between requests, and let go by [unload].
 * Every call into it happens on [worker] (one thread: the engine is not thread-safe) and one at a time (the [lock]), because a
 * coroutine can be suspended inside the engine and another could otherwise start on the same thread.
 *
 * Whatever goes wrong inside is returned as an [LlmException] with a French message from [texts].
 */
internal class LocalRunner(
    private val factory: () -> LocalEngineFactory,
    private val worker: CoroutineDispatcher,
    private val texts: AiTexts,
    private val answerTimeoutMillis: Long = ANSWER_TIMEOUT_MILLIS,
) {
    private val lock = Mutex()

    // Only touched on the worker thread, with the lock held.
    private var engine: LocalEngine? = null
    private var loadedFrom: Triple<String, Long, Long>? = null

    @Volatile
    private var running: LocalEngine? = null

    /** Set when the native library turned out not to load on this phone: nothing is tried again. */
    @Volatile
    var engineMissing: Boolean = false
        private set

    suspend fun complete(modelFile: File, contextTokens: Int?, request: LlmRequest): String {
        checkFits(request, contextTokens)
        return lock.withLock {
            withContext(worker) {
                var opened = false
                try {
                    val loaded = engineFor(modelFile, contextTokens)
                    opened = true
                    running = loaded
                    try {
                        val maxTokens = request.maxOutputTokens.coerceIn(MIN_OUTPUT, MAX_OUTPUT)
                        val text =
                            withTimeoutOrNull(answerTimeoutMillis) {
                                loaded.generate(request.system, request.prompt, maxTokens, request.temperature)
                            }
                        if (text == null) {
                            // A reply that never ends leaves the engine in an unknown state: it is loaded again next time.
                            closeEngine()
                            throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_local_timeout), detail = LlmDetail.TIMEOUT)
                        }
                        text.trim().ifEmpty { throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_local_empty), detail = LlmDetail.EMPTY) }
                    } finally {
                        running = null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LlmException) {
                    throw e
                } catch (e: LinkageError) {
                    engineMissing = true
                    closeEngine()
                    throw LlmException(LlmFailure.NOT_READY, texts.get(R.string.ai_error_local_engine), e)
                } catch (e: OutOfMemoryError) {
                    closeEngine()
                    throw LlmException(LlmFailure.OUT_OF_MEMORY, texts.get(R.string.ai_error_local_oom), e)
                } catch (e: Exception) {
                    closeEngine()
                    throw if (looksLikeMemory(e)) {
                        LlmException(LlmFailure.OUT_OF_MEMORY, texts.get(R.string.ai_error_local_oom), e)
                    } else {
                        val problem = if (opened) R.string.ai_error_local_reply else R.string.ai_error_local_load
                        LlmException(LlmFailure.OTHER, texts.get(problem), e)
                    }
                }
            }
        }
    }

    /** Stops the answer being written (from any thread). */
    fun cancel() {
        running?.let {
            try {
                it.cancel()
            } catch (_: RuntimeException) {
                // Already finished.
            }
        }
    }

    /** Lets go of the model's memory. Does nothing while an answer is being written, and returns whether it did let go. */
    suspend fun unloadIfIdle(): Boolean {
        if (!lock.tryLock()) return false
        try {
            withContext(worker) { closeEngine() }
        } finally {
            lock.unlock()
        }
        return true
    }

    /**
     * Lets go of the model once the answer in progress (if any) has ended. With [cancelRunning] the answer is stopped first, as
     * when the model is being deleted; without it, the answer is left to finish, as when a newer model has just been installed.
     */
    suspend fun unload(cancelRunning: Boolean = false) {
        if (cancelRunning) cancel()
        lock.withLock { withContext(worker) { closeEngine() } }
    }

    private fun engineFor(modelFile: File, contextTokens: Int?): LocalEngine {
        val identity = Triple(modelFile.path, modelFile.length(), modelFile.lastModified())
        engine?.let { if (loadedFrom == identity) return it }
        closeEngine()
        val opened = factory().open(modelFile, File(modelFile.parentFile, CACHE_DIRECTORY), contextTokens)
        engine = opened
        loadedFrom = identity
        return opened
    }

    private fun closeEngine() {
        val old = engine ?: return
        engine = null
        loadedFrom = null
        try {
            old.close()
        } catch (_: Throwable) {
            // It is going anyway, and a failing close must not hide the failure that led here.
        }
    }

    private fun checkFits(request: LlmRequest, contextTokens: Int?) {
        if (contextTokens == null) return
        val promptTokens = ceil((request.prompt.length + (request.system?.length ?: 0)) / CHARS_PER_TOKEN).toInt()
        if (promptTokens + request.maxOutputTokens.coerceIn(MIN_OUTPUT, MAX_OUTPUT) > contextTokens) {
            throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_local_too_long), detail = LlmDetail.TOO_LONG)
        }
    }

    // Native allocation failures reach the Java side as plain exceptions with the allocator's words in them.
    private fun looksLikeMemory(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            val message = current.message?.lowercase().orEmpty()
            if (MEMORY_WORDS.any { it in message }) return true
            current = current.cause?.takeIf { it !== current }
        }
        return false
    }

    private companion object {
        val MEMORY_WORDS = listOf("out of memory", "bad_alloc", "cannot allocate memory", "failed to allocate")
        const val CACHE_DIRECTORY = "cache"
        const val ANSWER_TIMEOUT_MILLIS = 6 * 60 * 1000L
        const val MIN_OUTPUT = 16
        const val MAX_OUTPUT = 4096

        // French runs near four characters to a token in these models' vocabularies; three keeps a margin without refusing real prompts.
        const val CHARS_PER_TOKEN = 3.0
    }
}
