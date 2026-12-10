package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.ui.zoom.BlockLayoutRegistry
import io.github.benidrissa.lectio.ui.zoom.TextZoom
import io.github.benidrissa.lectio.ui.zoom.rememberBlockTracker
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationView
import io.github.benidrissa.lectio.model.asBlock
import io.github.benidrissa.lectio.model.CELL_BREAK
import io.github.benidrissa.lectio.model.clips
import io.github.benidrissa.lectio.model.isClipFormula
import io.github.benidrissa.lectio.model.isPageFigure
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.model.targetSentence
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.model.sentenceAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A block has to stay on screen this long before it counts as seen (the design says "about half a second"). */
internal const val DWELL_MILLIS = 500L

/** The button of a marked passage keeps this touch area, whatever the width of the gutter that holds it. */
internal val MarkTarget = 48.dp

/**
 * What a block needs to show a translation: the display, a view to look blocks up one by one (never a copy of the document), the
 * language to tag the translated text with, and what to call on a long press or a retry. [Off] shows the original and ignores both.
 */
internal class TranslationEnv(
    val display: TranslationDisplay,
    val view: TranslationView?,
    val locale: LocaleList?,
    val onRetranslate: (block: Int) -> Unit,
    /** [translated]: the finger was on the translation, so the offset is in the translated text. */
    val onLongPress: (block: Int, offset: Int, translated: Boolean) -> Unit,
    /**
     * The person has turned the translation on at least once on this phone ([io.github.benidrissa.lectio.model.AppSettings.HINT_TRANSLATION_USED]).
     * Until then the text has no long press and no translation action for a screen reader: its touches are what they were before
     * translation existed.
     */
    val longPressEnabled: Boolean = true,
) {
    companion object {
        val Off = TranslationEnv(TranslationDisplay.ORIGINAL, null, null, {}, { _, _, _ -> }, longPressEnabled = false)
    }
}

/**
 * How one text relates to the source: the original, or the translation [translation] of the source block [source]. Everything the
 * original carries (sentence numbers, dimming, the marks of the questions, the voice) is carried over by sentences, see
 * `TranslatedText.kt`.
 */
internal class Rendering(
    val translation: TranslatedBlock? = null,
    val source: Block? = null,
    /** The list scrolls to this text when it holds the voice or the match: in `BOTH`, only the original does. */
    val drivesFocus: Boolean = true,
    /** The block is shown in the original while its translation is on its way. */
    val pending: Boolean = false,
) {
    companion object {
        val Original = Rendering()
    }
}

/**
 * What a block needs to draw itself: the display style, the skim and voice state, and what to call on a touch. A new one is made
 * whenever the screen state changes; each block rebuilds its text only when something that concerns it changed.
 */
