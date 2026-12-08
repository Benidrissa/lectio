package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.CloudPricing
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmUsage

/**
 * What the cloud model costs, to add up what translating a document has cost ([Spending] pauses on it). The prices themselves are the
 * app's one table, [CloudPricing]: a snapshot, not fetched, so a price change makes the total wrong, never the translation.
 */
internal object Pricing {
    /** The day the prices were read. */
    const val READ_ON = CloudPricing.READ_ON

    /** claude-opus-5-5: the model the app asks for. */
    val OPUS_5_5 = CloudPricing.OPUS_5_5

    /** The rates of the model the service reports; a model the table does not know is priced as the dearest one. */
    fun rates(model: String): CloudPricing.Rates = CloudPricing.rates(model)

    /** What [usage] cost on [model]. */
    fun usd(usage: LlmUsage, model: String): Double = CloudPricing.usd(usage, model)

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
