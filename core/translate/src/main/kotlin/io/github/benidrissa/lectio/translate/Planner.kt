package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.sentence

/** How much one request may carry. The cloud model takes a lot and answers whole; the model on the phone takes one small block. */
internal class Budget(
    val maxWords: Int,
    val maxSentences: Int,
    val maxBlocks: Int,
    /** The very first request of a burst is smaller, so that what is on screen arrives soon. */
    val firstWords: Int,
    /** Words of context kept before and after the excerpt. */
    val precedingWords: Int,
    val followingWords: Int,
    val precedingBlocks: Int,
) {
    companion object {
        val CLOUD = Budget(maxWords = 700, maxSentences = 90, maxBlocks = 40, firstWords = 300, precedingWords = 120, followingWords = 60, precedingBlocks = 2)
        val LOCAL = Budget(maxWords = 180, maxSentences = 14, maxBlocks = 1, firstWords = 180, precedingWords = 0, followingWords = 0, precedingBlocks = 0)

        fun of(engine: AiEngineKind): Budget = if (engine == AiEngineKind.CLOUD) CLOUD else LOCAL
    }
}

/**
 * What a request asks for: stretches of blocks, in reading order. [careful] is a translation the reader asked to be done again.
 * [titles] is the table of contents: headings that are not neighbours in the document, asked for together as the outline they are.
 */
internal class Batch(val blocks: List<ReqBlock>, val careful: Boolean = false, val titles: Boolean = false) {
    val firstDocBlock: Int get() = blocks.first().docBlock
    val lastDocBlock: Int get() = blocks.last().docBlock
    val words: Int get() = blocks.sumOf { b -> b.sentences.sumOf { countWords(it) } }
}

internal object Planner {
    /** True when the block is passed on as it is: nothing to translate in it. */
    fun isKept(block: Block, direction: TranslationDirection): Boolean =
        when {
            block.kind == BlockKind.CODE || block.kind == BlockKind.FORMULA || block.kind == BlockKind.REFERENCE -> true
            block.text.isBlank() -> true
            Check.isInert(block.text) -> true
            // A term set in the listing font (a name in a definition list of a manual): an identifier is not translated.
            isSetInCode(block) -> true
            // Long enough to be sure of the language, and already in the language wanted.
            countWords(block.text) >= 12 && Languages.clearly(block.text, direction.target) -> true
            else -> false
        }

    /** True when a few words, all of them in the listing font ([SpanKind.CODE] over the whole text): a name of the program, not a sentence. */
    private fun isSetInCode(block: Block): Boolean {
        if (block.spans.isEmpty()) return false
        val first = block.text.indexOfFirst { !it.isWhitespace() }
        val last = block.text.indexOfLast { !it.isWhitespace() }
        if (first < 0 || countWords(block.text) > MAX_CODE_TERM_WORDS) return false
        return block.spans.any { it.kind == SpanKind.CODE && it.start <= first && it.end > last }
    }

    private const val MAX_CODE_TERM_WORDS = 4

    fun sentencesOf(block: Block): List<String> =
        // A table is one segment, as the document holds it: trimming would eat the tab of an empty first cell (Block.sentence does).
        if (block.kind == BlockKind.TABLE) listOf(block.text.trimEnd().trimStart('\n', '\r')).filter { it.isNotEmpty() } else if (block.sentenceStarts.isEmpty()) listOf(block.text.trim()).filter { it.isNotEmpty() } else block.sentenceStarts.indices.map { block.sentence(it) }

    /** The block as it is asked for: whole, or only the stretches [missing] of it. The note about what follows goes with the last piece. */
    private fun pieces(block: Block, after: List<String>, missing: List<IntRange>?): List<ReqBlock> {
        if (missing == null) return listOf(whole(block, after))
        val all = sentencesOf(block)
        return missing.mapNotNull { r ->
            if (r.first < 0 || r.last >= all.size || r.isEmpty()) null else ReqBlock(0, block.index, block.kind, block.level, r.first, all.subList(r.first, r.last + 1), after = if (r.last == all.lastIndex) after else emptyList())
        }
    }

    private fun whole(block: Block, after: List<String>): ReqBlock = ReqBlock(0, block.index, block.kind, block.level, 0, sentencesOf(block), after = after)

    /** At most this many blocks that are not translated are named after a block, and only this many are looked at. */
    private const val MAX_NOTES = 3
    private const val MAX_LOOKED_AT = 6

    private fun keptLabel(block: Block): String? =
        when {
            block.kind == BlockKind.CODE -> "code"
            block.kind == BlockKind.FORMULA -> "formula"
            block.kind == BlockKind.REFERENCE -> "reference"
            block.kind == BlockKind.IMAGE -> "picture"
            block.kind == BlockKind.TABLE -> "table"
            block.text.isBlank() -> null
            else -> "text"
        }

