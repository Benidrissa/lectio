package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmUsage

/**
 * What the cloud model costs, in one place, to add up what translating a document has cost ([Spending] pauses on it). The prices are a
 * snapshot, not fetched: a price change makes the total wrong, never the translation. US dollars per million tokens.
 */
internal object Pricing {
    /** The day these prices were read (the pricing page and the model list of the Claude API reference). */
    const val READ_ON = "2026-12-07"

    class Rates(val input: Double, val output: Double, val cacheWrite5m: Double, val cacheRead: Double)

    /** claude-opus-5-5: the model the app asks for. A cache write for five minutes costs 1.25 times the input price. */
    val OPUS_5_5 = Rates(input = 4.0, output = 20.0, cacheWrite5m = 5.0, cacheRead = 0.20)

    /** claude-fable-5-2: the model a refused request may be run again on (server side). Dearer, so that it is priced as what it is. */
    val FABLE_5_2 = Rates(input = 8.0, output = 40.0, cacheWrite5m = 10.0, cacheRead = 0.20)

    /** claude-sonnet-5-5 (cache writes at 1.25 times the input price). */
    val SONNET_5_5 = Rates(input = 2.0, output = 10.0, cacheWrite5m = 2.5, cacheRead = 0.10)

    /** claude-haiku-5-5, for a prompt of 100 000 tokens or fewer (cache writes at 1.25 times the input price). */
    val HAIKU_5_5 = Rates(input = 0.10, output = 0.50, cacheWrite5m = 0.125, cacheRead = 0.01)

    /** The rates of the model the service reports. A model this table does not know is priced as the dearest one, so that the guard errs on the safe side. */
    fun rates(model: String): Rates =
        when {
            model.startsWith("claude-opus-5-5") -> OPUS_5_5
            model.startsWith("claude-fable-5-2") -> FABLE_5_2
            model.startsWith("claude-sonnet-5-5") -> SONNET_5_5
            model.startsWith("claude-haiku-5-5") -> HAIKU_5_5
            else -> FABLE_5_2
        }

    /** Thinking tokens are already part of the output tokens (see [LlmUsage]); the cache fields are apart from [LlmUsage.inputTokens]. */
    fun usd(usage: LlmUsage, model: String): Double {
        val r = rates(model)
        return (usage.inputTokens * r.input + usage.cacheWriteTokens * r.cacheWrite5m + usage.cacheReadTokens * r.cacheRead + usage.outputTokens * r.output) / 1_000_000.0
    }

    /** About two and a half characters to a token (the documented ratio of the current tokenizer); French is a little heavier. */
    private const val CHARS_PER_TOKEN = 2.5

    /**
     * What a request that carries [sourceChars] characters of text is expected to cost, before it is answered: the text as input and
     * as much again as output, doubled for the thinking that cannot be seen, at the rates of the model the app asks for. Only used to
     * decide whether another request may leave beside the ones in flight, never as a figure shown.
     */
    fun estimate(sourceChars: Int): Double {
        val tokens = sourceChars / CHARS_PER_TOKEN
        return tokens * (OPUS_5_5.input + 2 * OPUS_5_5.output) / 1_000_000.0
    }

    /**
     * What a cloud [reply] to [request] cost. When the service reports its usage, that is the figure. When it does not, the cost is
     * estimated from the length of the texts: the whole prompt as fresh input (an overestimate when the system prompt was read from the
     * cache) and the answer as output (an underestimate by the thinking tokens, which cannot be seen). Replies of the model on the
     * phone cost nothing.
     */
    fun cost(request: LlmRequest, reply: LlmReply): Double {
        if (reply.engine != io.github.benidrissa.lectio.model.AiEngineKind.CLOUD) return 0.0
        val usage = reply.usage
        if (usage != null) return usd(usage, reply.model)
        val input = ((request.system?.length ?: 0) + request.prompt.length) / CHARS_PER_TOKEN
        val output = reply.text.length / CHARS_PER_TOKEN
        val r = rates(reply.model)
        return (input * r.input + output * r.output) / 1_000_000.0
    }
}

/**
 * When the work pauses to ask. The document's cloud spending is `spent`; `accepted` is the spending at which the person last said
 * "carry on" (0 until they did); `step` is [io.github.benidrissa.lectio.model.TranslationSettings.spendingStepUsd]. The next pause is at the
 * smallest multiple of `step` strictly above `accepted`; the work is paused as soon as `spent` reaches it; accepting sets `accepted`
 * to `spent`, which moves the next pause to the next multiple of `step` above what is spent.
 *
 * With a step of 2: nothing accepted, pause at 2.00; spent 2.31, accepted, next pause at 4.00; spent 4.50 in one go, accepted, next
 * pause at 6.00. Reopening the document keeps `spent` and `accepted`, so nothing is asked again before the next pause is reached.
 */
internal object Spending {
    private const val EPSILON = 1e-9

    fun pauseAt(accepted: Double, step: Int): Double {
        val s = step.coerceAtLeast(1)
        return (Math.floor(accepted / s + EPSILON) + 1) * s
    }

    fun mustPause(spent: Double, accepted: Double, step: Int): Boolean = spent + EPSILON >= pauseAt(accepted, step)
}
