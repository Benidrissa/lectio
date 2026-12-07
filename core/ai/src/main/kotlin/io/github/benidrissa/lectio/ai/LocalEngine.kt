package io.github.benidrissa.lectio.ai

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CancellationException
import java.io.File

/** A language model loaded in memory. Only ever used from the one worker thread, except [cancel]. */
internal interface LocalEngine : AutoCloseable {
    /** Writes the answer to [prompt]. Fresh conversation each time, so that one answer never colours the next. */
    suspend fun generate(system: String?, prompt: String, maxOutputTokens: Int, temperature: Float): String

    /** Stops the answer being written, from any thread. */
    fun cancel()
}

/** Opens the model in [model]. Slow, may throw, and is called on the worker thread. */
internal fun interface LocalEngineFactory {
    fun open(model: File, cacheDirectory: File, contextTokens: Int?): LocalEngine
}

/**
 * LiteRT-LM, Google's runtime for open models, which applies the model's own chat template. Nothing here may be touched on a phone
 * the engine does not support (no 32-bit build): [LectioAi] only reaches this object after checking, and catches [LinkageError].
 *
 * The CPU backend is used on purpose: it works on every phone the library supports, whereas a GPU that fails to initialise can
 * take the whole process down from native code, which no exception handler can catch.
 */
internal object LiteRtLmEngineFactory : LocalEngineFactory {
    override fun open(model: File, cacheDirectory: File, contextTokens: Int?): LocalEngine {
        cacheDirectory.mkdirs()
        val engine =
            Engine(
                EngineConfig(
                    modelPath = model.path,
                    backend = Backend.CPU(),
                    maxNumTokens = contextTokens,
                    cacheDir = cacheDirectory.path,
                ),
            )
        try {
            engine.initialize()
        } catch (t: Throwable) {
            try {
                engine.close()
            } catch (_: Throwable) {
                // The first failure is the one that matters.
            }
            throw t
        }
        return LiteRtLmEngine(engine)
    }
}

private class LiteRtLmEngine(private val engine: Engine) : LocalEngine {
    @Volatile
    private var current: Conversation? = null

    override suspend fun generate(system: String?, prompt: String, maxOutputTokens: Int, temperature: Float): String {
        val sampler = SamplerConfig(TOP_K, TOP_P, temperature.toDouble().coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE), SEED)
        val config =
            if (system.isNullOrBlank()) {
                ConversationConfig(samplerConfig = sampler, maxOutputToken = maxOutputTokens, thinkingConfig = NO_THINKING)
            } else {
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    samplerConfig = sampler,
                    maxOutputToken = maxOutputTokens,
                    thinkingConfig = NO_THINKING,
                )
            }
        val conversation = engine.createConversation(config)
        current = conversation
        try {
            val text = StringBuilder()
            conversation.sendMessageAsync(prompt).collect { message -> text.append(textOf(message)) }
            return text.toString()
        } catch (e: CancellationException) {
            stop(conversation)
            throw e
        } finally {
            current = null
            try {
                conversation.close()
            } catch (_: RuntimeException) {
                // It is going anyway.
            }
        }
    }

    override fun cancel() {
        current?.let { stop(it) }
    }

    override fun close() {
        engine.close()
    }

    private fun stop(conversation: Conversation) {
        try {
            conversation.cancelProcess()
        } catch (_: RuntimeException) {
            // Already finished.
        }
    }

    private fun textOf(message: Message): String =
        message.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString("") { it.text }

    private companion object {
        const val TOP_K = 40
        const val TOP_P = 0.95
        const val SEED = 0
        const val MIN_TEMPERATURE = 0.05
        const val MAX_TEMPERATURE = 1.0

        // Thinking would spend most of a small output budget (and minutes on a phone) on reasoning nobody sees.
        val NO_THINKING = ThinkingConfig(false)
    }
}