internal class BlockEnv(
    val style: ReaderStyle,
    val palette: BlockPalette,
    val skim: Boolean,
    val skeleton: Skeleton?,
    val revealed: Set<Int>,
    val marks: Map<Int, List<AnswerMark>>,
    val spoken: Spoken?,
    val audioActive: Boolean,
    val follow: Boolean,
    val followToken: Long,
    val search: SearchState?,
    /** Room kept clear above and below the text for the bars when the list brings a sentence into view. */
    val topMarginPx: Float,
    val bottomMarginPx: Float,
    val linkListener: LinkInteractionListener,
    val imagePath: (String) -> String,
    val isOnScreen: (Int) -> Boolean,
    val onToggleReveal: (Int) -> Unit,
    val onSeek: (block: Int, sentence: Int) -> Unit,
    val onShowMarks: (List<AnswerMark>) -> Unit,
    val onDwell: (Int) -> Unit,
    /**
     * Blocks of the part this session works on, or null for the whole document. It says where the two marks of the part go, and
     * nothing else here: the skim mode is drawn over the whole document, before and after the part as inside it. What the
     * session counts (blocks seen, time, questions, what the voice reads) is bounded by the part elsewhere.
     */
    val part: IntRange? = null,
    val partContinued: Boolean = false,
    val blockCount: Int = 0,
    val onFinishPart: () -> Unit = {},
    val onContinuePart: () -> Unit = {},
    val translation: TranslationEnv = TranslationEnv.Off,
    /** The text size now shown (the committed zoom): list indents, the gutter, tables and pictures follow it. */
    val zoom: Float = 1f,
    /** Where each text block records its layout, so that a change of size can keep the passage being read in place. */
    val registry: BlockLayoutRegistry? = null,
    /** The button over a picture: the viewer opens on that block. A touch on the picture itself is not used. */
    val onOpenImage: (Int) -> Unit = {},
    /** Draws the pieces of the original pages that stand in the text (formulas printed as shapes). Null without the original. */
    val clips: ClipSource? = null,
    /**
     * The sentences an AI chose for the skim mode, by block (indices in the block): where there are some, they are put forward in
     * place of the first sentence. Empty when nothing was asked, or while the person compares with the first sentences.
     */
    val keys: Map<Int, List<Int>> = emptyMap(),
) {
    /** How the skeleton treats [block], leaving pictures, and formulas, code and tables (which have no first sentence), whole. */
    private fun skeletonLevel(block: Block): SkimLevel {
        val level = skeleton?.level(block.index) ?: SkimLevel.FULL
        return when {
            block.kind == BlockKind.IMAGE -> SkimLevel.FULL
            level == SkimLevel.FIRST_SENTENCE && block.kind in WHOLE_BLOCK_KINDS -> SkimLevel.FULL
            else -> level
        }
    }

    /** True for a block that the skim mode manages: a touch on it opens it or dims it again. */
    fun skimManaged(block: Block): Boolean {
        if (!skim || marks.containsKey(block.index)) return false
        return when (skeletonLevel(block)) {
            SkimLevel.FULL -> false
            SkimLevel.DIMMED -> true
            // A paragraph of one sentence has nothing to dim: its touch stays free for the bars and the voice.
            SkimLevel.FIRST_SENTENCE -> block.sentenceStarts.size > 1
        }
    }

    /** How the block shows now: in full when skim mode is off, when it was opened, or when it answers a question. */
    fun levelOf(block: Block): SkimLevel =
        when {
            !skim || marks.containsKey(block.index) || block.index in revealed -> SkimLevel.FULL
            else -> skeletonLevel(block)
        }

    /**
     * The sentences an AI chose in [block], when the skim mode is to draw them in place of the first one: only in a paragraph of
     * which the skeleton keeps the first sentence, and only sentences the block has. A choice that is the first sentence alone
     * changes nothing, and is empty here: the paragraph is then drawn exactly as without the AI.
     */
    private fun chosen(block: Block): List<Int> {
        if (!skim || keys.isEmpty() || !block.isProse) return emptyList()
        val picks = keys[block.index] ?: return emptyList()
        if (skeletonLevel(block) != SkimLevel.FIRST_SENTENCE) return emptyList()
        val valid = picks.filter { it in block.sentenceStarts.indices && !spokenRange(block, it).collapsed }
        return if (valid == FIRST_ONLY) emptyList() else valid
    }

    /** Where the dimmed part of the text starts, or null when nothing is dimmed. */
    fun dimFrom(block: Block): Int? =
        when (levelOf(block)) {
            SkimLevel.FULL -> null
            SkimLevel.DIMMED -> 0
            // With sentences chosen by the AI the whole paragraph is dimmed, and they are kept out of the dimming (see [kept]).
            SkimLevel.FIRST_SENTENCE -> if (chosen(block).isNotEmpty()) 0 else block.sentenceStarts.getOrNull(1)
        }

    /** The sentences that stay in the colour of the text inside the dimmed part of [block]: those the AI chose, while it is dimmed. */
    fun kept(block: Block): List<TextRange> =
        if (levelOf(block) == SkimLevel.FIRST_SENTENCE) chosen(block).map { spokenRange(block, it) } else emptyList()

    /**
     * The sentences the skim mode puts forward in [block]: the first one of every paragraph of the skeleton, or the ones an AI chose
     * in its place. They stay put forward once the paragraph is opened, so that the thread of these sentences remains visible (and
     * the text does not move under the finger).
     */
    fun emphasis(block: Block): List<TextRange> {
        if (!skim || !block.isProse || block.sentenceStarts.isEmpty()) return emptyList()
        if (skeletonLevel(block) != SkimLevel.FIRST_SENTENCE) return emptyList()
        return chosen(block).ifEmpty { FIRST_ONLY }.map { spokenRange(block, it) }.filter { !it.collapsed }
    }

    private companion object {
        val WHOLE_BLOCK_KINDS = setOf(BlockKind.CODE, BlockKind.TABLE, BlockKind.FORMULA)
        val FIRST_ONLY = listOf(0)
    }
}

