package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.text.Lang
import io.github.benidrissa.lectio.text.Sentences
import io.github.benidrissa.lectio.text.Words
import kotlin.math.ln

/** One sentence of the document with the exact place it occupies, so that a question can point at it. */
internal data class Sent(
    val section: Int,
    val block: Int,
    /** `[start, end)` in the block's text, without surrounding spaces. */
    val start: Int,
    val end: Int,
    val text: String,
    val firstInBlock: Boolean,
    val lastInBlock: Boolean,
    val words: Int,
    /** Content stems, repeats kept. */
    val stems: List<String>,
) {
    val passage: Passage get() = Passage(block, start, end)
}

/** The running text of one section: its prose blocks and their sentences. */
internal class SectionText(
    /** Position in [DocIndex.sections]. */
    val pos: Int,
    val section: Section,
    val blocks: List<Block>,
    val sentences: List<Sent>,
    val words: Int,
) {
    val index: Int get() = section.index
    val role: SectionRole get() = section.role
    val title: String get() = section.title
}

/**
 * The document as the rules see it: sections with their sentences, and how rare each word is across sections and paragraphs, so that
 * "telling" sentences and terms can be told from filler.
 *
 * Only the blocks `[firstBlock, lastBlock]` are read, so that working on one chapter of a very long book costs what the chapter costs,
 * not what the book costs. Sections that are not text to ask about (front matter, references, appendices, exercises, key terms,
 * glossaries, summaries of formulas, and everything under such a heading), and blocks that are captions, printed exercises or term
 * lists, are left out: no question, idea or prompt is ever made from them, and their words do not weigh in the scores.
 */
internal class DocIndex(val content: DocumentContent, val language: String, firstBlock: Int = 0, lastBlock: Int = Int.MAX_VALUE) {
    val lex: Lexicon = Lexicon.of(language)
    val sections: List<SectionText>
    private val byIndex: Map<Int, SectionText>
    private val sectionTf: List<Map<String, Int>>
    private val sectionDf: Map<String, Int>
    private val blockDf: Map<String, Int>
    private val blockCount: Int
    private val lowerCaseWords: Set<String>

    init {
        val lowerWords = HashSet<String>()
        val built = ArrayList<SectionText>()
        val tfs = ArrayList<Map<String, Int>>()
        val sDf = HashMap<String, Int>()
        val bDf = HashMap<String, Int>()
        var blocks = 0
        val skipped = skippedSections(content)
        for (section in content.sections) {
            if (section.index in skipped) continue
            val from = maxOf(section.firstBlock, firstBlock, 0)
            val to = minOf(section.lastBlock, lastBlock, content.blocks.lastIndex)
            if (from > to) continue
            val candidates = content.blocks.subList(from, to + 1).filter { it.isProse && it.text.isNotBlank() }
            val prose = ArrayList<Block>()
            val sentences = ArrayList<Sent>()
            val perBlock = ArrayList<List<Sent>>()
            var printed = 0
            for (block in candidates) {
                if (Printed.isCaption(block.text)) continue
                val own = sentencesOf(block, section.index, language)
                if (Printed.isExerciseBlock(block.text, own.map { it.text }, lex)) {
                    printed++
                    continue
                }
                if (own.isEmpty()) continue
                prose.add(block)
                sentences.addAll(own)
                perBlock.add(own)
            }
            // Exercises under a heading that does not say so: most of the section is printed questions.
            if (printed >= 3 && printed * 2 >= candidates.size) continue
            if (sentences.isEmpty()) continue
            for (block in prose) for (word in lowerCaseRun.findAll(block.text)) lowerWords.add(word.value)
            val tf = HashMap<String, Int>()
            for (sentence in sentences) for (stem in sentence.stems) tf.merge(stem, 1, Int::plus)
            for (stem in tf.keys) sDf.merge(stem, 1, Int::plus)
            for (own in perBlock) {
                blocks++
                val seen = HashSet<String>()
                for (sentence in own) seen.addAll(sentence.stems)
                for (stem in seen) bDf.merge(stem, 1, Int::plus)
            }
            built.add(SectionText(built.size, section, prose, sentences, prose.sumOf { countWords(it.text) }))
            tfs.add(tf)
        }
        sections = built
        byIndex = built.associateBy { it.index }
        sectionTf = tfs
        sectionDf = sDf
        blockDf = bDf
        blockCount = blocks
        lowerCaseWords = lowerWords
    }

