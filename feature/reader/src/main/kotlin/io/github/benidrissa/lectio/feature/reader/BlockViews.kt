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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.model.sentenceAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** A block has to stay on screen this long before it counts as seen (the design says "about half a second"). */
internal const val DWELL_MILLIS = 500L

/** Width of the left margin that holds the marks of the questions, when the document has any. */
private val MarkGutter = 48.dp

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

    /** Where the dimmed part of the text starts, or null when nothing is dimmed. */
    fun dimFrom(block: Block): Int? =
        when (levelOf(block)) {
            SkimLevel.FULL -> null
            SkimLevel.DIMMED -> 0
            SkimLevel.FIRST_SENTENCE -> block.sentenceStarts.getOrNull(1)
        }

    /**
     * The sentence the skim mode puts forward in [block]: the first one of every paragraph of the skeleton. It stays put forward once
     * the paragraph is opened, so that the thread of first sentences remains visible (and the text does not move under the finger).
     */
    fun emphasis(block: Block): TextRange? {
        if (!skim || !block.isProse || block.sentenceStarts.isEmpty()) return null
        if (skeletonLevel(block) != SkimLevel.FIRST_SENTENCE) return null
        return spokenRange(block, 0).takeIf { !it.collapsed }
    }

    private companion object {
        val WHOLE_BLOCK_KINDS = setOf(BlockKind.CODE, BlockKind.TABLE, BlockKind.FORMULA)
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
            Row(Modifier.fillMaxWidth()) {
                if (hasGutter) {
                    Box(Modifier.followsBand().width(MarkGutter).heightIn(min = 48.dp), contentAlignment = Alignment.TopCenter) {
                        if (marksHere != null) {
                            IconButton(onClick = { env.onShowMarks(marksHere) }, modifier = Modifier.touchTarget().testTag("reader_mark_$index")) {
                                Icon(
                                    Icons.Filled.QuestionMark,
                                    contentDescription = stringResource(R.string.reader_mark_description),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f).padding(start = if (hasGutter) 0.dp else 16.dp, end = 16.dp)) {
                    BlockContent(block, env)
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
    val style = env.style
    val dimFrom = env.dimFrom(block)
    val managed = env.skimManaged(block)
    when (block.kind) {
        BlockKind.HEADING ->
            RichText(
                block, style.heading(block.level), env, dimFrom, managed,
                Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() },
            )
        BlockKind.PARAGRAPH -> RichText(block, style.body, env, dimFrom, managed, Modifier.padding(vertical = 6.dp))
        BlockKind.LIST_ITEM ->
            Row(Modifier.padding(start = (20 * block.level.coerceIn(0, 6)).dp, top = 3.dp, bottom = 3.dp)) {
                Text("•", style = style.body, modifier = Modifier.width(20.dp).clearAndSetSemantics { })
                RichText(block, style.body, env, dimFrom, managed, Modifier.weight(1f))
            }
        BlockKind.QUOTE ->
            Row(Modifier.padding(vertical = 6.dp).height(IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)))
                Spacer(Modifier.width(12.dp))
                RichText(block, style.quote, env, dimFrom, managed, Modifier.weight(1f))
            }
        BlockKind.CAPTION -> RichText(block, style.caption, env, dimFrom, managed, Modifier.padding(bottom = 10.dp))
        BlockKind.FOOTNOTE, BlockKind.REFERENCE -> RichText(block, style.small, env, dimFrom, managed, Modifier.padding(vertical = 3.dp))
        BlockKind.IMAGE -> ImageBlock(block, env)
        BlockKind.FORMULA ->
            DimmableBox(block, env, managed) {
                Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    RichText(block, style.formula, env, null, false, softWrap = false)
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
                    RichText(block, style.code, env, null, false, softWrap = false)
                }
            }
        BlockKind.TABLE -> DimmableBox(block, env, managed) { TableBlock(block, env) }
    }
}

/** Formulas, code and tables cannot be cut at a sentence: when the skeleton dims them, they dim whole, and a touch opens them. */
@Composable
private fun DimmableBox(block: Block, env: BlockEnv, managed: Boolean, content: @Composable () -> Unit) {
    val dimmed = env.levelOf(block) == SkimLevel.DIMMED
    val touch = if (managed) Modifier.clickable { env.onToggleReveal(block.index) } else Modifier
    Box(touch.alpha(if (dimmed) 0.45f else 1f)) { content() }
}

/** The text of a block, with its inline formatting, skim dimming, marks, search matches and the spoken sentence. */
@Composable
private fun RichText(
    block: Block,
    textStyle: TextStyle,
    env: BlockEnv,
    dimFrom: Int?,
    skimManaged: Boolean,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
) {
    val index = block.index
    val marksHere = env.marks[index]
    val spokenHere = env.spoken?.takeIf { it.block == index }
    val matchesHere = env.search?.byBlock?.get(index)
    val currentHere = env.search?.currentMatch?.takeIf { it.block == index }
    val emphasis = env.emphasis(block)
    val overlay =
        remember(block, dimFrom, emphasis, marksHere, spokenHere, matchesHere, currentHere) {
            BlockOverlay(
                dimFrom = dimFrom,
                emphasis = emphasis,
                passages = marksHere.orEmpty().map { it.range },
                spoken = spokenHere?.let { spokenRange(block, it.sentence) },
                matches = matchesHere.orEmpty().map { TextRange(it.start, it.end) },
                currentMatch = currentHere?.let { TextRange(it.start, it.end) },
            )
        }
    val annotated = remember(block, overlay, env.palette, env.linkListener) { buildBlockText(block, overlay, env.palette, env.linkListener) }
    val layout = remember(index) { mutableStateOf<TextLayoutResult?>(null) }
    val requester = remember { BringIntoViewRequester() }

    val focus: TextRange? =
        when {
            currentHere != null -> TextRange(currentHere.start, currentHere.end)
            spokenHere != null && env.follow -> overlay.spoken
            else -> null
        }
    val searchFocusToken = env.search?.focusToken ?: 0L
    val focusToken = if (currentHere != null) searchFocusToken else env.followToken
    LaunchedEffect(focus, focusToken) {
        if (focus == null) return@LaunchedEffect
        val measured = snapshotFlow { layout.value }.filterNotNull().first()
        requester.bringIntoView(focusRect(measured, focus, env.topMarginPx, env.bottomMarginPx))
    }

    val onToggle by rememberUpdatedState(env.onToggleReveal)
    val onSeek by rememberUpdatedState(env.onSeek)
    val audioActive = env.audioActive
    Text(
        text = annotated,
        style = textStyle,
        softWrap = softWrap,
        onTextLayout = { layout.value = it },
        modifier =
            modifier
                .bringIntoViewRequester(requester)
                .reportsLines(layout)
                .textTap(enabled = skimManaged || audioActive, layout = layout) { offset ->
                    when (tapAction(skimManaged, dimFrom, offset, audioActive)) {
                        TapAction.TOGGLE_REVEAL -> {
                            onToggle(index)
                            true
                        }
                        TapAction.SEEK_VOICE -> {
                            onSeek(index, block.sentenceAt(offset).coerceAtLeast(0))
                            true
                        }
                        TapAction.NONE -> false
                    }
                },
    )
}

/**
 * A touch on text. [onTap] gets the character offset and says whether it used the touch: if it did not, the touch is left unconsumed
 * and reaches the screen (turning a page, showing the bars). A link inside the text takes its own touch before this sees it.
 */
private fun Modifier.textTap(enabled: Boolean, layout: MutableState<TextLayoutResult?>, onTap: (Int) -> Boolean): Modifier {
    if (!enabled) return this
    return pointerInput(layout) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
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
                withContext(Dispatchers.IO) { decodeSampledBitmap(path, widthPx)?.let { ImageLoad.Loaded(it) } ?: ImageLoad.Missing }
            }
    }
    DisposableEffect(loadState) {
        onDispose { (loadState.value as? ImageLoad.Loaded)?.let { releaseBitmapLater(it.bitmap) } }
    }
    val load = loadState.value
    val description = block.text.ifBlank { stringResource(R.string.reader_image_default) }
    when (val current = load) {
        is ImageLoad.Loaded ->
            Image(
                bitmap = remember(current.bitmap) { current.bitmap.asImageBitmap() },
                contentDescription = description,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = minOf(560.dp, LocalBlockMaxHeight.current)).padding(vertical = 8.dp),
            )
        else ->
            Box(
                Modifier
                    .padding(vertical = 8.dp)
                    .fillMaxWidth()
                    .height(112.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                if (current == ImageLoad.Missing) {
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
}

@Composable
private fun TableBlock(block: Block, env: BlockEnv) {
    val rows = remember(block.text) { parseTable(block.text) }
    if (rows.isEmpty()) return
    val columns = rows.first().size
    val textStyle = env.style.table
    val density = LocalDensity.current
    val widths =
        remember(rows, textStyle.fontSize, density) {
            List(columns) { column ->
                val longest = rows.maxOf { it[column].text.length }.coerceIn(3, 30)
                with(density) { (longest * 0.56f * textStyle.fontSize.value).sp.toDp() + 20.dp }.coerceIn(64.dp, 260.dp)
            }
        }
    val outline = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier
            .padding(vertical = 8.dp)
            .horizontalScroll(rememberScrollState())
            .border(1.dp, outline),
    ) {
        rows.forEachIndexed { rowIndex, row ->
            val header = rowIndex == 0 && rows.size > 1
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
                            text = highlightedCell(cell.text, ranges.first, ranges.second, env.palette),
                            style = textStyle.copy(color = MaterialTheme.colorScheme.onSurface, fontWeight = if (header) FontWeight.Bold else null),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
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