    /**
     * What is displayed right after block [index] and is not translated, one description per block, the same neighbours together: a
     * formula that follows "la formule suivante :" would otherwise vanish from the excerpt and leave the sentence dangling. Empty when
     * the next block is translated. Costs a dozen tokens a block, and nothing for a document without such blocks.
     */
    fun keptNotes(content: DocumentContent, index: Int, direction: TranslationDirection): List<String> {
        val notes = ArrayList<String>()
        var j = index + 1
        while (j < content.blocks.size && j <= index + MAX_LOOKED_AT && notes.size < MAX_NOTES) {
            val b = content.blocks[j]
            if (!isKept(b, direction)) break
            val label = keptLabel(b)
            if (label != null && notes.lastOrNull() != "$label, shown as it is") notes.add("$label, shown as it is")
            j++
        }
        return notes
    }

    /**
     * The blocks the reader reports as on screen, cut at [maxWords]: a window that is absurdly large (a screen that says it shows the
     * whole document) must not turn into the translation of the whole document.
     */
    fun screen(content: DocumentContent, window: IntRange, maxWords: Int): List<Int> {
        val out = ArrayList<Int>()
        var words = 0
        for (i in window.first..window.last.coerceAtMost(content.blocks.lastIndex)) {
            if (i < 0) continue
            // The first block is always taken, whatever its size: a block is the unit of translation and of display (the reader shows
            // a block whole, and a translation is a block), and a block of thousands of words is rare. It is sent in requests of at
            // most Budget.CLOUD words, one after the other, and the spending pause is asked before each of them (ensureMaySend), so
            // that such a block can cost at most one step before the person is asked.
            if (out.isNotEmpty() && words >= maxWords) break
            out.add(i)
            words += countWords(content.blocks[i].text)
        }
        return out
    }

    /**
     * How much of what is on screen is already written in the language to translate into: the words of the blocks that have text to
     * translate, and, among them, the words of the blocks that are plainly in the target language. A verdict needs enough words to
     * mean something; until then it is null.
     */
    fun languageShare(content: DocumentContent, blocks: List<Int>, direction: TranslationDirection): Pair<Int, Int>? {
        var candidate = 0
        var sameLanguage = 0
        for (i in blocks) {
            val block = content.blocks.getOrNull(i) ?: continue
            if (block.kind == BlockKind.CODE || block.kind == BlockKind.FORMULA || block.kind == BlockKind.REFERENCE) continue
            if (block.text.isBlank() || Check.isInert(block.text)) continue
            val words = countWords(block.text)
            candidate += words
            if (words >= 8 && Languages.clearly(block.text, direction.target)) sameLanguage += words
        }
        return if (candidate >= MIN_WORDS_FOR_LANGUAGE) sameLanguage to candidate else null
    }

    /** True when most of the words that were to be translated are already in the target language. */
    fun mostlyTargetLanguage(share: Pair<Int, Int>): Boolean = share.first * 2 > share.second

    const val MIN_WORDS_FOR_LANGUAGE = 40

    /**
     * Cuts [order] (document blocks to translate, in the order they are wanted) into batches of whole blocks. Consecutive blocks go
     * together as long as the budget allows; a block that is far from the previous one starts a new batch, and so does a block that
     * alone exceeds the budget. [firstSmaller] makes the first batch smaller, so that what is on screen arrives soon.
     *
     * [missing] says, for a block of which some sentences are already translated (and paid for), the stretches that are not: only those
     * are asked for. Null is the whole block.
     */
    fun batches(
        content: DocumentContent,
        order: List<Int>,
        direction: TranslationDirection,
        budget: Budget,
        firstSmaller: Boolean,
        missing: (Int) -> List<IntRange>? = { null },
    ): List<Batch> {
        val result = ArrayList<Batch>()
        var current = ArrayList<ReqBlock>()
        var words = 0
        var sentences = 0
        var last = -1

        fun limit() = if (firstSmaller && result.isEmpty()) budget.firstWords else budget.maxWords

        fun flush() {
            if (current.isNotEmpty()) result.add(Batch(current.mapIndexed { i, b -> b.withLocal(i + 1) }))
            current = ArrayList()
            words = 0
            sentences = 0
        }

        fun adjacent(index: Int): Boolean {
            if (last < 0) return true
            if (index <= last) return false
            return (last + 1 until index).all { isKept(content.blocks[it], direction) }
        }
        for (index in order) {
            val block = content.blocks.getOrNull(index) ?: continue
            if (isKept(block, direction)) continue
            if (!adjacent(index)) flush()
            val notes = keptNotes(content, block.index, direction)
            val pieces = pieces(block, notes, missing(index))
            for (piece in pieces) {
                val w = piece.sentences.sumOf { countWords(it) }
                if (current.isNotEmpty() && (words + w > limit() || sentences + piece.sentences.size > budget.maxSentences || current.size >= budget.maxBlocks)) flush()
                current.add(piece)
                words += w
                sentences += piece.sentences.size
            }
            last = index
        }
        flush()
        return result
    }

