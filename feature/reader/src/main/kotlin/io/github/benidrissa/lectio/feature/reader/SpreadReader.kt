package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/*
 * The reader as two pages: what ties [SpreadView] to the screen. It does for the pages what the screen does for the list: it tells
 * the view model what is shown, follows the table of contents, the search and the voice, counts the blocks seen and turns pages.
 */

/**
 * Where the reader is, finer than the block that the view model saves: the block and about which line. It survives a rotation and
 * is handed from the list to the pages and back, so that changing layout in the middle of a long paragraph stays on the passage.
 */
@Stable
internal class ReadingPlace(var anchor: SpreadAnchor, var fromPages: Boolean)

private val ReadingPlaceSaver: Saver<ReadingPlace, Any> =
    listSaver(
        save = { listOf(it.anchor.block, it.anchor.offset, if (it.fromPages) 1 else 0) },
        restore = { ReadingPlace(SpreadAnchor(it[0], it[1]), it[2] == 1) },
    )

@Composable
internal fun rememberReadingPlace(initialBlock: Int): ReadingPlace =
    rememberSaveable(saver = ReadingPlaceSaver) { ReadingPlace(SpreadAnchor(initialBlock), fromPages = false) }

/** True for blocks made of lines of text, where a place inside the block can be told by a character offset. */
private fun Block.hasLines(): Boolean = kind != BlockKind.IMAGE && kind != BlockKind.TABLE

/**
 * In the scrolling list: keeps [place] at the block and the passage at the top of the screen, and, when the list has just taken
 * over from the pages, brings back the passage the pages started with. The list knows where a block is, not where its lines are:
 * the passage is told from how far the block has scrolled, which is close enough to land within a line or two.
 */
@Composable
internal fun ListPlaceEffects(listState: LazyListState, blocks: List<Block>, place: ReadingPlace, slackPx: Int) {
    val slack by rememberUpdatedState(slackPx)
    LaunchedEffect(listState, place) {
        // Where the list stood once it had taken over from the pages. Until the person scrolls away from there, the place stays
        // the exact one the pages left: guessing it again from the scroll offset would lose a line at each change of layout.
        var settled: Pair<Int, Int>? = null
        if (place.fromPages) {
            val anchor = place.anchor
            val block = blocks.getOrNull(anchor.block)
            if (block != null) {
                // A list restored from before the pages were shown (a rotation back) may stand elsewhere: the pages' place wins.
                if (listState.firstVisibleItemIndex != anchor.block) listState.scrollToItem(anchor.block)
                if (anchor.offset > 0 && block.hasLines()) {
                    val size =
                        withTimeoutOrNull(PLACE_WAIT_MILLIS) {
                            snapshotFlow { listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchor.block }?.size }.filterNotNull().first()
                        }
                    if (size != null) listState.scrollToItem(anchor.block, estimateScrollOffset(anchor.offset, size, block.text.length, slack))
                }
                settled = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            }
            place.fromPages = false
        }
        snapshotFlow {
            val first = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
            Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, first?.size ?: 0)
        }.collect { (index, scrolled, size) ->
            if (settled == index to scrolled) return@collect
            settled = null
            val block = blocks.getOrNull(index)
            val offset = if (block != null && block.hasLines()) estimateCharOffset(scrolled, size, block.text.length, slack) else 0
            place.anchor = SpreadAnchor(index, offset)
        }
    }
}

private const val PLACE_WAIT_MILLIS = 2_000L

/** Breathing room between the pages and what lies above and below them. */
private val PagePadding = 8.dp

/** A page is never given less than this many lines, even when the keyboard and the bars leave less room. */
private const val MIN_PAGE_LINES_SHOWN = 3

/**
 * The text as two pages side by side.
 *
 * The pages take the height between what never hides (status bar and coverage strip above, audio bar and progress line below), and
 * the sliding bars come over them when the person calls them, as in a book reader. But a spread that lands while the bars are
 * shown (the document opens, the table of contents jumps, a search) is laid out clear of them, so that its first and last lines
 * are not hidden; it gets the whole height back at the next page turn, which hides the bars.
 *
 * @param barsVisible the sliding bars are shown; [barsTop] and [barsBottom] are the pixels the whole top and bottom bars take.
 * @param bareTop pixels taken above the pages when the bars are hidden, and [bareBottom] below them.
 * @param hasEnd the document ends with the « J'ai terminé » card.
 */
