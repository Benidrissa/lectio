package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.text.Words
import kotlinx.coroutines.CancellationException
import kotlin.math.min

/** What went wrong with a model during one call, which decides whether it is worth asking it again in the same run. */
internal enum class ModelTrouble {
    /** It cannot answer at all (not ready, no network, no key, out of memory, rate limited): stop asking for this run. */
    FATAL,

    /** It answered badly or failed once: try the next section, give up after two in a row. */
    SOFT,
}

/** The questions a model wrote for one section, once verified. */
internal class ModelWritten(
    val drafts: List<Draft>,
    /** Questions thrown away because no passage of the section answers them. */
    val rejected: Int,
    val trouble: ModelTrouble?,
    val engine: AiEngineKind?,
)

/** Calls the model without ever letting its failures escape, except the cancellation of the caller. */
internal suspend fun askModel(llm: LlmClient, request: LlmRequest): Result<LlmReply> =
    try {
        Result.success(llm.complete(request))
    } catch (e: CancellationException) {
        throw e
    } catch (e: LlmException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(e)
    } catch (e: LinkageError) {
        Result.failure(e)
    } catch (e: OutOfMemoryError) {
        Result.failure(LlmException(LlmFailure.OUT_OF_MEMORY, e.message, e))
    }

internal fun troubleOf(error: Throwable): ModelTrouble =
    when ((error as? LlmException)?.failure) {
        LlmFailure.NOT_READY, LlmFailure.OUT_OF_MEMORY, LlmFailure.NETWORK, LlmFailure.UNAUTHORIZED, LlmFailure.RATE_LIMITED -> ModelTrouble.FATAL
        else -> ModelTrouble.SOFT
    }

/** Engine 1: asks a language model for questions with word-for-word citations, then checks every citation against the text. */
internal class LlmQuestionWriter(private val llm: LlmClient, private val index: DocIndex) {
    private val language = index.language
    private val french = index.lex.french

    suspend fun write(section: SectionText, quota: Int, fallbackEngine: AiEngineKind, known: MutableSet<String>): ModelWritten {
        if (quota <= 0) return ModelWritten(emptyList(), 0, null, null)
        val chunks = Chunker.chunks(section)
        val share = distribute(quota, chunks.map { it.words })
        val accepted = ArrayList<Draft>()
        var rejected = 0
        var trouble: ModelTrouble? = null
        var engine: AiEngineKind? = null
        var answered = false
        for ((position, chunk) in chunks.withIndex()) {
            if (share[position] == 0) continue
            if (accepted.size >= quota + 1) break
            val ask = min(MAX_PER_REQUEST, share[position] + 1)
            val request =
                LlmRequest(
                    system = systemPrompt(),
                    prompt = prompt(section, chunk, ask),
                    maxOutputTokens = min(1000, 170 * ask + 100),
                    temperature = TEMPERATURE,
                )
            val outcome = askModel(llm, request)
            val reply = outcome.getOrNull()
            if (reply == null) {
                val error = outcome.exceptionOrNull()
                val kind = error?.let { troubleOf(it) } ?: ModelTrouble.SOFT
                if (kind == ModelTrouble.FATAL || trouble == null) trouble = kind
                if (kind == ModelTrouble.FATAL) break
                continue
            }
            answered = true
            engine = reply.engine.takeIf { it != AiEngineKind.RULES } ?: fallbackEngine
            for (block in ModelOutput.blocks(reply.text)) {
                when (val verdict = verify(block, section, known)) {
                    is Verdict.Accepted -> accepted.add(verdict.draft)
                    Verdict.Rejected -> rejected++
                    Verdict.Ignored -> Unit
                }
            }
        }
        val kept = pick(accepted, quota)
        if (kept.isEmpty() && trouble == null && answered) trouble = ModelTrouble.SOFT
        return ModelWritten(kept, rejected, if (kept.isEmpty()) trouble else null, if (kept.isEmpty()) null else engine)
    }

    private sealed interface Verdict {
        class Accepted(val draft: Draft) : Verdict

        /** Counted in `GenerationProgress.Done.rejected`. */
        data object Rejected : Verdict

        /** Malformed or redundant: dropped without being counted. */
        data object Ignored : Verdict
    }

