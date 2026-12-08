package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmTurn
import io.github.benidrissa.lectio.model.LlmUsage

/** One message of a conversation with the tutor. */
data class TutorMessage(val fromTutor: Boolean, val text: String)

/**
 * What keeps a conversation short and its cost known. Every message is sent with the passage and everything said before it, so a
 * long conversation costs more with each message: at [maxReaderMessages] the tutor concludes and a new conversation starts afresh.
 */
data class TutorLimits(
    val maxReaderMessages: Int = 8,
    val maxMessageChars: Int = 1500,
    val maxPassageChars: Int = 12_000,
)

/** What the tutor answered, and who wrote it: the screen always says which model is speaking. */
class TutorReply(val text: String, val engine: AiEngineKind, val model: String, val usage: LlmUsage?)

/**
 * The Socratic tutor: a conversation about one passage, in which the model questions the reader rather than explaining in their
 * place (see [TutorPrompts]). It holds no state: the screen keeps the messages and hands them back for each answer.
 *
 * For now only the cloud model answers, with the person's key and agreement. The model on the phone is left out until it has been
 * measured on this task: a small model tends to explain instead of asking, and to accept a wrong answer.
 */
class Tutor(private val llm: LlmClient, val limits: TutorLimits = TutorLimits()) {
    /** True when a model can answer now. */
    suspend fun ready(): Boolean = llm.ready(ROUTE) == AiEngineKind.CLOUD

    /** How many messages the reader may still send after [messages]. */
    fun remaining(messages: List<TutorMessage>): Int = (limits.maxReaderMessages - messages.count { !it.fromTutor }).coerceAtLeast(0)

    /**
     * The tutor's answer to the last message of [messages], which must be the reader's. Throws [LlmException] when no model answers,
     * and [IllegalArgumentException] when there is nothing to answer or the conversation is over its limit.
     */
    suspend fun reply(passage: TutorPassage, messages: List<TutorMessage>): TutorReply {
        val turns = merged(messages)
        require(turns.isNotEmpty() && !turns.last().fromTutor) { "The last message must be the reader's." }
        require(!turns.first().fromTutor) { "A conversation starts with the reader." }
        val asked = turns.count { !it.fromTutor }
        require(asked <= limits.maxReaderMessages) { "The conversation is over its limit." }
        val last = turns.last().text.take(limits.maxMessageChars)
        val reply =
            llm.complete(
                LlmRequest(
                    system = TutorPrompts.system(passage),
                    prompt = if (asked == limits.maxReaderMessages) last + "\n\n" + TutorPrompts.LAST_EXCHANGE else last,
                    history = turns.dropLast(1).map { LlmTurn(fromModel = it.fromTutor, text = it.text) },
                    maxOutputTokens = MAX_OUTPUT_TOKENS,
                    route = ROUTE,
                    // The same for every message of a conversation: a change of effort would lose the cache.
                    effort = LlmEffort.LOW,
                    // The passage and the rules are the same from the first message to the last: they are paid in full once.
                    cacheSystem = true,
                ),
            )
        return TutorReply(reply.text.trim(), reply.engine, reply.model, reply.usage)
    }

    /** Two messages in a row from the same side (it should not happen) become one, so that the two sides always take turns. */
    private fun merged(messages: List<TutorMessage>): List<TutorMessage> {
        val out = ArrayList<TutorMessage>()
        for (message in messages) {
            val text = message.text.trim()
            if (text.isEmpty()) continue
            val previous = out.lastOrNull()
            if (previous != null && previous.fromTutor == message.fromTutor) {
                out[out.lastIndex] = previous.copy(text = previous.text + "\n\n" + text)
            } else {
                out.add(TutorMessage(message.fromTutor, text))
            }
        }
        return out
    }

    private companion object {
        val ROUTE = LlmRoute.CLOUD
        const val MAX_OUTPUT_TOKENS = 1024
    }
}
