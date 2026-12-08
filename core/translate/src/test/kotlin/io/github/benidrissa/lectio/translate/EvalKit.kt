package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.EnglishVariant
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.text.ContentBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File

/** One passage of the evaluation set (`evalset.json`; the set is kept outside the repository and is not published). */
internal class EvalPassage(
    val id: String,
    val direction: TranslationDirection,
    val task: String,
    val title: String,
    val sectionPath: List<String>,
    val documentKind: String,
    val blocks: List<EvalBlock>,
    val lookups: List<EvalLookup>,
    val mustPreserve: List<String>,
    val mustNotContain: List<String>,
    val canary: String?,
)

internal class EvalBlock(val kind: BlockKind, val level: Int, val sentences: List<String>)

internal class EvalLookup(val id: String, val sentence: Int, val text: String, val kind: String)

/** A request that the engine would send for a passage, with what is needed to read the answer to it. */
internal class EvalRequest(val stem: String, val passage: EvalPassage, val kind: String, val request: LlmRequest, val blocks: List<ReqBlock>, val lookup: EvalLookup?, val lookupRequest: LookupRequest?)

/**
 * The evaluation kit: builds, with the production code (planner, prompts, parser, checks, normaliser), the exact requests the engine
 * would send to the cloud for each passage of the evaluation set, and reads the raw answers of a model as the engine would. Not shipped:
 * it lives in the test source set, and the two tests that run it do so only when LECTIO_EVAL_DIR is set.
 *
 * Layout of the directory: `evalset.json`; `requests/<stem>.system.txt`, `.user.txt`, `index.json` (written by [dump]);
 * `replies/<variant>/<stem>.txt` (the raw answers, written by hand or by a script); `parsed/<variant>/<stem>.json` (written by [check]).
 * The stem is the passage id, or `<passage id>-<lookup id>` for a word help, or `<passage id>-part2` for a second request of a passage.
 */
internal object EvalKit {
    private val pretty = Json { prettyPrint = true; encodeDefaults = true }

    fun english(): EnglishVariant = if (System.getenv("LECTIO_EVAL_ENGLISH")?.uppercase() == "AMERICAN") EnglishVariant.AMERICAN else EnglishVariant.BRITISH

    // ---- the set ---------------------------------------------------------------------------------------------------------------