@Composable
internal fun BlockItem(block: Block, env: BlockEnv, modifier: Modifier = Modifier) {
    val index = block.index
    val onDwell by rememberUpdatedState(env.onDwell)
    val isOnScreen by rememberUpdatedState(env.isOnScreen)
    LaunchedEffect(index) {
        delay(DWELL_MILLIS)
        if (isOnScreen(index)) onDwell(index)
    }
    val marksHere = env.marks[index]
    val hasGutter = env.marks.isNotEmpty()
    // The list reuses the compositions of items that left the screen: a key per block keeps scroll offsets and layouts from leaking.
    key(index) {
        Column(modifier.fillMaxWidth()) {
            if (env.part?.first == index) PartStartMarker()
            Box(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().heightIn(min = if (hasGutter) MarkTarget else 0.dp)) {
                    if (hasGutter) Spacer(Modifier.width(TextZoom.gutterDp(env.zoom).dp))
                    Box(Modifier.weight(1f).padding(start = if (hasGutter) 0.dp else 16.dp, end = 16.dp)) {
                        BlockContent(block, env)
                    }
                }
                if (hasGutter && marksHere != null) {
                    // The button sits over the row, after the text, so that its whole 48 dp touch area is in front of the text and inside
                    // its parent's bounds (a narrow gutter is less wide than the button, which then reaches over the start of the text).
                    val gutter = TextZoom.gutterDp(env.zoom).dp
                    IconButton(
                        onClick = { env.onShowMarks(marksHere) },
                        modifier = Modifier.align(Alignment.TopStart).offset(x = (gutter - MarkTarget) / 2).followsBand().size(MarkTarget).testTag("reader_mark_$index"),
                    ) {
                        Icon(
                            Icons.Filled.QuestionMark,
                            contentDescription = stringResource(R.string.reader_mark_description),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            if (env.part?.last == index) {
                PartEndMarker(
                    continued = env.partContinued,
                    canContinue = index < env.blockCount - 1,
                    onFinish = env.onFinishPart,
                    onContinue = env.onContinuePart,
                )
            }
        }
    }
}

@Composable
private fun BlockContent(block: Block, env: BlockEnv) {
    val tr = env.translation
    val dimFrom = env.dimFrom(block)
    val managed = env.skimManaged(block)
    if (tr.display == TranslationDisplay.ORIGINAL || !block.isTranslatable) {
        KindContent(block, env, Rendering.Original, dimFrom, managed)
        return
    }
    // One lookup per block on screen: the view is never turned into a copy of the document.
    val view = tr.view
    val written = view?.get(block.index)?.takeIf { it.isWritten }
    val failed = view != null && written == null && view.failure(block.index) != null
    val waiting = view.isWaiting(block.index)
    val shown = remember(block, written) { written?.asBlock(block) }
    Column(Modifier.fillMaxWidth()) {
        when (tr.display) {
            TranslationDisplay.TRANSLATION ->
                if (written != null && shown != null) {
                    KindContent(shown, env, Rendering(written, block), dimFrom, managed)
                } else {
                    KindContent(block, env, Rendering(pending = waiting), dimFrom, managed)
                    if (failed) FailedMark(block.index, env)
                }
            else -> {
                KindContent(block, env, Rendering.Original, dimFrom, managed)
                if (written != null && shown != null) {
                    TranslatedUnder { KindContent(shown, env, Rendering(written, block, drivesFocus = false), dimFrom, managed) }
                } else if (failed) {
                    FailedMark(block.index, env)
                }
            }
        }
    }
}

/** The translation of a paragraph under it: a 3 dp rule in the secondary colour and a light tint, so that it reads as an aside. */
@Composable
private fun TranslatedUnder(content: @Composable () -> Unit) {
    Row(
        Modifier
            .padding(top = 2.dp, bottom = 6.dp)
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .testTag("reader_translated_under"),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.secondary))
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) { content() }
    }
}

/** A passage the engine could not translate: it stays in the original, with a clear mark and a way to try again. */
@Composable
private fun FailedMark(block: Int, env: BlockEnv) {
    Row(Modifier.fillMaxWidth().testTag("reader_translation_failed"), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(R.string.reader_tr_block_failed),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { env.translation.onRetranslate(block) }, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_translation_retry")) {
            Text(stringResource(R.string.reader_tr_block_retry))
        }
    }
}

