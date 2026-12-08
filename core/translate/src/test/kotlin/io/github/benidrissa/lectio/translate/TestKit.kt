package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.text.ContentBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.io.File
import java.nio.file.Files

/** Sentence pairs the fake model translates exactly: French on one side, English on the other, same digits, same length, clear language. */
object Corpus {
    fun fr(k: Int) = "Le résultat de la mesure numéro $k est connu dans la ville et pour le groupe."

    fun en(k: Int) = "The result of the measurement number $k is known in the city and for the group."

    private val frPattern = Regex("""Le résultat de la mesure numéro (\d+) est connu dans la ville et pour le groupe\.""")
    private val enPattern = Regex("""The result of the measurement number (\d+) is known in the city and for the group\.""")

    /** "Translates" a sentence of the corpus, in either direction; anything else comes back unchanged. */
    fun translate(sentence: String): String =
        frPattern.matchEntire(sentence.trim())?.let { en(it.groupValues[1].toInt()) }
            ?: enPattern.matchEntire(sentence.trim())?.let { fr(it.groupValues[1].toInt()) }
            ?: sentence

    fun paragraph(first: Int, count: Int, french: Boolean = true) = (first until first + count).joinToString(" ") { if (french) fr(it) else en(it) }
}

fun frDoc(vararg blocks: RawBlock): DocumentContent = ContentBuilder.build(blocks.toList(), "fr")

fun heading(text: String, level: Int = 2) = RawBlock(BlockKind.HEADING, text, level)

fun para(text: String) = RawBlock(BlockKind.PARAGRAPH, text)

/** A document of [n] paragraphs of [sentences] sentences each (16 words each), numbered one after the other. */
fun numberedDoc(n: Int, sentences: Int = 3, french: Boolean = true): DocumentContent =
    ContentBuilder.build((0 until n).map { para(Corpus.paragraph(it * sentences + 1, sentences, french)) }, if (french) "fr" else "en")

fun info(id: String = "doc", language: String = "fr", content: DocumentContent, author: String? = null, sourceLabel: String? = null, title: String = "Titre du document"): DocumentInfo =
    DocumentInfo(
        id = id,
        title = title,
        author = author,
        language = language,
        format = DocFormat.TEXT,
        source = SourceKind.FILE,
        sourceLabel = sourceLabel,
        docType = DocType.REPORT,
        detectedType = DocType.REPORT,
        stats = DocStats(wordCount = content.sections.sumOf { it.wordCount }),
        addedAt = 0,
    )

class FakeDocuments(infos: Map<String, DocumentInfo>, private val contents: Map<String, DocumentContent>) : DocumentRepository {
    constructor(content: DocumentContent, id: String = "doc", language: String = "fr", author: String? = null, sourceLabel: String? = null) :
        this(mapOf(id to info(id, language, content, author, sourceLabel)), mapOf(id to content))

    val all = MutableStateFlow(infos.values.toList())

    override fun observeAll(): Flow<List<DocumentInfo>> = all

    override fun observe(id: String): Flow<DocumentInfo?> = all.map { list -> list.firstOrNull { it.id == id } }

    override suspend fun get(id: String): DocumentInfo? = all.value.firstOrNull { it.id == id }

    override suspend fun content(id: String): DocumentContent = contents[id] ?: throw NoSuchElementException(id)

    override fun imagePath(id: String, relative: String): String = relative

    override suspend fun add(document: NewDocument): DocumentInfo = throw UnsupportedOperationException()

    override suspend fun setPosition(id: String, block: Int) = Unit

    override suspend fun markSeen(id: String, blocks: Collection<Int>) = Unit

    override suspend fun seenBlocks(id: String): Set<Int> = emptySet()

    override suspend fun setDocType(id: String, type: DocType?) = Unit

    override suspend fun setLanguage(id: String, language: String) {
        all.value = all.value.map { if (it.id == id) it.copy(language = language) else it }
    }

