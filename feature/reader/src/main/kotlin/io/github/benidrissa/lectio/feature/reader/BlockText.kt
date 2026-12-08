package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.model.clips
import java.io.File

/** The colours that the text of a block can carry besides its own: skim dimming, the spoken sentence, the marks of the questions, search. */
internal data class BlockPalette(
    val dimmed: Color,
    val spoken: Color,
    val answerPassage: Color,
    val match: Color,
    val currentMatch: Color,
    val link: Color,
    val codeBackground: Color,
    /** The colours of a listing: reserved words, quoted strings, comments, numbers. Unspecified leaves the colour of the text. */
    val codeKeyword: Color = Color.Unspecified,
    val codeString: Color = Color.Unspecified,
    val codeComment: Color = Color.Unspecified,
    val codeNumber: Color = Color.Unspecified,
)

/** What is laid over the plain text of a block at this moment. Every range is `[start, end)` in the block's text. */
internal data class BlockOverlay(
    /** Everything from here to the end is dimmed (skim mode). 0 dims the whole block. */
    val dimFrom: Int? = null,
    /**
     * The sentences that stay in the colour of the text inside the dimmed part: those an AI chose in a paragraph, when they are not
     * the first one. Empty when the dimming simply starts after the first sentence.
     */
    val kept: List<TextRange> = emptyList(),
    /** The sentences the skim mode puts forward: they are set in a heavier weight, so that the eye goes from one to the next. */
    val emphasis: List<TextRange> = emptyList(),
    /** Passages that answer one of the person's questions. */
    val passages: List<TextRange> = emptyList(),
    /** The sentence the voice is reading. */
    val spoken: TextRange? = null,
    val matches: List<TextRange> = emptyList(),
    val currentMatch: TextRange? = null,
)

/**
 * The weight of the sentence that the skim mode puts forward. Dimming the rest was not enough to tell the two apart at a glance, in
 * the dark theme above all: the weight says it whatever the colours. Fonts without a semi-bold fall on their bold.
 */
internal val SKIM_EMPHASIS_WEIGHT = FontWeight.SemiBold

/**
 * The styled text of a block: its own inline formatting first, then the overlays in order of importance, so that the most important one
 * wins where they meet (the current search match over the spoken sentence over the mark of a question).
 */
internal fun buildBlockText(
    block: Block,
    overlay: BlockOverlay,
    palette: BlockPalette,
    linkListener: LinkInteractionListener?,
    /** The language of the text when it is not the document's own (a translation), so that speech and hyphenation use the right one. */
    locale: LocaleList? = null,
): AnnotatedString {
    val text = block.text
    val clips = block.clips
    val builder =
        if (clips.isEmpty()) {
            AnnotatedString.Builder(text)
        } else {
            // Each sign of a piece of the page is handed to the text as inline content, under the same characters: every offset
            // of the block (sentences, marks, matches) keeps its meaning.
            AnnotatedString.Builder().apply {
                var from = 0
                for (span in clips.sortedBy { it.start }) {
                    if (span.start < from) continue
                    append(text, from, span.start)
                    appendInlineContent(clipId(span), text.substring(span.start, span.end))
                    from = span.end
                }
                append(text, from, text.length)
            }
        }
    if (locale != null && text.isNotEmpty()) builder.addStyle(SpanStyle(localeList = locale), 0, text.length)
    // First, so that the bold words of the text itself stay bolder than the sentence around them.
    for (range in overlay.emphasis) {
        val start = range.min.coerceIn(0, text.length)
        val end = range.max.coerceIn(0, text.length)
        if (end > start) builder.addStyle(SpanStyle(fontWeight = SKIM_EMPHASIS_WEIGHT), start, end)
    }
    for (span in block.spans) {
        val start = span.start.coerceIn(0, text.length)
        val end = span.end.coerceIn(0, text.length)
        if (end <= start) continue
        when (span.kind) {
            SpanKind.BOLD -> builder.addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, end)
            SpanKind.ITALIC -> builder.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, end)
            SpanKind.SUPERSCRIPT -> builder.addStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em), start, end)
            SpanKind.SUBSCRIPT -> builder.addStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em), start, end)
            SpanKind.CODE ->
                builder.addStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = palette.codeBackground, fontSize = 0.9.em), start, end)
            SpanKind.LINK ->
                if (isOpenableLink(span.href)) {
                    val styles = TextLinkStyles(SpanStyle(color = palette.link, textDecoration = TextDecoration.Underline))
                    builder.addLink(LinkAnnotation.Url(span.href.orEmpty().trim(), styles, linkListener), start, end)
                }
            // Drawn as inline content, see above.
            SpanKind.CLIP -> Unit
        }
    }
    if (block.kind == BlockKind.CODE) {
        for (token in CodeHighlight.tokens(text)) {
            val style =
                when (token.kind) {
                    CodeTokenKind.KEYWORD -> SpanStyle(color = palette.codeKeyword, fontWeight = FontWeight.Bold)
                    CodeTokenKind.STRING -> SpanStyle(color = palette.codeString)
                    CodeTokenKind.COMMENT -> SpanStyle(color = palette.codeComment, fontStyle = FontStyle.Italic)
                    CodeTokenKind.NUMBER -> SpanStyle(color = palette.codeNumber)
                }
            builder.addStyle(style, token.start, token.end)
        }
    }
    overlay.dimFrom?.let { from ->
        // The dimmed colour is laid around the sentences kept out of it, which stay in the colour of the text.
        var at = from.coerceIn(0, text.length)
        for (range in overlay.kept.sortedBy { it.min }) {
            val keepStart = range.min.coerceIn(at, text.length)
            val keepEnd = range.max.coerceIn(keepStart, text.length)
            if (keepStart > at) builder.addStyle(SpanStyle(color = palette.dimmed), at, keepStart)
            at = keepEnd
        }
        if (at < text.length) builder.addStyle(SpanStyle(color = palette.dimmed), at, text.length)
    }
    for (range in overlay.passages) builder.addBackground(range, palette.answerPassage, text.length)
    overlay.spoken?.let { builder.addBackground(it, palette.spoken, text.length) }
    for (range in overlay.matches) builder.addBackground(range, palette.match, text.length)
    overlay.currentMatch?.let { builder.addBackground(it, palette.currentMatch, text.length) }
    return builder.toAnnotatedString()
}