@Composable
private fun KindContent(block: Block, env: BlockEnv, rendering: Rendering, dimFrom: Int?, managed: Boolean) {
    // One mapping from a block's kind to its style, shared with the zoom's style resolver (ReaderStyle.of).
    val style = env.style.of(block)
    when (block.kind) {
        BlockKind.HEADING ->
            RichText(block, style, env, dimFrom, managed, Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() }, rendering = rendering)
        BlockKind.PARAGRAPH -> RichText(block, style, env, dimFrom, managed, Modifier.padding(vertical = 6.dp), rendering = rendering)
        BlockKind.LIST_ITEM -> {
            // The indent and the bullet's cell follow the text size: a fixed 20 dp cell cannot hold the bullet at 400 %.
            val metrics = rememberReaderMetrics()
            val body = metrics.bodyDp(env.zoom)
            val indent = TextZoom.listIndentDp(block.level.coerceIn(0, 6), body, metrics.columnDp(env.zoom))
            Row(Modifier.padding(start = indent.dp, top = 3.dp, bottom = 3.dp)) {
                Text("•", style = style, modifier = Modifier.width(TextZoom.bulletCellDp(body).dp).clearAndSetSemantics { })
                RichText(block, style, env, dimFrom, managed, Modifier.weight(1f), rendering = rendering)
            }
        }
        BlockKind.QUOTE ->
            Row(Modifier.padding(vertical = 6.dp).height(IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)))
                Spacer(Modifier.width(12.dp))
                RichText(block, style, env, dimFrom, managed, Modifier.weight(1f), rendering = rendering)
            }
        BlockKind.CAPTION -> RichText(block, style, env, dimFrom, managed, Modifier.padding(bottom = 10.dp), rendering = rendering)
        BlockKind.FOOTNOTE, BlockKind.REFERENCE -> RichText(block, style, env, dimFrom, managed, Modifier.padding(vertical = 3.dp), rendering = rendering)
        BlockKind.IMAGE -> if (block.isPageFigure) PageFigureBlock(block, env) else ImageBlock(block, env)
        BlockKind.FORMULA ->
            DimmableBox(block, env, managed) {
                if (block.isClipFormula) {
                    ClipFormula(block, env)
                } else {
                    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        RichText(block, style, env, null, false, softWrap = false)
                    }
                }
            }
        BlockKind.CODE ->
            DimmableBox(block, env, managed) {
                Box(
                    Modifier
                        .padding(vertical = 8.dp)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    RichText(block, style, env, null, false, softWrap = false)
                }
            }
        BlockKind.TABLE -> DimmableBox(block, env, managed) { TableBlock(block, env) }
    }
}

/**
 * A formula that the book prints as shapes: the piece of the original page, in the colour of the text and at its scale, centred. One
 * wider than the column is reduced to fit, and scrolls sideways when that would make it too small to read. Its number, when the
 * page gives one, stays at the end of the line.
 */