    override suspend fun setFinished(id: String, finished: Boolean) = Unit

    override suspend fun rename(id: String, title: String) = Unit

    override suspend fun delete(id: String) {
        all.value = all.value.filterNot { it.id == id }
    }
}

class FakeSettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state

    override suspend fun current(): AppSettings = state.value

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        state.value = transform(state.value)
    }
}

/** A model whose answers the test decides. [respond] may throw an LlmException, delay, or look at the request. */
class ScriptedLlm(
    var cloudReady: Boolean = true,
    var localReady: Boolean = false,
    var respond: suspend (LlmRequest, Int) -> LlmReply = { request, _ -> honest(request) },
) : LlmClient {
    val requests = ArrayList<LlmRequest>()
    var inFlight = 0
    var maxInFlight = 0

    override suspend fun ready(): AiEngineKind? = if (cloudReady) AiEngineKind.CLOUD else if (localReady) AiEngineKind.LOCAL_MODEL else null

    override suspend fun ready(route: LlmRoute): AiEngineKind? =
        when (route) {
            LlmRoute.PREFERENCE -> ready()
            LlmRoute.CLOUD -> if (cloudReady) AiEngineKind.CLOUD else null
            LlmRoute.LOCAL -> if (localReady) AiEngineKind.LOCAL_MODEL else null
        }

    override suspend fun complete(request: LlmRequest): LlmReply {
        val number = requests.size
        requests.add(request)
        inFlight++
        maxInFlight = maxOf(maxInFlight, inFlight)
        try {
            return respond(request, number)
        } finally {
            inFlight--
        }
    }

    val cloudRequests get() = requests.filter { it.route == LlmRoute.CLOUD }
    val localRequests get() = requests.filter { it.route == LlmRoute.LOCAL }

    companion object {
        private val line = Regex("""^⟦(\d+)\.(\d+)⟧ (.*)$""")

        /** The segments of the source_text part of a cloud request, as (block, sentence, text). */
        fun segments(prompt: String): List<Triple<Int, Int, String>> {
            val start = prompt.indexOf("<source_text")
            val end = prompt.indexOf("</source_text")
            if (start < 0 || end < 0) return emptyList()
            return prompt.substring(start, end).lines().mapNotNull { l -> line.matchEntire(l)?.let { Triple(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3]) } }
        }

        /** The text between the source_text tags of a request (not the instruction, nor the context before it). */
        fun sourceOf(prompt: String): String = prompt.substringAfter("<source_text id=\"").substringBefore("</source_text")

        /** Usage that costs [usd] on claude-opus-5-5: all of it as output tokens, at 20 dollars per million. */
        fun costing(usd: Double): LlmUsage = LlmUsage(inputTokens = 0, outputTokens = Math.round(usd / 20.0 * 1_000_000).toInt())

        /** A good cloud model: one line per marker, the corpus translated, a usage report, and the cloud engine. */
        fun honest(request: LlmRequest, transform: (String) -> String = Corpus::translate): LlmReply {
            val out =
                if (request.route == LlmRoute.LOCAL) {
                    val text = request.prompt.substringAfter(">\n").substringBeforeLast("\n</text")
                    text.split(Regex("(?<=\\.)\\s+")).joinToString(" ") { transform(it) }
                } else {
                    segments(request.prompt).joinToString("\n") { (b, s, t) -> "⟦$b.$s⟧ ${transform(t)}" }
                }
            val engine = if (request.route == LlmRoute.LOCAL) AiEngineKind.LOCAL_MODEL else AiEngineKind.CLOUD
            return LlmReply(out, engine, if (engine == AiEngineKind.CLOUD) "claude-opus-5-5" else "gemma-4-e2b", usage = if (engine == AiEngineKind.CLOUD) LlmUsage(3000, 1500, 100, 1900, 0) else null)
        }
    }
}

fun tempDir(name: String): File = Files.createTempDirectory(name).toFile()
