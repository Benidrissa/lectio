package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.text.TextRange
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationView
import io.github.benidrissa.lectio.model.asBlock
import io.github.benidrissa.lectio.model.firstSourceSentence
import io.github.benidrissa.lectio.model.sentenceAt
import io.github.benidrissa.lectio.model.targetSentence
import java.util.Locale
import io.github.benidrissa.lectio.model.sentenceBounds as targetBounds

/*
 * Pure helpers that carry what the reader knows of the original text (sentence numbers, skim dimming, the marks of the questions, the
 * voice) over to a translated block. The translated block has its own sentences: see TranslatedBlock.
 */

/** Blocks whose text a model translates: running text and tables (cell by cell). Code, formulas and pictures are never sent. */
internal val Block.isTranslatable: Boolean
    get() = text.isNotBlank() && kind in TRANSLATABLE_KINDS

private val TRANSLATABLE_KINDS = setOf(BlockKind.HEADING, BlockKind.PARAGRAPH, BlockKind.LIST_ITEM, BlockKind.QUOTE, BlockKind.CAPTION, BlockKind.FOOTNOTE, BlockKind.TABLE)

/** True when [this] is text a model wrote (a block left as it is on purpose, [TranslatedOrigin.KEPT], is shown once, as the source). */
internal val TranslatedBlock.isWritten: Boolean get() = origin == TranslatedOrigin.MODEL && text.isNotBlank()

/**
 * The part of the translation that carries [range] of the source: whole translated sentences, from the one that carries the first
 * source sentence of the range to the one that carries the last. Null when the source has no sentences, so the mark keeps only its
 * button in the margin.
 */
internal fun mapSourceRange(source: Block, translation: TranslatedBlock, range: TextRange): TextRange? {
    if (source.sentenceStarts.isEmpty() || translation.sentenceStarts.isEmpty()) return null
    val first = translation.targetSentence(source.sentenceAt(range.min))
    val last = translation.targetSentence(source.sentenceAt(maxOf(range.min, range.max - 1)))
    return TextRange(translation.sentenceStarts[first], translation.targetBounds(last).second)
}

/**
 * Where the dimming of the skim mode starts in the translation, when it starts at [dimFrom] in the source: 0 stays 0, else the start
 * of the translated sentence that carries that source sentence. When that sentence also carries the one before, which is not
 * dimmed, the dimming starts after it (null when nothing follows).
 */
internal fun mapDimFrom(source: Block, translation: TranslatedBlock, dimFrom: Int): Int? {
    if (dimFrom <= 0) return 0
    if (translation.sentenceStarts.isEmpty()) return null
    val sentence = source.sentenceAt(dimFrom)
    val target = translation.targetSentence(sentence)
    val merged = sentence > 0 && translation.targetSentence(sentence - 1) == target
    return if (merged) translation.sentenceStarts.getOrNull(target + 1) else translation.sentenceStarts[target]
}

/**
 * The characters that hold the sentence the voice is on ([sentence] of the source [block], -1 for the whole block), in the text that
 * is drawn for the block: when the translation stands in place of the text and is there, those of the translated sentence that
 * carries it; else those of the source. The pages of the two-page reader turn on this range.
 */
internal fun shownSpokenRange(block: Block, sentence: Int, display: TranslationDisplay, view: TranslationView?): TextRange {
    if (display == TranslationDisplay.TRANSLATION && block.isTranslatable) {
        val written = view?.get(block.index)?.takeIf { it.isWritten }
        if (written != null) return spokenRange(written.asBlock(block), if (sentence < 0) -1 else written.targetSentence(sentence))
    }
    return spokenRange(block, sentence)
}

/** The source sentence that a touch at [offset] of the translated text stands for. */
internal fun sourceSentenceAt(shown: Block, translation: TranslatedBlock, offset: Int): Int =
    translation.firstSourceSentence(shown.sentenceAt(offset).coerceAtLeast(0))

/**
 * The word at [offset] of [text]: letters and digits, with a hyphen or a dot between two of them kept ("peut-être", "3.5") and the
 * apostrophe of an elision left out ("l'étude" gives "étude"). The character just before the offset counts when the finger fell on a
 * space or a mark right after a word. Null when there is no word there.
 */
internal fun wordAt(text: String, offset: Int): String? {
    if (text.isEmpty()) return null
    var at = offset.coerceIn(0, text.length - 1)
    if (!text[at].isLetterOrDigit() && at > 0 && text[at - 1].isLetterOrDigit()) at--
    if (!text[at].isLetterOrDigit()) return null

    fun joins(i: Int): Boolean = i in 1 until text.lastIndex && (text[i] == '-' || text[i] == '‑' || text[i] == '.') && text[i - 1].isLetterOrDigit() && text[i + 1].isLetterOrDigit()
    var start = at
    while (start > 0 && (text[start - 1].isLetterOrDigit() || joins(start - 1))) start--
    var end = at + 1
    while (end < text.length && (text[end].isLetterOrDigit() || joins(end))) end++
    return text.substring(start, end)
}

/**
 * True while the engine has said nothing yet about [block]: no translation, no failure. A block it kept on purpose (text already in
 * the target language, a number, a reference) is settled: it is shown once, as it is, and not as waiting.
 */
internal fun TranslationView?.isWaiting(block: Int): Boolean = this != null && get(block) == null && failure(block) == null

/** True for an amount that "%.2f" would not tell from nothing: above zero and below one cent. */
internal fun isBelowOneCent(amount: Double): Boolean = amount > 0.0 && amount < 0.01

/** "0,12 $" with a non-breaking space; two decimals, a comma. */
internal fun formatUsd(amount: Double): String = String.format(Locale.FRANCE, "%.2f", amount.coerceAtLeast(0.0)) + " $"