@Composable
private fun ClipFormula(block: Block, env: BlockEnv) {
    val span = block.clips.firstOrNull() ?: return
    val clip = span.clip ?: return
    val density = LocalDensity.current
    val widthDp = clipRoomDp(block, env, under = false)
    val label = remember(block) { block.text.substring(span.end.coerceAtMost(block.text.length)).trim() }
    val labelRoom = if (label.isEmpty()) 0f else 56f
    val maxSp = with(density) { (widthDp - labelRoom).coerceAtLeast(40f).dp.toSp().value }
    val size = clipSize(clip, env.style.body.fontSize.value, maxSp, minScale = 0.6f)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            ClipBox(clip, size, LocalContentColor.current, env.clips, Modifier.testTag("reader_formula_${block.index}"))
        }
        if (label.isNotEmpty()) {
            Text(label, style = env.style.small, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** The width, in dp, that the text of [block] has for its pieces of page: the column of the screen or of the page of a spread. */
@Composable
internal fun clipRoomDp(block: Block, env: BlockEnv, under: Boolean): Float {
    val metrics = rememberReaderMetrics()
    val page = LocalPageColumn.current
    val column = if (page != Dp.Unspecified) page.value else metrics.columnDp(env.zoom)
    val width = metrics.textWidthDp(block.kind, block.level, env.marks.isNotEmpty(), env.zoom, column) - (if (under) TRANSLATED_UNDER_INSET_DP else 0f)
    return (width * 0.98f).coerceAtLeast(40f)
}

/** What the rule and the padding of a translation shown under its original take from the width of its text. */
private const val TRANSLATED_UNDER_INSET_DP = 17f

/** Formulas, code and tables cannot be cut at a sentence: when the skeleton dims them, they dim whole, and a touch opens them. */
@Composable
private fun DimmableBox(block: Block, env: BlockEnv, managed: Boolean, content: @Composable () -> Unit) {
    val dimmed = env.levelOf(block) == SkimLevel.DIMMED
    val touch = if (managed) Modifier.clickable { env.onToggleReveal(block.index) } else Modifier
    Box(touch.alpha(if (dimmed) 0.45f else 1f)) { content() }
}

/**
 * The text of a block, with its inline formatting, skim dimming, marks, search matches and the spoken sentence. With a translation
 * ([rendering]) the same things are carried over by sentences: the translated text is the block, [Rendering.source] the original.
 */
@Composable
private fun RichText(
    block: Block,
    textStyle: TextStyle,
    env: BlockEnv,
    dimFrom: Int?,
    skimManaged: Boolean,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
    rendering: Rendering = Rendering.Original,
) {
    val index = block.index
    val translated = rendering.translation
    val source = rendering.source ?: block
    val marksHere = env.marks[index]
    val spokenHere = env.spoken?.takeIf { it.block == index }
    // The search works on the original text: while it is open the reader shows the original, so a translation has no matches.
    val matchesHere = if (translated == null) env.search?.byBlock?.get(index) else null
    val currentHere = if (translated == null) env.search?.currentMatch?.takeIf { it.block == index } else null
    // The sentences put forward are sentences of the ORIGINAL; on a translation it is the translated sentences that carry them.
    val emphasis = env.emphasis(source)
    val kept = if (dimFrom != null) env.kept(source) else emptyList()
    val shownKept = remember(block, kept, translated) { kept.mapNotNull { if (translated == null) it else mapSourceRange(source, translated, it) } }
    val shownDim =
        when {
            dimFrom == null || translated == null -> dimFrom
            // A translation in which the chosen sentences cannot be placed is shown whole, not dimmed whole.
            kept.isNotEmpty() && shownKept.isEmpty() -> null
            else -> mapDimFrom(source, translated, dimFrom)
        }
    val overlay =
        remember(block, shownDim, emphasis, kept, marksHere, spokenHere, matchesHere, currentHere) {
            BlockOverlay(
                dimFrom = shownDim,
                kept = shownKept,
                emphasis = emphasis.mapNotNull { if (translated == null) it else mapSourceRange(source, translated, it) },
                passages = marksHere.orEmpty().mapNotNull { if (translated == null) it.range else mapSourceRange(source, translated, it.range) },
                spoken = spokenHere?.let { if (translated == null) spokenRange(block, it.sentence) else spokenRange(block, if (it.sentence < 0) -1 else translated.targetSentence(it.sentence)) },
                matches = matchesHere.orEmpty().map { TextRange(it.start, it.end) },
                currentMatch = currentHere?.let { TextRange(it.start, it.end) },
            )
        }
    val locale = if (translated != null) env.translation.locale else null
    val annotated = remember(block, overlay, env.palette, env.linkListener, locale) { buildBlockText(block, overlay, env.palette, env.linkListener, locale) }
    // The pieces of the original page that stand in this text, at the size of the text and no wider than its column.
    val clips = remember(block) { block.clips }
    val inline: Map<String, InlineTextContent> =
        if (clips.isEmpty()) {
            emptyMap()
        } else {
            val ink = textStyle.color.takeIf { it != Color.Unspecified } ?: LocalContentColor.current
            val roomDp = if (softWrap) clipRoomDp(source, env, under = !rendering.drivesFocus) else Float.MAX_VALUE
            val roomSp = if (softWrap) with(LocalDensity.current) { roomDp.dp.toSp().value } else 0f
            val fontSp = textStyle.fontSize.value
            remember(clips, fontSp, roomSp, ink, env.palette.dimmed, shownDim, overlay.kept, env.clips, index) {
                clips.associate { span ->
                    val clip = checkNotNull(span.clip)
                    val tint = if (shownDim != null && span.start >= shownDim && !overlay.kept.holds(span.start)) env.palette.dimmed else ink
                    clipId(span) to clipInlineContent(span, clip, clipSize(clip, fontSp, roomSp), tint, env.clips, "reader_clip_${index}_${span.start}")
                }
            }
        }
    val layout = remember(index) { mutableStateOf<TextLayoutResult?>(null) }
    // The text size the last layout was made at: after a change of size, the spoken sentence is brought into view only from a layout
    // made at the new size, never from the old one that is still held until the text is measured again.
    val layoutZoom = remember(index) { mutableFloatStateOf(Float.NaN) }
    val zoomNow by rememberUpdatedState(env.zoom)
    val requester = remember { BringIntoViewRequester() }
    // The text that holds the place for the zoom: the original, or the translation when it replaces it. In BOTH the translation under
    // the original has its own, unrecorded tracker.
    val unrecorded = remember { BlockLayoutRegistry() }
    val track = rememberBlockTracker(if (rendering.drivesFocus) env.registry ?: unrecorded else unrecorded, index)

    val focus: TextRange? =
        when {
            !rendering.drivesFocus -> null
            currentHere != null -> TextRange(currentHere.start, currentHere.end)
            spokenHere != null && env.follow -> overlay.spoken
            else -> null
        }
    val searchFocusToken = env.search?.focusToken ?: 0L
    val focusToken = if (currentHere != null) searchFocusToken else env.followToken
    LaunchedEffect(focus, focusToken) {
        if (focus == null) return@LaunchedEffect
        val measured = snapshotFlow { layout.value.takeIf { layoutZoom.floatValue == zoomNow } }.filterNotNull().first()
        requester.bringIntoView(focusRect(measured, focus, env.topMarginPx, env.bottomMarginPx))
    }

    val onToggle by rememberUpdatedState(env.onToggleReveal)
    val onSeek by rememberUpdatedState(env.onSeek)
    val onLongPress by rememberUpdatedState(env.translation.onLongPress)
    val audioActive = env.audioActive
    // A long press asks for the sentence and the word under the finger, in any display, on running text only, and only once the
    // person has turned the translation on: before, a touch of any length is a touch.
    val longPressable = block.isTranslatable && env.translation.longPressEnabled
    val peekLabel = stringResource(R.string.reader_tr_block_action_peek)
    // What a touch means is read when the touch happens: the gesture handler lives longer than the state it was started with (the
    // dimming changes when a paragraph is opened, and when the sentences chosen by the AI arrive).
    val onTap by rememberUpdatedState<(Int) -> Boolean> { offset ->
        // A sentence kept out of the dimming is not "the dimmed part": while the voice reads, a touch on it moves the voice.
        when (tapAction(skimManaged, shownDim.takeUnless { overlay.kept.holds(offset) }, offset, audioActive)) {
            TapAction.TOGGLE_REVEAL -> {
                onToggle(index)
                true
            }
            TapAction.SEEK_VOICE -> {
                onSeek(index, if (translated == null) block.sentenceAt(offset).coerceAtLeast(0) else sourceSentenceAt(block, translated, offset))
                true
            }
            TapAction.NONE -> false
        }
    }
    val tagged = if (translated != null) textStyle.copy(localeList = env.translation.locale ?: textStyle.localeList) else textStyle
    Text(
        text = annotated,
        style = tagged,
        softWrap = softWrap,
        inlineContent = inline,
        onTextLayout = {
            layoutZoom.floatValue = env.zoom
            layout.value = it
            track.onTextLayout(it)
        },
        modifier =
            modifier
                .bringIntoViewRequester(requester)
                .reportsLines(layout)
                .then(if (rendering.pending) Modifier.alpha(0.72f) else Modifier)
                .then(
                    if (longPressable) {
                        Modifier.semantics { customActions = listOf(CustomAccessibilityAction(peekLabel) { onLongPress(index, 0, translated != null); true }) }
                    } else {
                        Modifier
                    },
                )
                .textGestures(
                    tapEnabled = skimManaged || audioActive,
                    longPressEnabled = longPressable,
                    layout = layout,
                    onLongPress = { offset -> onLongPress(index, offset, translated != null) },
                ) { offset -> onTap(offset) }
                // Last, after the padding and the weight above: the tracker reports the text's own corner.
                .then(track.modifier),
    )
}

/** True when [offset] falls inside one of the ranges. */
private fun List<TextRange>.holds(offset: Int): Boolean = any { offset >= it.min && offset < it.max }

/**
 * Touches on text. A short touch gives [onTap] the character offset; it says whether it used the touch: if it did not, the touch is
 * left unconsumed and reaches the screen (turning a page, showing the bars). A press that lasts calls [onLongPress] and takes the
 * whole gesture, so that the bars do not toggle, nothing is revealed, the voice does not move and the page does not turn. A touch that
 * moves is a scroll and is not touched. A link inside the text takes its own touch before this sees it.
 */
private fun Modifier.textGestures(
    tapEnabled: Boolean,
    longPressEnabled: Boolean,
    layout: MutableState<TextLayoutResult?>,
    onLongPress: (Int) -> Unit,
    onTap: (Int) -> Boolean,
): Modifier {
    if (!tapEnabled && !longPressEnabled) return this
    return pointerInput(layout, tapEnabled, longPressEnabled) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (longPressEnabled) {
                // Within the long-press time: the finger lifts (a tap), moves away or is taken by the list (a scroll), or stays.
                var up: PointerInputChange? = null
                var gone = false
                val slop = viewConfiguration.touchSlop
                val settled =
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val changes = awaitPointerEvent().changes
                            val change = changes.firstOrNull { it.id == down.id }
                            when {
                                // A second finger is a pinch in the making, not a long press.
                                changes.count { it.pressed } > 1 -> gone = true
                                change == null || change.isConsumed || (change.position - down.position).getDistance() > slop -> gone = true
                                !change.pressed -> up = change
                                else -> continue
                            }
                            break
                        }
                    }
                if (settled == null) {
                    val offset = layout.value?.getOffsetForPosition(down.position)
                    if (offset != null) onLongPress(offset)
                    // The rest of the gesture is ours, up to the finger lifting: the screen sees no touch.
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    return@awaitEachGesture
                }
                val lifted = up
                if (gone || !tapEnabled || lifted == null) return@awaitEachGesture
                val measured = layout.value ?: return@awaitEachGesture
                if (onTap(measured.getOffsetForPosition(lifted.position))) lifted.consume()
                return@awaitEachGesture
            }
            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
            val measured = layout.value ?: return@awaitEachGesture
            if (onTap(measured.getOffsetForPosition(up.position))) up.consume()
        }
    }
}