    private fun verify(block: ModelBlock, section: SectionText, known: MutableSet<String>): Verdict {
        val question = block.head?.trim().orEmpty()
        if (question.length < 8) return Verdict.Ignored
        val citation = block.citation
        // The passage comes first: a question that cannot be tied to the text is the one the design says to throw away.
        val found = citation?.let { Passages.find(it, section, language) } ?: return Verdict.Rejected
        val answer = block.answer?.trim().orEmpty()
        if (answer.isBlank()) return Verdict.Ignored
        val kind = ModelOutput.kindOf(block.type) ?: ModelOutput.inferKind(question, french)
        val paragraph = section.blocks.firstOrNull { it.index == found.passage.block }?.text.orEmpty()
        if (!Passages.supports(answer, kind, paragraph, language)) return Verdict.Rejected
        if (isTrivial(question, answer)) return Verdict.Ignored
        val key = Words.fold(question)
        if (key in known) return Verdict.Ignored
        known.add(key)
        return Verdict.Accepted(Draft(kind, question.take(MAX_QUESTION), answer.take(MAX_ANSWER), found.passage, found.quote))
    }

    /** A question that already contains every key word of its answer asks nothing. */
    private fun isTrivial(question: String, answer: String): Boolean {
        val wanted = Words.stems(answer, language).distinct()
        if (wanted.isEmpty()) return true
        val asked = Words.stems(question, language).toSet()
        return wanted.all { it in asked }
    }

    /** Keeps [quota] questions, making sure a comparison survives when the model wrote one. */
    private fun pick(accepted: List<Draft>, quota: Int): List<Draft> {
        if (accepted.size <= quota) return accepted
        val first = accepted.take(quota).toMutableList()
        if (first.none { it.kind == QuestionKind.COMPARISON }) {
            val comparison = accepted.drop(quota).firstOrNull { it.kind == QuestionKind.COMPARISON }
            if (comparison != null) first[first.lastIndex] = comparison
        }
        return first
    }

    private fun systemPrompt(): String =
        if (french) {
            "Tu prépares des questions de lecture pour un lecteur francophone. Tu n'utilises que le texte fourni, tu n'inventes rien, " +
                "et tu réponds uniquement dans le format demandé, sans introduction ni commentaire."
        } else {
            "You prepare reading questions for a reader. You only use the text provided, you invent nothing, " +
                "and you answer only in the requested format, with no introduction and no comment."
        }

    fun prompt(section: SectionText, chunk: Chunk, count: Int): String {
        val title = section.title.trim()
        return if (french) {
            buildString {
                append("Voici un passage d'un document")
                if (title.isNotEmpty()) append(" (partie «$NBSP$title$NBSP»)")
                append(" :\n\"\"\"\n").append(chunk.text).append("\n\"\"\"\n\n")
                append("Écris $count question${if (count > 1) "s" else ""} que le lecteur devra essayer de deviner avant de lire ce passage.\n")
                append("Règles :\n")
                append("- Mélange des questions de compréhension (pourquoi, comment, quelle idée) et des questions sur des faits précis.\n")
                append("- Si le passage s'y prête, pose au moins une question de comparaison (différence, ressemblance, plus ou moins que).\n")
                append("- Chaque réponse est courte et se trouve dans le passage.\n")
                append("- CITATION : recopie, mot pour mot, la phrase du passage qui contient la réponse. Ne la reformule pas.\n\n")
                append("Format strict, un bloc par question, blocs séparés par une ligne vide, sans numérotation ni autre texte :\n")
                append("Q: la question\nR: la réponse courte\nCITATION: la phrase recopiée mot pour mot\nTYPE: CONCEPTUEL ou FACTUEL ou COMPARAISON")
            }
        } else {
            buildString {
                append("Here is a passage from a document")
                if (title.isNotEmpty()) append(" (section \"$title\")")
                append(":\n\"\"\"\n").append(chunk.text).append("\n\"\"\"\n\n")
                append("Write $count question${if (count > 1) "s" else ""} that the reader should try to guess before reading this passage.\n")
                append("Rules:\n")
                append("- Mix comprehension questions (why, how, which idea) with questions about precise facts.\n")
                append("- If the passage allows it, ask at least one comparison question (difference, similarity, more or less than).\n")
                append("- Each answer is short and is found in the passage.\n")
                append("- CITATION: copy, word for word, the sentence of the passage that contains the answer. Do not rephrase it.\n\n")
                append("Strict format, one block per question, blocks separated by a blank line, no numbering and no other text:\n")
                append("Q: the question\nR: the short answer\nCITATION: the sentence copied word for word\nTYPE: CONCEPTUAL or FACTUAL or COMPARISON")
            }
        }
    }

    private companion object {
        const val MAX_PER_REQUEST = 5
        const val MAX_QUESTION = 300
        const val MAX_ANSWER = 400

        /** Low, so that the model copies sentences instead of inventing them. */
        const val TEMPERATURE = 0.1f
    }
}