    /** True when the document writes [word] in lower case somewhere: it is a common word, not a name that only looks capitalised. */
    fun spelledLower(word: String): Boolean = word.lowercase() in lowerCaseWords

    /**
     * How telling a stem is: frequent in its own section, rare in the others and in the document's paragraphs. Always at least 1.5.
     * [sectionPos] is the position of the section the stem is read in, or null for the document as a whole.
     */
    fun weight(stem: String, sectionPos: Int? = null): Double {
        val sectionsTotal = sections.size.coerceAtLeast(1)
        val idfSection = ln((sectionsTotal + 1.0) / ((sectionDf[stem] ?: 0) + 1.0)) + 1.0
        val idfBlock = ln((blockCount + 1.0) / ((blockDf[stem] ?: 0) + 1.0)) + 1.0
        val tf = if (sectionPos != null) (sectionTf.getOrNull(sectionPos)?.get(stem) ?: 1) else 1
        return (1.0 + ln(tf.coerceAtLeast(1).toDouble())) * (idfSection + 0.5 * idfBlock)
    }

    fun section(index: Int): SectionText? = byIndex[index]

    private fun sentencesOf(block: Block, sectionIndex: Int, language: String): List<Sent> {
        val text = block.text
        val starts = startsOf(block, language)
        val out = ArrayList<Sent>()
        for (k in starts.indices) {
            var a = starts[k]
            var b = if (k + 1 < starts.size) starts[k + 1] else text.length
            while (a < b && text[a].isWhitespace()) a++
            while (b > a && text[b - 1].isWhitespace()) b--
            if (b <= a) continue
            val sentence = text.substring(a, b)
            out.add(
                Sent(
                    section = sectionIndex,
                    block = block.index,
                    start = a,
                    end = b,
                    text = sentence,
                    firstInBlock = out.isEmpty(),
                    lastInBlock = false,
                    words = countWords(sentence),
                    stems = Words.stems(sentence, language),
                ),
            )
        }
        if (out.isNotEmpty()) out[out.lastIndex] = out.last().copy(lastInBlock = true)
        return out
    }

    /** The block's own sentence starts when they make sense, else ours. */
    private fun startsOf(block: Block, language: String): List<Int> {
        val given = block.sentenceStarts
        val valid = given.isNotEmpty() && given.first() >= 0 && given.last() < block.text.length && given.zipWithNext().all { (x, y) -> x < y }
        val starts = if (valid) given else Sentences.starts(block.text, language)
        return if (starts.isEmpty() || starts.first() > 0) listOf(0) + starts else starts
    }
}

/**
 * The sections that are not running text to ask about: by role, by what their heading says, or because a heading above them does
 * ("Exercices" and the sub-headings under it). One pass over the sections, never over the blocks.
 */
private fun skippedSections(content: DocumentContent): Set<Int> {
    val out = HashSet<Int>()
    val stack = ArrayList<Pair<Int, Boolean>>()
    for (section in content.sections) {
        val own = section.role in Scope.skippedRoles || Printed.headingSkipped(section.title)
        if (section.level <= 0) {
            stack.clear()
            if (own) out.add(section.index)
            continue
        }
        while (stack.isNotEmpty() && stack.last().first >= section.level) stack.removeAt(stack.lastIndex)
        val skipped = own || (stack.lastOrNull()?.second ?: false)
        stack.add(section.level to skipped)
        if (skipped) out.add(section.index)
    }
    return out
}

private val lowerCaseRun = Regex("""(?<![\p{L}\p{N}])\p{Ll}[\p{L}\p{N}]*""")

/** The language the rules and prompts use for a document: its own when it is French or English, else a guess, else French. */
internal fun resolveLanguage(info: DocumentInfo, content: DocumentContent): String {
    val declared = info.language.lowercase().take(2)
    if (declared == "fr" || declared == "en") return declared
    val sample = content.blocks.asSequence().filter { it.isProse }.take(80).joinToString(" ") { it.text }
    return if (Lang.detect(sample) == "en") "en" else "fr"
}