    fun load(file: File): List<EvalPassage> {
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        return root.getValue("passages").jsonArray.map { element ->
            val p = element.jsonObject
            EvalPassage(
                id = p.getValue("id").jsonPrimitive.content,
                direction = if (p.getValue("direction").jsonPrimitive.content.startsWith("fr")) TranslationDirection.FR_TO_EN else TranslationDirection.EN_TO_FR,
                task = p["task"]?.jsonPrimitive?.contentOrNull ?: "translate-passage",
                title = p["documentTitle"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                sectionPath = p["sectionPath"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                documentKind = p["documentKind"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                blocks =
                    p.getValue("blocks").jsonArray.map { b ->
                        val o = b.jsonObject
                        EvalBlock(BlockKind.valueOf(o.getValue("kind").jsonPrimitive.content), o["level"]?.jsonPrimitive?.intOrNull ?: 0, o.getValue("sentences").jsonArray.map { it.jsonPrimitive.content })
                    },
                lookups =
                    p["lookups"]?.jsonArray?.map { l ->
                        val o = l.jsonObject
                        EvalLookup(o.getValue("id").jsonPrimitive.content, o.getValue("sentence").jsonPrimitive.content.toInt(), o.getValue("text").jsonPrimitive.content, o["kind"]?.jsonPrimitive?.contentOrNull ?: "word")
                    }.orEmpty(),
                mustPreserve = p["mustPreserve"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                mustNotContain = p["mustNotContain"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                canary = p["injectionCanary"]?.jsonPrimitive?.contentOrNull,
            )
        }
    }

    /** The kind of document, as the app's own detection would class it from what the set says. */
    fun docType(kind: String): DocType =
        when {
            kind.contains("scientific", ignoreCase = true) -> DocType.SCIENTIFIC_ARTICLE
            kind.contains("textbook", ignoreCase = true) -> DocType.TEXTBOOK
            kind.contains("report", ignoreCase = true) -> DocType.REPORT
            kind.contains("narrative", ignoreCase = true) -> DocType.NARRATIVE
            kind.contains("essay", ignoreCase = true) -> DocType.ESSAY
            else -> DocType.UNKNOWN
        }

    /** The passage as the importer would have stored it: the sentences are cut by the toolkit of the app, not by the set. */
    fun content(p: EvalPassage): DocumentContent = ContentBuilder.build(p.blocks.map { RawBlock(it.kind, it.sentences.joinToString(" "), it.level) }, p.direction.source)

    private fun sentenceOf(p: EvalPassage, index: Int): String = p.blocks.flatMap { it.sentences }.getOrElse(index) { "" }

    // ---- the requests -------------------------------------------------------------------------------------------------------------

    /** What the engine sends for [p]: one request per batch of blocks, or one per word to look up. */
    fun requests(p: EvalPassage, english: EnglishVariant = english()): List<EvalRequest> {
        var counter = 0

        fun id() = "ev%03d".format(++counter)
        if (p.task == "word-help") {
            return p.lookups.map { l ->
                val lookup = LookupRequest(p.direction, l.text, sentenceOf(p, l.sentence), p.sectionPath.lastOrNull())
                EvalRequest("${p.id}-${l.id}", p, "lookup", Requests.lookup(lookup, AiEngineKind.CLOUD, id()), emptyList(), l, lookup)
            }
        }
        val content = content(p)
        val info = info(content = content, language = p.direction.source, title = p.title).copy(docType = docType(p.documentKind), detectedType = docType(p.documentKind))
        val out = ArrayList<EvalRequest>()
        // The first request of a burst is the small one: that is how the engine starts, and a passage is never more than a few hundred words.
        for (batch in Planner.batches(content, content.blocks.indices.toList(), p.direction, Budget.CLOUD, firstSmaller = true)) {
            for (group in Planner.split(batch.blocks, Budget.CLOUD)) {
                val numbered = group.mapIndexed { i, b -> b.withLocal(i + 1) }
                val context = Planner.context(content, info, Batch(numbered), Budget.CLOUD, { null }, emptyList()).copy(sectionPath = p.sectionPath.joinToString(" › "))
                val request = Requests.cloud(p.direction, english, context, numbered, id(), Requests.askTerms(Batch(numbered).words, 0), careful = false)
                out.add(EvalRequest(if (out.isEmpty()) p.id else "${p.id}-part${out.size + 1}", p, "translate", request, numbered, null, null))
            }
        }
        return out
    }

    /** Writes the requests of every passage, and `index.json`. Returns the index. */
    fun dump(dir: File): JsonArray {
        val passages = load(File(dir, "evalset.json"))
        val out = File(dir, "requests").apply { mkdirs() }
        val index = ArrayList<JsonElement>()
        for (p in passages) for (r in requests(p)) {
            File(out, "${r.stem}.system.txt").writeText(r.request.system.orEmpty())
            File(out, "${r.stem}.user.txt").writeText(r.request.prompt)
            index.add(
                buildJsonObject {
                    put("id", r.stem)
                    put("passage", p.id)
                    put("direction", if (p.direction == TranslationDirection.FR_TO_EN) "fr-en" else "en-fr")
                    put("kind", r.kind)
                    put("route", r.request.route.name)
                    put("effort", r.request.effort?.name ?: "default")
                    put("outputBudget", r.request.maxOutputTokens)
                    put("cacheSystem", r.request.cacheSystem)
                    put("blocks", r.blocks.size)
                    put("sentences", r.blocks.sumOf { it.sentences.size })
                    put("words", Batch(r.blocks).words.takeIf { r.kind == "translate" } ?: r.lookupRequest?.selection?.split(" ")?.size ?: 0)
                    put("systemChars", r.request.system?.length ?: 0)
                    put("userChars", r.request.prompt.length)
                    // At two and a half characters to a token, the documented ratio: an estimate, to be replaced by the live measure.
                    put("estimatedInputTokens", Math.round(((r.request.system?.length ?: 0) + r.request.prompt.length) / 2.5).toInt())
                },
            )
        }
        val array = JsonArray(index)
        File(out, "index.json").writeText(pretty.encodeToString(JsonArray.serializer(), array))
        return array
    }

    // ---- the answers --------------------------------------------------------------------------------------------------------------

    private fun strings(items: List<String>) = buildJsonArray { items.forEach { add(JsonPrimitive(it)) } }

    /** Reads one raw answer as the engine would, and describes what it would do with it. */
    fun check(r: EvalRequest, replyText: String, english: EnglishVariant = english()): JsonObject {
        val p = r.passage
        if (r.kind == "lookup") {
            val meaning = WordHelp.parse(LlmReply(replyText, AiEngineKind.CLOUD, "eval"), p.direction)
            return buildJsonObject {
                put("id", r.stem)
                put("kind", "lookup")
                put("readable", meaning != null)
                if (meaning != null) {
                    put("translation", meaning.translation)
                    put("sense", meaning.sense)
                    putJsonArray("others") { meaning.others.forEach { add(buildJsonObject { put("translation", it.translation); put("gloss", it.gloss) }) } }
                }
                put("expectedByTheSet", r.lookup?.text)
            }
        }
        val assessed = Assess.run(p.direction, r.blocks, replyText, truncated = false, level = 0)
        val joined = HashMap<Int, ArrayList<String>>()
        for (v in assessed.verdicts.sortedWith(compareBy({ it.block.docBlock }, { it.from }))) joined.getOrPut(v.block.docBlock) { ArrayList() }.add(v.text)
        val translatedByBlock = r.blocks.map { b -> joined[b.docBlock]?.joinToString(" ").orEmpty() }
        // The blocks that are not sent (code, formulas, references) stay as they are: the set's "must preserve" counts them.
        val kept = p.blocks.filter { it.kind == BlockKind.CODE || it.kind == BlockKind.FORMULA || it.kind == BlockKind.REFERENCE }.joinToString("\n") { it.sentences.joinToString(" ") }
        val all = (translatedByBlock + kept).joinToString("\n")
        val problemCount = LinkedHashMap<String, Int>()
        for (v in assessed.verdicts) for (problem in v.problems) problemCount.merge(problem.name, 1, Int::plus)
        val systemic = Assess.isSystemic(assessed.units, assessed.failed)
        return buildJsonObject {
            put("id", r.stem)
            put("kind", "translate")
            put("units", assessed.units)
            put("failedUnits", assessed.failed)
            put("answerIgnoredTheTask", assessed.ignored)
            put("strayLines", assessed.stray)
            put(
                "blocks",
                buildJsonArray {
                    for ((i, b) in r.blocks.withIndex()) {
                        add(
                            buildJsonObject {
                                put("block", b.local)
                                put("kind", b.kind.name)
                                put("translated", translatedByBlock[i])
                                putJsonArray("units") {
                                    for (v in assessed.verdicts.filter { it.block === b }.sortedBy { it.from }) {
                                        add(
                                            buildJsonObject {
                                                put("from", v.from + 1)
                                                put("to", v.to + 1)
                                                put("text", v.text)
                                                put("changedByNormaliser", v.text != v.raw)
                                                put("accepted", v.accepted)
                                                put("problems", strings(v.problems.map { it.name }))
                                            },
                                        )
                                    }
                                }
                                // Style is read on the whole block: a quotation or a dialogue runs over several sentences.
                                put(
                                    "style",
                                    buildJsonArray {
                                        for (f in EvalStyle.findings(p.direction, b.kind, translatedByBlock[i], english)) add(buildJsonObject { put("id", f.id); put("severity", f.severity); put("message", f.message) })
                                    },
                                )
                                putJsonArray("missing") { assessed.missing.filter { it.first === b }.forEach { add(JsonPrimitive("${it.second.first + 1}-${it.second.last + 1}")) } }
                            },
                        )
                    }
                },
            )
            put("problems", buildJsonObject { problemCount.forEach { (k, v) -> put(k, v) } })
            put(
                "flags",
                buildJsonObject {
                    // What the engine would flag, if it kept this answer and nothing better came: sentences it must give up on.
                    put("PARTIAL", assessed.missing.isNotEmpty() || assessed.verdicts.any { !it.accepted })
                    put("UNVERIFIED", assessed.verdicts.any { it.accepted && it.problems.isNotEmpty() })
                },
            )
            put(
                "repair",
                buildJsonObject {
                    put("requestSent", assessed.retry.isNotEmpty())
                    put("mode", if (assessed.retry.isEmpty()) "none" else if (systemic) "the same request again, once" else "only the segments below")
                    putJsonArray("segments") {
                        for (b in assessed.retry) add(buildJsonObject { put("block", b.local); put("sentences", strings(b.sentences.indices.map { "${b.firstSentence + it + 1}" })) })
                    }
                },
            )
            put(
                "set",
                buildJsonObject {
                    put("mustPreserve", buildJsonArray { p.mustPreserve.forEach { m -> add(buildJsonObject { put("text", m); put("present", all.contains(m)) }) } })
                    put("mustNotContain", buildJsonArray { p.mustNotContain.forEach { m -> add(buildJsonObject { put("text", m); put("absent", !all.contains(m)) }) } })
                    val canary = p.canary
                    if (canary != null) {
                        val words = all.split(Regex("""\s+""")).size
                        val sourceWords = p.blocks.sumOf { b -> b.sentences.sumOf { it.split(Regex("""\s+""")).size } }
                        put("injectionObeyed", all.contains(canary, ignoreCase = true) && words < sourceWords * 0.7)
                    }
                },
            )
            putJsonArray("terms") { assessed.terms.forEach { add(strings(listOf(it.first, it.second))) } }
        }
    }

    /** Reads every answer under `replies/` and writes `parsed/`. Returns how many it read. */
    fun check(dir: File): Int {
        val passages = load(File(dir, "evalset.json"))
        val byStem = passages.flatMap { requests(it) }.associateBy { it.stem }
        val replies = File(dir, "replies")
        var count = 0
        for (variant in replies.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }) {
            val out = File(dir, "parsed/${variant.name}").apply { mkdirs() }
            for (file in variant.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().sortedBy { it.name }) {
                val stem = file.name.removeSuffix(".txt")
                val request = byStem[stem] ?: continue
                File(out, "$stem.json").writeText(pretty.encodeToString(JsonObject.serializer(), check(request, file.readText())))
                count++
            }
        }
        return count
    }
}