/** The part of a text that must be on screen to see [range], with room kept for the bars. */
internal fun focusRect(layout: TextLayoutResult, range: TextRange, topMargin: Float, bottomMargin: Float): Rect {
    val length = layout.layoutInput.text.length
    val start = range.min.coerceIn(0, length)
    val end = range.max.coerceIn(start, length)
    val top = layout.getLineTop(layout.getLineForOffset(start))
    val bottom = layout.getLineBottom(layout.getLineForOffset(maxOf(start, end - 1)))
    return Rect(0f, top - topMargin, layout.size.width.toFloat(), bottom + bottomMargin)
}

private sealed interface ImageLoad {
    data object Loading : ImageLoad

    data object Missing : ImageLoad

    data class Loaded(val bitmap: Bitmap) : ImageLoad
}

@Composable
private fun ImageBlock(block: Block, env: BlockEnv) {
    val relative = block.image
    val path = remember(relative) { relative?.let(env.imagePath) }
    val widthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
    // Keyed by the picture, so that a list slot reused for another picture never shows the previous one while the new one loads.
    val loadState = remember(path, widthPx) { mutableStateOf<ImageLoad>(ImageLoad.Loading) }
    LaunchedEffect(loadState) {
        loadState.value =
            if (path == null) {
                ImageLoad.Missing
            } else {
                withContext(Dispatchers.IO) {
                    decodeSampledBitmap(path, widthPx)?.let { ImageLoad.Loaded(it) } ?: ImageLoad.Missing
                }
            }
    }
    DisposableEffect(loadState) {
        onDispose { (loadState.value as? ImageLoad.Loaded)?.let { releaseBitmapLater(it.bitmap) } }
    }
    val load = loadState.value
    val description = block.text.ifBlank { stringResource(R.string.reader_image_default) }
    when (val current = load) {
        is ImageLoad.Loaded -> PictureWithViewerButton(current.bitmap, description, block.index, env)
        else -> MissingPicture(description, missing = current == ImageLoad.Missing)
    }
}

