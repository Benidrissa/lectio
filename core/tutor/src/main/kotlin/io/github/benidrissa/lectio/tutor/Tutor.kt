package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmTurn
import io.github.benidrissa.lectio.model.LlmUsage

/** One message of a conversation with the tutor. */
data class TutorMessage(
    val fromTutor: Boolean,
    val text: String,
    /** The picture the reader joined to the message, as a file to show; null when there is none, or none on this device. */
    val picture: String? = null,
    /** True when a picture was joined that this device does not have: it was erased, or has not come from the other device yet. */
    val pictureMissing: Boolean = false,
)

/**
 * What keeps a conversation short and its cost known. Every message is sent with the passage and everything said before it, so a
 * long conversation costs more with each message: at [maxReaderMessages] the tutor concludes and a new conversation starts afresh.
 */
data class TutorLimits(
    val maxReaderMessages: Int = 8,
    val maxMessageChars: Int = 1500,
    val maxPassageChars: Int = 12_000,
    /**
     * What the model on the phone is given, whose working memory is small (4 096 tokens for the smallest of the catalogue): the
     * beginning of the passage, the last messages only, and each of those shortened.
     */
    val localPassageChars: Int = 3_000,
    val localHistoryMessages: Int = 4,
    val localHistoryMessageChars: Int = 500,
)

/** What the tutor answered, and who wrote it: the screen always says which model is speaking. */
class TutorReply(val text: String, val engine: AiEngineKind, val model: String, val usage: LlmUsage?)

/**
 * The Socratic tutor: a conversation about one passage, in which the model questions the reader rather than explaining in their
 * place (see [TutorPrompts]). It holds no state: the screen keeps the messages and hands them back for each answer.
 *
 * The cloud model answers when the person gave a key and their agreement: it leads this dialogue best. Without them, or when
 * the person asked for the phone alone ([phoneOnly]), the model installed on the phone answers, in a reduced form (see
 * [TutorLimits]): a small model tends to explain instead of asking, and to accept a wrong answer, and the screen says so.
 */
class Tutor(
    private val llm: LlmClient,
    val limits: TutorLimits = TutorLimits(),
    /** True when the person chose, in the settings, that only the model on the phone may answer. */
    private val phoneOnly: () -> Boolean = { false },
) {
    /** Who would answer now, or null when nobody can. */
    suspend fun engine(): AiEngineKind? {
        if (!phoneOnly() && llm.ready(LlmRoute.CLOUD) == AiEngineKind.CLOUD) return AiEngineKind.CLOUD
        return llm.ready(LlmRoute.LOCAL)?.takeIf { it == AiEngineKind.LOCAL_MODEL }
    }

    /** True when a model can answer now. */
    suspend fun ready(): Boolean = engine() != null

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
        val prompt = if (asked == limits.maxReaderMessages) last + "\n\n" + TutorPrompts.LAST_EXCHANGE else last
        val earlier = turns.dropLast(1)
        // When nobody is ready, the model that would have answered is asked all the same: its refusal says what is missing. The
        // cloud is never asked when the person chose the phone alone, whatever happened to the model since the screen opened.
        val onThePhone = phoneOnly() || engine() == AiEngineKind.LOCAL_MODEL
        val request =
            if (onThePhone) {
                LlmRequest(
                    system = TutorPrompts.system(TutorPassages.shortened(passage, limits.localPassageChars)),
                    prompt = prompt,
                    history =
                        earlier.takeLast(limits.localHistoryMessages)
                            .map { LlmTurn(fromModel = it.fromTutor, text = it.text.take(limits.localHistoryMessageChars)) },
                    maxOutputTokens = LOCAL_MAX_OUTPUT_TOKENS,
                    route = LlmRoute.LOCAL,
                )
            } else {
                LlmRequest(
                    system = TutorPrompts.system(passage),
                    prompt = prompt,
                    history = earlier.map { LlmTurn(fromModel = it.fromTutor, text = it.text) },
                    maxOutputTokens = MAX_OUTPUT_TOKENS,
                    route = LlmRoute.CLOUD,
                    // The same for every message of a conversation: a change of effort would lose the cache.
                    effort = LlmEffort.LOW,
                    // The passage and the rules are the same from the first message to the last: they are paid in full once.
                    cacheSystem = true,
                )
            }
        val reply = llm.complete(request)
        val text = if (reply.engine == AiEngineKind.LOCAL_MODEL) ownWords(reply.text) else reply.text.trim()
        // Nothing of its own: the message goes back to the field, as for any answer that did not come.
        if (text.isEmpty()) throw LlmException(LlmFailure.OTHER, detail = LlmDetail.EMPTY)
        return TutorReply(text, reply.engine, reply.model, reply.usage)
    }

    /**
     * What a model on the phone said as the tutor, and nothing else. A small model sometimes goes on after its answer in another
     * voice: a name alone on a line (« Application : »), a line in brackets as the app writes them, or the reader's next message,
     * which it then answers itself. Its answer stops where that begins. A name it put before its first words is dropped. A line of
     * its own that merely starts with such a word (« Application : calculons… ») is kept.
     */
    private fun ownWords(text: String): String {
        val kept = ArrayList<String>()
        for (raw in text.trim().lines()) {
            val line = raw.trim()
            if (kept.isEmpty()) {
                // Nothing said yet: a name alone or a line of the app is skipped, and the reader's voice means it said nothing.
                if (line.isEmpty() || (line.startsWith(APP_LINE) && line.endsWith("]"))) continue
                if (READER.containsMatchIn(line)) break
                val first = LABEL.replace(line, "")
                if (first.isNotBlank()) kept.add(first)
            } else {
                if (BARE_LABEL.matches(line) || line.startsWith(APP_LINE) || READER.containsMatchIn(line)) break
                kept.add(raw)
            }
        }
        return kept.joinToString("\n").trim()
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
        const val MAX_OUTPUT_TOKENS = 1024

        /** Two to four sentences fit well below this, and every token costs seconds on a phone. */
        const val LOCAL_MAX_OUTPUT_TOKENS = 400

        /** A name a model may put before its first words: its own, or the app's (see [TutorPrompts.LAST_EXCHANGE]). */
        val LABEL = Regex("^\\[?(Application|Assistant|Tuteur)\\s*:\\s*")

        /** A name alone on its line: somebody else is about to speak. */
        val BARE_LABEL = Regex("^\\[?(Application|Assistant|Tuteur|Personne)\\s*:?\\s*]?$")

        /** How a line from the app starts. */
        const val APP_LINE = "[Application"

        /** The reader, as the phone's model is shown them in the conversation it is given. */
        val READER = Regex("^Personne\\s*:")
    }
}