@Composable
internal fun SpreadReader(
    spread: SpreadState,
    viewModel: ReaderViewModel,
    state: ReaderState,
    content: DocumentContent,
    language: String,
    env: BlockEnv,
    place: ReadingPlace,
    barsVisible: Boolean,
    barsTop: Int,
    barsBottom: Int,
    bareTop: Int,
    bareBottom: Int,
    hasEnd: Boolean,
    onFinishDocument: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val blocks = content.blocks
    val lastIndex = blocks.lastIndex
    val density = LocalDensity.current
    val rightToLeft = remember(language) { isRightToLeftLanguage(language) }
    val searching = state.search != null
    val barsShown by rememberUpdatedState(barsVisible)
    // Whether this spread is laid out clear of the sliding bars: decided when it lands, not when the bars come and go over it.
    var clearOfBars by remember(spread) { mutableStateOf(barsVisible) }

    // The pages tell the view model what is on screen, as the list does: it saves the position and starts the voice from there.
    LaunchedEffect(spread, lastIndex) {
        var start: SpreadAnchor? = null
        snapshotFlow { spread.result }.filterNotNull().collect { shown ->
            viewModel.onViewport(shown.firstBlock.coerceIn(0, lastIndex), shown.lastBlock.coerceIn(0, lastIndex))
            place.anchor = shown.start
            place.fromPages = true
            if (start != null && start != shown.start) clearOfBars = barsShown
            start = shown.start
        }
    }
    // The search holds the bars; once it closes, the spread stays clear of them if they are still shown.
    LaunchedEffect(searching) {
        if (!searching) clearOfBars = barsShown
    }

    // A jump asked for by the table of contents (to the top of a page) or by the search (only if the match is not on screen yet).
    val request = state.scrollRequest
    LaunchedEffect(request?.token) {
        if (request == null) return@LaunchedEffect
        val index = request.block.coerceIn(0, lastIndex)
        val match = state.search?.currentMatch?.takeIf { it.block == index }
        when {
            request.exact -> {
                clearOfBars = barsShown
                spread.jumpTo(SpreadAnchor(index))
            }
            match != null -> spread.ensureVisible(index, TextRange(match.start, match.end))
            else -> spread.ensureVisible(index, TextRange.Zero)
        }
        viewModel.consumeScrollRequest(request.token)
    }

    // The pages follow the voice: they turn when the sentence being read is not entirely on them. The sentence is looked for in
    // the text that is drawn: the translation, when it stands in place of the text (and again when it arrives for that block).
    val spoken = state.spoken
    val translation = env.translation
    val spokenTranslation = spoken?.let { translation.view?.get(it.block) }
    LaunchedEffect(spoken, state.followVoice, state.followToken, translation.display, spokenTranslation) {
        if (!state.followVoice || spoken == null) return@LaunchedEffect
        val index = spoken.block.coerceIn(0, lastIndex)
        spread.ensureVisible(index, shownSpokenRange(blocks[index], spoken.sentence, translation.display, translation.view))
    }

    // The bars lie over the top and the bottom of the pages: when the voice starts they give the text back, so that the sentence
    // being read can be seen. The audio bar stays.
    LaunchedEffect(state.audioActive) {
        if (state.audioActive) viewModel.setBarsVisible(false)
    }

    // Blocks seen. The list lets each block count itself after a while on screen; here blocks are also composed just to be
    // measured, so the spread counts for them: every block still on it after the delay.
    val shown = spread.result
    val onDwell by rememberUpdatedState(env.onDwell)
    LaunchedEffect(spread, shown?.firstBlock, shown?.lastBlock) {
        if (shown == null) return@LaunchedEffect
        delay(DWELL_MILLIS)
        for (block in shown.firstBlock..minOf(shown.lastBlock, lastIndex)) if (spread.isOnScreen(block)) onDwell(block)
    }

    // A page turned by hand: the pages stop following the voice, and the bars leave the text alone.
    val turn: (Int) -> Boolean =
        remember(spread, viewModel) {
            { direction ->
                val moved = if (direction > 0) spread.next() else spread.previous()
                if (moved) {
                    viewModel.onUserScrolled()
                    viewModel.setBarsVisible(false)
                    clearOfBars = false
                }
                moved
            }
        }

    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val insetLeft = bars.getLeft(density, LayoutDirection.Ltr)
    val insetRight = bars.getRight(density, LayoutDirection.Ltr)
    val textPx = with(density) { env.style.body.fontSize.toPx() }
    val linePx = with(density) { env.style.body.lineHeight.toPx() }
    val swipePx = with(density) { SWIPE_THRESHOLD_DP.dp.toPx() }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .pointerInput(rightToLeft, turn, viewModel, swipePx) {
                spreadGestures(
                    onTap = { position ->
                        when (spreadTap(position.x, size.width.toFloat(), rightToLeft)) {
                            SpreadTap.NEXT -> turn(1)
                            SpreadTap.PREVIOUS -> turn(-1)
                            SpreadTap.BARS -> viewModel.toggleBars()
                        }
                    },
                    onSwipe = { travel ->
                        val direction = spreadSwipe(travel.x, travel.y, swipePx, rightToLeft)
                        if (direction != 0) turn(direction)
                    },
                )
            },
    ) {
        val width = constraints.maxWidth
        val geometry =
            remember(width, insetLeft, insetRight, textPx, rightToLeft, density) {
                with(density) {
                    spreadGeometry(
                        width = width,
                        insetLeft = insetLeft,
                        insetRight = insetRight,
                        outerPadding = SPREAD_OUTER_PADDING_DP.dp.roundToPx(),
                        gutter = SPREAD_GUTTER_DP.dp.roundToPx(),
                        maxPageWidth = (MAX_PAGE_LINE_EMS * textPx).roundToInt() + 2 * BLOCK_TEXT_PADDING_DP.dp.roundToPx(),
                        rightToLeft = rightToLeft,
                    )
                }
            }
        val padding = with(density) { PagePadding.roundToPx() }
        val clear = clearOfBars || searching
        val top = (if (clear) barsTop else bareTop) + padding
        val bottom = (if (clear) barsBottom else bareBottom) + padding
        val minPageHeight = (MIN_PAGE_LINES_SHOWN * linePx).roundToInt()
        val pagePixels = (constraints.maxHeight - top - bottom).coerceAtLeast(minPageHeight)
        val pageHeight = with(density) { pagePixels.toDp() }
        // The pages have changed height (the audio bar came up, the keyboard): while they follow the voice, the sentence being
        // read must not be left off them. A search match is not chased this way: the person may have read on since, and would be
        // pulled back to it.
        val latest by rememberUpdatedState(state)
        val latestTranslation by rememberUpdatedState(translation)
        LaunchedEffect(spread, pagePixels) {
            val now = latest
            val voice = now.spoken
            if (voice != null && now.followVoice) {
                val index = voice.block.coerceIn(0, lastIndex)
                spread.ensureVisible(index, shownSpokenRange(blocks[index], voice.sentence, latestTranslation.display, latestTranslation.view))
            }
        }
        // Whatever changes where lines break: the width of a page, the text style, the margin that holds the marks of the questions.
        val hasMarks = env.marks.isNotEmpty()
        val layoutKey = remember(geometry.pageWidth, env.style, hasMarks) { Any() }
        CompositionLocalProvider(LocalBlockMaxHeight provides pageHeight, LocalPageColumn provides with(density) { geometry.pageWidth.toDp() }) {
            SpreadView(
                state = spread,
                blockCount = blocks.size,
                hasEnd = hasEnd,
                geometry = geometry,
                frameTop = top,
                frameBottom = bottom,
                minPageHeight = minPageHeight,
                layoutKey = layoutKey,
                heading = { blocks[it].kind == BlockKind.HEADING },
                onTurn = turn,
                end = { EndCard(onFinish = onFinishDocument) },
            ) { index ->
                BlockItem(blocks[index], env)
            }
        }
    }
}

private const val SWIPE_THRESHOLD_DP = 48

/**
 * Taps and swipes on the pages, in one place so that a swipe is never also a tap. A touch that something under the finger uses (a
 * link, a button, a sentence the voice jumps to, a block of code scrolled sideways) is left to it, and so is a second finger: a
 * pinch is not a page turn. A long press does nothing.
 */
private suspend fun PointerInputScope.spreadGestures(onTap: (Offset) -> Unit, onSwipe: (Offset) -> Unit) {
    val slop = viewConfiguration.touchSlop
    val longPress = viewConfiguration.longPressTimeoutMillis
    awaitEachGesture {
        val down = awaitFirstDown()
        var moved = false
        var given = false
        var last = down
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || event.changes.size > 1 || change.isConsumed) {
                given = true
                break
            }
            last = change
            if (!change.pressed) break
            if (!moved && (change.position - down.position).getDistance() > slop) moved = true
            if (moved) change.consume()
        }
        if (given) return@awaitEachGesture
        last.consume()
        when {
            moved -> onSwipe(last.position - down.position)
            // A finger that rests on the text is not asking for the next page.
            last.uptimeMillis - down.uptimeMillis < longPress -> onTap(last.position)
        }
    }
}