/** The quiet box that stands for a picture that is loading, or, with [missing], for one that cannot be shown. */
@Composable
internal fun MissingPicture(description: String, missing: Boolean) {
    Box(
        Modifier
            .padding(vertical = 8.dp)
            .fillMaxWidth()
            .height(112.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (missing) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Filled.BrokenImage, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.reader_image_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A picture as it has always been drawn: the width of the column, never higher than 560 dp or than the page of a spread (the padding
 * counts in that height), the picture centred in what is left. A touch on it is not used here, so it reaches the reader: it turns the
 * page or shows the bars. The viewer opens from a small button over the corner of the picture itself, when the picture is big enough
 * to carry it ([PICTURE_BUTTON_MIN_DP]).
 */
@Composable
private fun PictureWithViewerButton(bitmap: Bitmap, description: String, index: Int, env: BlockEnv) {
    val density = LocalDensity.current
    var drawn by remember { mutableStateOf(IntSize.Zero) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    // Where the picture really is inside the box that holds it (Fit leaves a band on the sides or above and below), in dp.
    val shown = pictureRect(drawn.width.toFloat(), drawn.height.toFloat(), bitmap.width.toFloat(), bitmap.height.toFloat())
    Box(Modifier.fillMaxWidth().heightIn(max = minOf(PICTURE_MAX_HEIGHT_DP.dp, LocalBlockMaxHeight.current)).padding(vertical = 8.dp)) {
        Image(
            bitmap = image,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().onSizeChanged { drawn = it }.testTag("reader_image_$index"),
        )
        if (shown != null) {
            val widthDp = with(density) { shown.width.toDp() }
            val heightDp = with(density) { shown.height.toDp() }
            if (minOf(widthDp, heightDp) >= PICTURE_BUTTON_MIN_DP.dp) {
                OpenInViewerButton(
                    index,
                    env,
                    Modifier
                        .align(Alignment.TopStart)
                        .offset(x = with(density) { shown.right.toDp() } - MarkTarget - 4.dp, y = with(density) { shown.top.toDp() } + 4.dp),
                )
            }
        }
    }
}

/** The small round button over the corner of a picture that opens it in the viewer; [modifier] puts it where the corner is. */
@Composable
internal fun OpenInViewerButton(index: Int, env: BlockEnv, modifier: Modifier) {
    val openLabel = stringResource(R.string.reader_image_open)
    IconButton(
        onClick = { env.onOpenImage(index) },
        modifier = modifier.size(MarkTarget).testTag("reader_image_open_$index"),
    ) {
        Box(
            Modifier.size(32.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.75f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.OpenInFull,
                contentDescription = openLabel,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** The tallest a picture of the flow may be, as it always was. */
internal const val PICTURE_MAX_HEIGHT_DP = 560

/** A picture whose shorter side is under this many dp gets no button: the button (48 dp) would hide a good part of it, and the viewer has nothing to show. */
internal const val PICTURE_BUTTON_MIN_DP = 120

/**
 * The rectangle a bitmap of [bitmapWidth] x [bitmapHeight] takes when it is fitted and centred in a box of [boxWidth] x [boxHeight]
 * (the box's top left is the origin), or null while the box is not measured.
 */
internal fun pictureRect(boxWidth: Float, boxHeight: Float, bitmapWidth: Float, bitmapHeight: Float): Rect? {
    if (boxWidth <= 0f || boxHeight <= 0f || bitmapWidth <= 0f || bitmapHeight <= 0f) return null
    val scale = minOf(boxWidth / bitmapWidth, boxHeight / bitmapHeight)
    val width = bitmapWidth * scale
    val height = bitmapHeight * scale
    val left = (boxWidth - width) / 2f
    val top = (boxHeight - height) / 2f
    return Rect(left, top, left + width, top + height)
}

@Composable
private fun TableBlock(block: Block, env: BlockEnv) {
    val rows = remember(block.text) { parseTable(block.text) }
    if (rows.isEmpty()) return
    val columns = rows.first().size
    val textStyle = env.style.table
    val density = LocalDensity.current
    val widths =
        remember(rows, textStyle.fontSize, density, env.zoom) {
            List(columns) { column ->
                // The longest line of a cell, not the whole text of a cell that is printed on several lines.
                val longest = rows.maxOf { row -> row[column].text.split(CELL_BREAK).maxOf { it.length } }.coerceIn(3, 30)
                // The cell's width follows its text, which grows with the zoom; only its upper bound grows above 100 %. A floor that grew
                // too would make a column of two digits wider than the screen at 400 %.
                with(density) { (longest * 0.56f * textStyle.fontSize.value).sp.toDp() + 20.dp }
                    .coerceIn(TextZoom.tableCellMinDp(1f).dp, TextZoom.tableCellMaxDp(env.zoom).dp)
            }
        }
    val outline = MaterialTheme.colorScheme.outlineVariant
    val headerRows = headerRowsOf(block.level, rows.size)
    Column(Modifier.padding(vertical = 8.dp)) {
        Column(
            Modifier
                .horizontalScroll(rememberScrollState())
                .border(1.dp, outline),
        ) {
            rows.forEachIndexed { rowIndex, row ->
                val header = rowIndex < headerRows
                Row(
                    Modifier
                        .height(IntrinsicSize.Min)
                        .semantics(mergeDescendants = true) { },
                ) {
                    row.forEachIndexed { column, cell ->
                        Box(
                            Modifier
                                .width(widths[column])
                                .fillMaxHeight()
                                .then(if (header) Modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)) else Modifier)
                                .border(0.5.dp, outline)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            val ranges = cellRanges(cell, env.search, block.index)
                            BasicText(
                                // One character for one, so that the ranges of the search still fall on the right letters.
                                text = highlightedCell(cell.text.replace(CELL_BREAK, '\n'), ranges.first, ranges.second, env.palette),
                                style = textStyle.copy(color = MaterialTheme.colorScheme.onSurface, fontWeight = if (header) FontWeight.Bold else null),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
        // Without the original PDF at hand the viewer would have nothing to draw, so the way to it is not offered.
        if (block.clip != null && env.clips != null) SeeOriginalButton(block.index, env)
    }
}

/**
 * Under a table rebuilt from a page of a PDF (which can be wrong): opens the piece of the page it came from, in the viewer that
 * the figures use.
 */
@Composable
private fun SeeOriginalButton(index: Int, env: BlockEnv) {
    val description = stringResource(R.string.reader_table_original_description)
    TextButton(
        onClick = { env.onOpenImage(index) },
        modifier =
            Modifier
                .heightIn(min = MarkTarget)
                .semantics { contentDescription = description }
                .testTag("reader_table_original_$index"),
    ) {
        Icon(Icons.Filled.OpenInFull, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.reader_table_original), style = MaterialTheme.typography.labelMedium)
    }
}

/** The search matches that fall in [cell], as ranges of the cell's own text, and which of them (if any) is the current one. */
private fun cellRanges(cell: TableCell, search: SearchState?, block: Int): Pair<List<TextRange>, TextRange?> {
    if (search == null || cell.start < 0 || cell.text.isEmpty()) return emptyList<TextRange>() to null
    val cellEnd = cell.start + cell.text.length
    val ranges = ArrayList<TextRange>()
    var current: TextRange? = null
    val currentMatch = search.currentMatch?.takeIf { it.block == block }
    for (match in search.byBlock[block].orEmpty()) {
        if (match.end <= cell.start || match.start >= cellEnd) continue
        val range = TextRange((match.start - cell.start).coerceAtLeast(0), (match.end - cell.start).coerceAtMost(cell.text.length))
        ranges.add(range)
        if (currentMatch == match) current = range
    }
    return ranges to current
}

private fun highlightedCell(text: String, matches: List<TextRange>, current: TextRange?, palette: BlockPalette) =
    buildBlockText(
        Block(index = -1, kind = BlockKind.PARAGRAPH, text = text),
        BlockOverlay(matches = matches, currentMatch = current),
        palette,
        null,
    )
