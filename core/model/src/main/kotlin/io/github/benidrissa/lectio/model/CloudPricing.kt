package io.github.benidrissa.lectio.model

/**
 * What the cloud's models cost, in one place for the whole app: translation adds up what a document has cost with it, and the reader
 * shows what one request for the skim mode cost. The prices are a snapshot, not fetched: a price change makes a total wrong, never
 * the work. US dollars per million tokens.
 */
object CloudPricing {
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

    /** The rates of the model the service reports. A model this table does not know is priced as the dearest one, so that a guard errs on the safe side. */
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
}
