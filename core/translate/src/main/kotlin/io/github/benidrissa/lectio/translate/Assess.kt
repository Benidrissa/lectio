package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.TranslationDirection

/** What the checks say about one unit of an answer: the translation of source sentences [from]..[to] of a block. */
internal class Verdict(val block: ReqBlock, val from: Int, val to: Int, val raw: String, val text: String, val problems: Set<Problem>, val accepted: Boolean)

/**
 * What a model's answer comes to: which units are kept, which stretches are asked for again, and the figures the circuit breaker
 * counts. Pure, so that the engine and the evaluation kit take the same decisions from the same text.
 */
internal class Assessment(
    val verdicts: List<Verdict>,
    /** Stretches of a block that the answer did not cover. */
    val missing: List<Pair<ReqBlock, IntRange>>,
    /** What a repair request would carry, in request form. */
    val retry: List<ReqBlock>,
    val units: Int,
    val failed: Int,
    /** True when most of the answer is untranslated text: the model answered something else (an instruction in the document, say). */
    val ignored: Boolean,
    val terms: List<Pair<String, String>>,
    val stray: Int,
)

internal object Assess {
    /**
     * Reads [replyText] as the answer to a request that carried [blocks]. [level] is the step of the repair ladder: at the last one
     * (3, the block as a single segment) a soft problem is tolerated and the text is kept, flagged. [truncated] drops the last line.
     */
    fun run(direction: TranslationDirection, blocks: List<ReqBlock>, replyText: String, truncated: Boolean, level: Int): Assessment {
        val parsed = Wire.parse(replyText)
        val answers = Wire.resolve(blocks, parsed, truncated)
        val verdicts = ArrayList<Verdict>()
        var instructionsIgnored = 0
        for (answer in answers) {
            // The segments of a block are put in the typography of their language together: a quotation may open in one and close in another.
            val texts = Typography.normalizeUnits(answer.units.map { it.text }, direction.target)
            for ((index, unit) in answer.units.withIndex()) {
                val text = texts[index]
                val source = sourceText(answer.block, unit.from, unit.to)
                val problems = Check.unit(direction, answer.block.kind, source, text)
                // Counted whatever the segment is made of: titles kept one by one are doubts, a whole answer of them is not a translation.
                if (Check.looksUntranslated(direction, source, text)) instructionsIgnored++
                verdicts.add(Verdict(answer.block, unit.from, unit.to, unit.text, text, problems, accepted = false))
            }
        }
        // A reply that is mostly untranslated text means the model answered something else.
        val ignored = verdicts.size >= 3 && instructionsIgnored * 5 >= verdicts.size * 3
        val judged = verdicts.map { v -> Verdict(v.block, v.from, v.to, v.raw, v.text, v.problems, accepted = !ignored && Check.accepts(v.problems, level)) }
        val badBy = LinkedHashMap<ReqBlock, MutableList<Int>>()
        var units = 0
        var failed = 0
        for (v in judged) {
            units++
            if (!v.accepted) {
                failed++
                badBy.getOrPut(v.block) { ArrayList() }.addAll(v.from..v.to)
            }
        }
        val missing = ArrayList<Pair<ReqBlock, IntRange>>()
        for (answer in answers) {
            for (run in runs(answer.missing)) {
                missing.add(answer.block to run)
                badBy.getOrPut(answer.block) { ArrayList() }.addAll(run)
                failed++
                units++
            }
        }
        val retry = badBy.flatMap { (block, sentences) -> runs(sentences.distinct()).map { rest(block, it.first, it.last) } }
        return Assessment(judged, missing, retry, units, failed, ignored, if (ignored) emptyList() else parsed.terms, parsed.stray)
    }

    /**
     * True when nearly everything failed the checks (at least 8 units in 10, and at least 3 units): the cause is not one sentence but the
     * whole answer (the wrong language, an instruction obeyed, a format ignored). The same request is then asked once more, and the
     * ladder is not climbed.
     */
    fun isSystemic(units: Int, failed: Int): Boolean = units >= 3 && failed * 10 >= units * 8

    /** The source text a stretch stands for: its sentences joined, with the line breaks of a table kept. */
    fun sourceText(block: ReqBlock, from: Int, to: Int): String =
        if (block.sentences.size == block.covers) {
            block.sentences.subList(from - block.firstSentence, to - block.firstSentence + 1).joinToString(if (block.kind == BlockKind.TABLE) "\n" else " ")
        } else {
            block.sentences.joinToString(" ")
        }

    /** Neighbouring sentences as ranges: they are asked for together, not one by one. */
    fun runs(sentences: List<Int>): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        var prev = -1
        for (s in sentences.sorted()) {
            if (start < 0) start = s else if (s != prev + 1) {
                out.add(start..prev)
                start = s
            }
            prev = s
        }
        if (start >= 0) out.add(start..prev)
        return out
    }

    /** A request for sentences [from]..[to] of [block], which failed. A joined segment is asked again as it was. */
    private fun rest(block: ReqBlock, from: Int, to: Int): ReqBlock =
        if (block.sentences.size != block.covers) {
            ReqBlock(block.local, block.docBlock, block.kind, block.level, block.firstSentence, block.sentences, block.covers, block.after)
        } else {
            ReqBlock(block.local, block.docBlock, block.kind, block.level, from, block.sentences.subList(from - block.firstSentence, to - block.firstSentence + 1), after = if (to == block.lastSentence) block.after else emptyList())
        }
}
