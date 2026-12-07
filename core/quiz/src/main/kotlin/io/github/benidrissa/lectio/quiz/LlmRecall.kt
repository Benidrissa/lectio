package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.countWords
import kotlin.math.min

/** The main ideas a model chose for one section, once their citations are checked. */
internal class ModelIdeas(val ideas: List<Idea>, val trouble: ModelTrouble?)

/** What a model said of a recall: which of the numbered ideas are in it, and who said it. */
internal class ModelJudgement(val found: List<Boolean>, val engine: AiEngineKind)

/** Module C with a model: it picks the main ideas (with word-for-word citations, verified) and tells which ones a recall holds. */
internal class LlmRecallHelper(private val llm: LlmClient, private val index: DocIndex, private val picker: IdeaPicker) {
    private val language = index.language
    private val french = index.lex.french

    suspend fun ideasFor(section: SectionText, count: Int): ModelIdeas {
        if (count <= 0) return ModelIdeas(emptyList(), null)
        val chunks = Chunker.chunks(section)
        val share = distribute(count, chunks.map { it.words })
        val ideas = ArrayList<Idea>()
        var trouble: ModelTrouble? = null
        for ((position, chunk) in chunks.withIndex()) {
            if (share[position] == 0) continue
            val request =
                LlmRequest(
                    system = systemPrompt(),
                    prompt = ideasPrompt(section, chunk, share[position]),
                    maxOutputTokens = min(800, 140 * share[position] + 100),
                    temperature = 0.1f,
                )
            val outcome = askModel(llm, request)
            val reply = outcome.getOrNull()
            if (reply == null) {
                val kind = outcome.exceptionOrNull()?.let { troubleOf(it) } ?: ModelTrouble.SOFT
                trouble = kind
                if (kind == ModelTrouble.FATAL) break
                continue
            }
            for (block in ModelOutput.blocks(reply.text)) {
                val found = block.citation?.let { Passages.find(it, section, language) } ?: continue
                val idea = picker.ideaOf(found, section)
                if ((ideas).any { picker.similar(it.stems, idea.stems) || it.passage == idea.passage }) continue
                ideas.add(idea)
            }
        }
        val kept = ideas.take(count)
        return ModelIdeas(kept, if (kept.isEmpty()) trouble ?: ModelTrouble.SOFT else null)
    }

    /** Null when the model's answer cannot be read with confidence: the rules then judge. */
    suspend fun judge(ideas: List<Idea>, recall: String, fallbackEngine: AiEngineKind): ModelJudgement? {
        if (ideas.isEmpty()) return null
        val request =
            LlmRequest(
                system = systemPrompt(),
                prompt = judgePrompt(ideas, recall.take(MAX_RECALL_CHARS)),
                maxOutputTokens = 60,
                temperature = 0.0f,
            )
        val reply = askModel(llm, request).getOrNull() ?: return null
        val numbers = ModelOutput.numbers(reply.text, ideas.size) ?: return null
        // A recall of a few words cannot hold most of the ideas: when the answer is not credible, the rules decide.
        val words = countWords(recall)
        if (numbers.size > maxOf(1, words / 3)) return null
        val engine = reply.engine.takeIf { it != AiEngineKind.RULES } ?: fallbackEngine
        return ModelJudgement(ideas.indices.map { (it + 1) in numbers }, engine)
    }

    private fun systemPrompt(): String =
        if (french) {
            "Tu aides un lecteur à vérifier ce qu'il a retenu d'un texte. Tu n'utilises que le texte fourni, tu n'inventes rien, " +
                "et tu réponds uniquement dans le format demandé, sans introduction ni commentaire."
        } else {
            "You help a reader check what they remember of a text. You only use the text provided, you invent nothing, " +
                "and you answer only in the requested format, with no introduction and no comment."
        }

    fun ideasPrompt(section: SectionText, chunk: Chunk, count: Int): String {
        val title = section.title.trim()
        return if (french) {
            buildString {
                append("Voici un passage d'un document")
                if (title.isNotEmpty()) append(" (partie «$NBSP$title$NBSP»)")
                append(" :\n\"\"\"\n").append(chunk.text).append("\n\"\"\"\n\n")
                append("Donne ${if (count > 1) "les $count idées principales" else "l'idée principale"} de ce passage. ")
                append("Pour chacune, recopie mot pour mot la phrase du passage qui l'exprime le mieux. Ne la reformule pas.\n\n")
                append("Format strict, un bloc par idée, blocs séparés par une ligne vide, sans numérotation ni autre texte :\n")
                append("IDEE: l'idée en quelques mots\nCITATION: la phrase recopiée mot pour mot")
            }
        } else {
            buildString {
                append("Here is a passage from a document")
                if (title.isNotEmpty()) append(" (section \"$title\")")
                append(":\n\"\"\"\n").append(chunk.text).append("\n\"\"\"\n\n")
                append("Give ${if (count > 1) "the $count main ideas" else "the main idea"} of this passage. ")
                append("For each one, copy word for word the sentence of the passage that expresses it best. Do not rephrase it.\n\n")
                append("Strict format, one block per idea, blocks separated by a blank line, no numbering and no other text:\n")
                append("IDEA: the idea in a few words\nCITATION: the sentence copied word for word")
            }
        }
    }

    fun judgePrompt(ideas: List<Idea>, recall: String): String =
        buildString {
            if (french) {
                append("Voici les idées principales d'un texte, numérotées :\n")
                ideas.forEachIndexed { i, idea -> append("${i + 1}. ${idea.text}\n") }
                append("\nVoici ce que le lecteur a écrit de mémoire :\n\"\"\"\n").append(recall).append("\n\"\"\"\n\n")
                append("Quelles idées numérotées le lecteur a-t-il retrouvées, même avec d'autres mots ? ")
                append("Réponds uniquement par les numéros séparés par des virgules (par exemple : 1, 3), ")
                append("ou par AUCUNE si aucune idée n'est retrouvée. N'écris rien d'autre.")
            } else {
                append("Here are the main ideas of a text, numbered:\n")
                ideas.forEachIndexed { i, idea -> append("${i + 1}. ${idea.text}\n") }
                append("\nHere is what the reader wrote from memory:\n\"\"\"\n").append(recall).append("\n\"\"\"\n\n")
                append("Which numbered ideas did the reader recall, even in other words? ")
                append("Answer only with the numbers separated by commas (for example: 1, 3), ")
                append("or with NONE if no idea is recalled. Write nothing else.")
            }
        }

    private companion object {
        const val MAX_RECALL_CHARS = 3000
    }
}