    /**
     * The titles the table of contents shows ([order]: heading blocks, in the order of the list) as one batch, cut at the budget; what
     * does not fit is for the next one. They are not neighbours in the document, but they are one text, the outline, and each is a few
     * words: asked for one by one, each would pay for a request and its context. Null when none of them has anything to translate.
     */
    fun titles(
        content: DocumentContent,
        order: List<Int>,
        direction: TranslationDirection,
        budget: Budget,
        missing: (Int) -> List<IntRange>? = { null },
    ): Batch? {
        val current = ArrayList<ReqBlock>()
        var words = 0
        var sentences = 0
        outer@ for (index in order) {
            val block = content.blocks.getOrNull(index) ?: continue
            if (block.kind != BlockKind.HEADING || isKept(block, direction)) continue
            // No note about what follows a title: in the table, what follows it is the next title.
            for (piece in pieces(block, emptyList(), missing(index))) {
                val w = piece.sentences.sumOf { countWords(it) }
                if (current.isNotEmpty() && (words + w > budget.maxWords || sentences + piece.sentences.size > budget.maxSentences || current.size >= budget.maxBlocks)) break@outer
                current.add(piece)
                words += w
                sentences += piece.sentences.size
            }
        }
        return if (current.isEmpty()) null else Batch(current.mapIndexed { i, b -> b.withLocal(i + 1) }, titles = true)
    }

    /** The requests that carry [blocks]: one when they fit the budget, else several, cutting a long block between sentences. */
    fun split(blocks: List<ReqBlock>, budget: Budget): List<List<ReqBlock>> {
        val out = ArrayList<List<ReqBlock>>()
        var current = ArrayList<ReqBlock>()
        var words = 0
        var sentences = 0
        fun flush() {
            if (current.isNotEmpty()) out.add(current.mapIndexed { i, b -> b.withLocal(i + 1) })
            current = ArrayList()
            words = 0
            sentences = 0
        }
        for (block in blocks) {
            val w = block.sentences.sumOf { countWords(it) }
            if (w > budget.maxWords || block.sentences.size > budget.maxSentences) {
                flush()
                var start = 0
                var group = ArrayList<String>()
                var gw = 0
                block.sentences.forEachIndexed { i, sentence ->
                    val sw = countWords(sentence)
                    if (group.isNotEmpty() && (gw + sw > budget.maxWords || group.size >= budget.maxSentences)) {
                        out.add(listOf(ReqBlock(1, block.docBlock, block.kind, block.level, block.firstSentence + start, group)))
                        start = i
                        group = ArrayList()
                        gw = 0
                    }
                    group.add(sentence)
                    gw += sw
                }
                if (group.isNotEmpty()) out.add(listOf(ReqBlock(1, block.docBlock, block.kind, block.level, block.firstSentence + start, group, after = block.after)))
                continue
            }
            if (current.isNotEmpty() && (words + w > budget.maxWords || sentences + block.sentences.size > budget.maxSentences || current.size >= budget.maxBlocks)) flush()
            current.add(block)
            words += w
            sentences += block.sentences.size
        }
        flush()
        return out
    }

    // ---- context ---------------------------------------------------------------------------------------------------------

    // The line break inside a cell of a table (U+2028) is not a space for \s: it must neither reach the model raw nor glue two words.
    private val spaces = Regex("""[\s\u2028]+""")

    private fun lastWords(text: String, n: Int): String {
        val whole = text.replace(CELL_BREAK, ' ').trim()
        val words = whole.split(spaces)
        return if (words.size <= n) whole else "… " + words.takeLast(n).joinToString(" ")
    }

    private fun firstWords(text: String, n: Int): String {
        val whole = text.replace(CELL_BREAK, ' ').trim()
        val words = whole.split(spaces)
        return if (words.size <= n) whole else words.take(n).joinToString(" ") + " …"
    }

    /** "3 Methods › 3.2 Sample": the headings above the first block, outermost first, at most three. */
    fun sectionPath(content: DocumentContent, block: Int): String {
        val sections = content.sections
        if (sections.isEmpty()) return ""
        var index = content.blocks.getOrNull(block)?.section?.coerceIn(0, sections.lastIndex) ?: return ""
        val path = ArrayList<String>()
        var level = sections[index].level + 1
        while (index >= 0 && path.size < 3) {
            val s = sections[index]
            if (s.title.isNotBlank() && s.level < level) {
                path.add(0, s.title.trim())
                level = s.level
            }
            index--
        }
        return path.joinToString(" › ")
    }