/** The name under which the inline content of a clip is known to its text. */
internal fun clipId(span: TextSpan): String = "clip" + span.start

private fun AnnotatedString.Builder.addBackground(range: TextRange, color: Color, length: Int) {
    val start = range.min.coerceIn(0, length)
    val end = range.max.coerceIn(0, length)
    if (end > start) addStyle(SpanStyle(background = color), start, end)
}

/** The range of sentence [sentence] of [block] without the spaces around it; the whole text when the sentence is unknown (-1). */
internal fun spokenRange(block: Block, sentence: Int): TextRange {
    val text = block.text
    if (sentence < 0 || sentence >= block.sentenceStarts.size) return trimmed(text, 0, text.length)
    val start = block.sentenceStarts[sentence].coerceIn(0, text.length)
    val end = if (sentence + 1 < block.sentenceStarts.size) block.sentenceStarts[sentence + 1].coerceIn(start, text.length) else text.length
    return trimmed(text, start, end)
}

private fun trimmed(text: String, start: Int, end: Int): TextRange {
    var s = start
    var e = end
    while (s < e && text[s].isWhitespace()) s++
    while (e > s && text[e - 1].isWhitespace()) e--
    return TextRange(s, e)
}

/** Largest power-of-two reduction that keeps the picture at least [targetWidth] wide and within [maxPixels]. */
internal fun sampleSizeFor(width: Int, height: Int, targetWidth: Int, maxPixels: Int = 6_000_000): Int {
    if (width <= 0 || height <= 0) return 1
    var sample = 1
    while (width / (sample * 2) >= targetWidth.coerceAtLeast(1)) sample *= 2
    while ((width / sample).toLong() * (height / sample) > maxPixels) sample *= 2
    return sample
}

/** Reads a picture of the document, reduced to about [targetWidthPx]. Null when the file is missing or cannot be decoded. */
internal fun decodeSampledBitmap(path: String, targetWidthPx: Int): Bitmap? {
    val file = File(path)
    if (!file.isFile) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, targetWidthPx) }
        BitmapFactory.decodeFile(path, options)
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

/**
 * Frees the pixels of a bitmap whose picture has left the screen. The free is delayed by a second: the last frame that drew it may
 * still be on its way to the screen, and a bitmap freed under it would flash or crash.
 */
internal fun releaseBitmapLater(bitmap: Bitmap) {
    Handler(Looper.getMainLooper()).postDelayed({ if (!bitmap.isRecycled) bitmap.recycle() }, 1000)
}