/** Which sections a run works on. */
internal object Scope {
    val skippedRoles = setOf(SectionRole.FRONT_MATTER, SectionRole.REFERENCES, SectionRole.APPENDIX, SectionRole.EXERCISES)
    private val key = setOf(SectionRole.ABSTRACT, SectionRole.SUMMARY, SectionRole.CONCLUSION, SectionRole.RECOMMENDATIONS)

    /** Fewer words than this is a caption or a note, not running text. */
    const val MIN_WORDS = 20

    fun eligible(index: DocIndex): List<SectionText> =
        index.sections.filter { it.role !in skippedRoles && it.words >= MIN_WORDS && it.sentences.any { s -> s.words >= 6 } }

    fun isKey(role: SectionRole): Boolean = role in key

    fun sections(index: DocIndex, focus: PlanFocus): List<SectionText> {
        val all = eligible(index)
        return when (focus) {
            PlanFocus.WHOLE_DOCUMENT -> all
            PlanFocus.KEY_SECTIONS -> {
                val keys = all.filter { it.role in key }
                if (keys.isNotEmpty()) keys else listOfNotNull(all.firstOrNull(), all.lastOrNull()).distinct()
            }
        }
    }
}

/**
 * Shares [total] among entries in proportion to [weights], at least one each while [total] lasts (the entries with the highest
 * [priority] first), and at most [cap] each.
 */
internal fun distribute(total: Int, weights: List<Int>, cap: Int = Int.MAX_VALUE, priority: List<Int> = weights): IntArray {
    val n = weights.size
    val out = IntArray(n)
    if (n == 0 || total <= 0) return out
    val order = weights.indices.sortedWith(compareByDescending<Int> { priority[it] }.thenBy { it })
    var left = total
    for (i in order) {
        if (left == 0) break
        out[i] = 1
        left--
    }
    val sum = weights.sumOf { it.coerceAtLeast(1).toLong() }.toDouble()
    while (left > 0) {
        var best = -1
        var bestDeficit = -Double.MAX_VALUE
        for (i in 0 until n) {
            if (out[i] >= cap) continue
            val deficit = total * weights[i].coerceAtLeast(1) / sum - out[i]
            if (deficit > bestDeficit) {
                bestDeficit = deficit
                best = i
            }
        }
        if (best < 0) break
        out[best]++
        left--
    }
    return out
}

/** A piece of a section sent to a model in one request. */
internal class Chunk(val text: String, val words: Int)

/** Cuts a section into pieces of about 900 words on paragraph boundaries, because small on-device models have a short context. */
internal object Chunker {
    const val TARGET_WORDS = 900

    fun chunks(section: SectionText): List<Chunk> {
        val pieces = ArrayList<Pair<String, Int>>()
        for (block in section.blocks) {
            val words = countWords(block.text)
            if (words <= TARGET_WORDS + TARGET_WORDS / 5) {
                pieces.add(block.text to words)
                continue
            }
            // A single enormous paragraph: group its sentences.
            val builder = StringBuilder()
            var count = 0
            for (sentence in section.sentences.filter { it.block == block.index }) {
                if (count > 0 && count + sentence.words > TARGET_WORDS) {
                    pieces.add(builder.toString() to count)
                    builder.setLength(0)
                    count = 0
                }
                if (builder.isNotEmpty()) builder.append(' ')
                builder.append(sentence.text)
                count += sentence.words
            }
            if (count > 0) pieces.add(builder.toString() to count)
        }
        val chunks = ArrayList<Chunk>()
        val builder = StringBuilder()
        var count = 0
        for ((text, words) in pieces) {
            if (count > 0 && count + words > TARGET_WORDS + TARGET_WORDS / 5) {
                chunks.add(Chunk(builder.toString(), count))
                builder.setLength(0)
                count = 0
            }
            if (builder.isNotEmpty()) builder.append("\n\n")
            builder.append(text)
            count += words
        }
        if (count > 0) chunks.add(Chunk(builder.toString(), count))
        // A short tail travels with the piece before it rather than costing a request of its own.
        if (chunks.size >= 2 && chunks.last().words < TARGET_WORDS / 4) {
            val tail = chunks.removeAt(chunks.lastIndex)
            val head = chunks.removeAt(chunks.lastIndex)
            chunks.add(Chunk(head.text + "\n\n" + tail.text, head.words + tail.words))
        }
        return chunks
    }
}