    /** The kinds of block whose translation depends on what follows them: a heading on what it introduces, an item on its sisters. */
    private fun needsFollowing(kind: BlockKind) = kind == BlockKind.HEADING || kind == BlockKind.LIST_ITEM

    /**
     * The smallest context that keeps the quality: what the document is (title, kind, place in the outline), the two blocks before the
     * excerpt with their translation when they have one, the terms already settled that appear in it, and, only when the excerpt ends
     * on a heading or an item of a list, the start of what follows. Never anything about the person.
     */
    fun context(
        content: DocumentContent,
        info: DocumentInfo,
        batch: Batch,
        budget: Budget,
        known: (Int) -> String?,
        glossary: List<Pair<String, String>>,
    ): ContextInfo {
        if (batch.titles) return outlineContext(content, info, batch, budget, known, glossary)
        val preceding = ArrayList<Preceding>()
        var remaining = budget.precedingWords
        var i = batch.firstDocBlock - 1
        val firstBlock = batch.blocks.first()
        // A request that starts in the middle of a block has that block's earlier sentences just before it.
        if (firstBlock.firstSentence > 0 && budget.precedingBlocks > 0) {
            val own = sentencesOf(content.blocks[firstBlock.docBlock]).take(firstBlock.firstSentence).joinToString(" ")
            preceding.add(0, Preceding(lastWords(own, remaining), null))
            remaining -= countWords(own)
        }
        while (i >= 0 && preceding.size < budget.precedingBlocks && remaining > 0) {
            val b = content.blocks[i]
            if (b.text.isNotBlank() && b.kind != BlockKind.CODE && b.kind != BlockKind.FORMULA && b.kind != BlockKind.IMAGE) {
                val translated = known(i)
                preceding.add(0, Preceding(lastWords(b.text, remaining), translated?.let { lastWords(it, remaining) }))
                remaining -= countWords(b.text)
            }
            i--
        }
        var following: String? = null
        if (budget.followingWords > 0 && needsFollowing(batch.blocks.last().kind)) {
            var j = batch.lastDocBlock + 1
            while (j < content.blocks.size && following == null) {
                val b = content.blocks[j]
                if (b.text.isNotBlank() && b.kind != BlockKind.CODE && b.kind != BlockKind.FORMULA) following = firstWords(b.text, budget.followingWords)
                j++
            }
        }
        return ContextInfo(info.title, info.docType, sectionPath(content, batch.firstDocBlock), termsIn(batch, glossary), preceding, following)
    }

    /** The terms already settled that appear in the excerpt, the most recent thirty. */
    private fun termsIn(batch: Batch, glossary: List<Pair<String, String>>): List<Pair<String, String>> {
        val text = batch.blocks.joinToString("\n") { b -> b.sentences.joinToString(" ") }.lowercase()
        return glossary.filter { text.contains(it.first.lowercase()) }.takeLast(30)
    }

    /** Where an excerpt made of the titles of the table of contents stands in the document: said in the place of a section's path. */
    const val TABLE_OF_CONTENTS = "table of contents (the headings of the document)"

    /**
     * The context of the titles of the table of contents: what the document is, that the excerpt is its outline, the terms already
     * settled, and the titles just before the first of them in the outline, with their translation when it is known, so that the
     * table reads as one. Never the text around a title: the paragraph before the first one says nothing about the others.
     */
    private fun outlineContext(
        content: DocumentContent,
        info: DocumentInfo,
        batch: Batch,
        budget: Budget,
        known: (Int) -> String?,
        glossary: List<Pair<String, String>>,
    ): ContextInfo {
        val preceding = ArrayList<Preceding>()
        val first = batch.firstDocBlock
        var s = (content.blocks.getOrNull(first)?.section ?: 0).coerceAtMost(content.sections.lastIndex)
        while (s >= 0 && preceding.size < budget.precedingBlocks) {
            val section = content.sections[s]
            val heading = content.blocks.getOrNull(section.firstBlock)
            if (section.firstBlock < first && section.title.isNotBlank() && heading?.kind == BlockKind.HEADING) {
                preceding.add(0, Preceding(lastWords(heading.text, budget.precedingWords), known(heading.index)?.let { lastWords(it, budget.precedingWords) }))
            }
            s--
        }
        return ContextInfo(info.title, info.docType, TABLE_OF_CONTENTS, termsIn(batch, glossary), preceding, null)
    }
}
