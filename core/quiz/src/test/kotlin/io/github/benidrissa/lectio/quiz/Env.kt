package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.text.Sentences
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/** One document, its fakes and the two services, wired the way the app does it. */
class Env(
    blocks: List<RawBlock> = Articles.frenchBlocks,
    val language: String = "fr",
    val llm: ScriptedLlm = ScriptedLlm(),
    declaredLanguage: String = language,
) {
    val id = "doc"
    val content: DocumentContent = Articles.content(blocks, language)
    val documents = FakeDocuments().apply { put(Articles.info(id, "Titre", declaredLanguage, content), content) }
    val store = FakeQuestionStore()
    val reviews = FakeReviews()
    val recallStore = FakeRecallStore()
    var now = 1_000L
    val questions = LectioQuestionService(documents, store, llm, reviews) { now }
    val recall = LectioRecallService(documents, recallStore, llm) { now }

    fun generate(focus: PlanFocus = PlanFocus.WHOLE_DOCUMENT, max: Int = 12): List<GenerationProgress> =
        runBlocking { questions.generate(id, focus, max).toList() }

    fun done(progress: List<GenerationProgress>): GenerationProgress.Done = progress.last() as GenerationProgress.Done

    fun compare(text: String, focus: PlanFocus = PlanFocus.WHOLE_DOCUMENT, mode: AnswerMode = AnswerMode.TYPED, session: Long? = 7L): RecallResult =
        runBlocking { recall.compare(id, session, text, mode, focus) }

    fun stored(): List<Question> = store.all()

    /** Every sentence of every paragraph of the document. */
    fun sentences(): List<String> = content.blocks.filter { it.kind.name == "PARAGRAPH" }.flatMap { Sentences.split(it.text, language) }

    fun textAt(block: Int, start: Int, end: Int): String = content.blocks[block].text.substring(start, end)
}

/** What a good model does: copies sentences of the passage it is given, word for word. */
object Models {
    private val body = Regex("\"\"\"\\n(.*?)\\n\"\"\"", RegexOption.DOT_MATCHES_ALL)
    private val count = Regex("(?:Écris|Write|Donne|Give)\\s+(?:les\\s+|the\\s+)?(\\d+)")

    fun chunk(prompt: String): String = body.find(prompt)?.groupValues?.get(1).orEmpty()

    fun wanted(prompt: String): Int = count.find(prompt)?.groupValues?.get(1)?.toIntOrNull() ?: 1

    fun isQuestions(prompt: String): Boolean = prompt.contains("Q: la question") || prompt.contains("Q: the question")

    fun isIdeas(prompt: String): Boolean = prompt.contains("IDEE:") || prompt.contains("IDEA:")

    fun sentences(chunk: String, language: String): List<String> =
        chunk.split("\n\n").flatMap { Sentences.split(it, language) }.filter { countWords(it) in 8..40 }

    fun spread(items: List<String>, n: Int): List<String> {
        if (items.isEmpty()) return emptyList()
        val step = maxOf(1, items.size / n)
        return (0 until n).map { items[(it * step) % items.size] }.distinct()
    }

    fun questionsReply(prompt: String, language: String, format: (Int, String) -> String = ::clean): String {
        val chosen = spread(sentences(chunk(prompt), language), wanted(prompt))
        return chosen.mapIndexed { i, sentence -> format(i, sentence) }.joinToString("\n\n")
    }

    fun answerOf(sentence: String): String = sentence.trim().trimEnd('.', '!').split(" ").takeLast(4).joinToString(" ")

    /** A question that names the start of the sentence and its size, so that two sentences never give the same question. */
    fun questionOf(sentence: String): String =
        "Que faut-il retenir à propos de « " + sentence.trim().split(" ").take(5).joinToString(" ") + " » ? (phrase de ${sentence.length} signes)"

    fun clean(i: Int, sentence: String): String {
        val type = listOf("CONCEPTUEL", "FACTUEL", "COMPARAISON")[i % 3]
        return "Q: ${questionOf(sentence)}\nR: ${answerOf(sentence)}\nCITATION: $sentence\nTYPE: $type"
    }

    fun ideasReply(prompt: String, language: String): String {
        val chosen = spread(sentences(chunk(prompt), language), wanted(prompt))
        return chosen.joinToString("\n\n") { "IDEE: une idée du passage\nCITATION: $it" }
    }

    /** A model that answers every kind of request properly; [judge] answers "which ideas are in the recall". */
    fun honest(language: String = "fr", judge: (LlmRequest) -> String = { "AUCUNE" }): (LlmRequest) -> String =
        { request ->
            when {
                isQuestions(request.prompt) -> questionsReply(request.prompt, language)
                isIdeas(request.prompt) -> ideasReply(request.prompt, language)
                else -> judge(request)
            }
        }
}

fun local(respond: (LlmRequest) -> String): ScriptedLlm = ScriptedLlm(AiEngineKind.LOCAL_MODEL, respond)
