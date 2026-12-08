package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import io.github.benidrissa.lectio.ui.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What the reader keeps about the blocks that are on screen, so that a change of text size can keep the passage under the fingers
 * under the fingers. Only visible blocks are in it (an item adds itself when its text is laid out and leaves when it is disposed):
 * about ten entries, whatever the size of the document. Main thread only.
 *
 * The reader does not call it by hand: a block calls [rememberBlockTracker] and passes the result to its text.
 */
class BlockLayoutRegistry {
    internal class Entry {
        var layout: TextLayoutResult? = null
        var coords: LayoutCoordinates? = null
    }

    private val entries = HashMap<Int, Entry>()

    internal fun entry(index: Int): Entry = entries.getOrPut(index) { Entry() }

    /** How many blocks are registered: about as many as fit on the screen, never more. */
    val size: Int get() = entries.size

    /** The last layout of the text of block [index], or null when the block is not on screen. */
    fun layoutOf(index: Int): TextLayoutResult? = entries[index]?.layout

    /** Where block [index] is placed, or null when it is not on screen. */
    fun coordsOf(index: Int): LayoutCoordinates? = entries[index]?.coords

    fun layoutDone(index: Int, layout: TextLayoutResult) {
        entry(index).layout = layout
    }

    fun placed(index: Int, coords: LayoutCoordinates) {
        entry(index).coords = coords
    }

    fun remove(index: Int) {
        entries.remove(index)
    }
}

/**
 * The two hooks of a block's text, for [BlockLayoutRegistry]: give [onTextLayout] to the text's `onTextLayout`, and [modifier] to the
 * text itself, AFTER its padding (`Modifier.padding(...).then(tracker.modifier)`): the character positions of the layout are
 * measured from the text's own corner, and that is the corner [modifier] reports.
 */
class BlockTracker internal constructor(private val registry: BlockLayoutRegistry, private val index: Int) {
    val modifier: Modifier = Modifier.onGloballyPositioned { registry.placed(index, it) }

    fun onTextLayout(layout: TextLayoutResult) = registry.layoutDone(index, layout)
}

/** Registers block [index] while it is on screen and removes it when it leaves, so that the registry stays as small as the screen. */
@Composable
fun rememberBlockTracker(registry: BlockLayoutRegistry, index: Int): BlockTracker {
    DisposableEffect(registry, index) { onDispose { registry.remove(index) } }
    return remember(registry, index) { BlockTracker(registry, index) }
}

/** The passage that must stay where it is: a character of a text block, or a fraction of the height of any other block. */
internal sealed interface ZoomAnchor {
    val block: Int

    class InText(override val block: Int, val charOffset: Int, val textTopInItem: Float) : ZoomAnchor

    class InBox(override val block: Int, val fraction: Float) : ZoomAnchor
}

/** The text style a block gets at a given text size. The reader implements it with `buildReaderStyle(settings.copy(fontScale = s), language)`. */
fun interface StyleResolver {
    fun styleOf(block: Int, scale: Float): TextStyle
}

/**
 * Connects the pinch, the buttons and the keyboard to the lazy list. It owns the rule "the text under the fingers stays under the
 * fingers" when the size changes:
 *
 *  1. the passage under the fingers is found in the layout that is on screen (a character offset in a text block);
 *  2. that block is laid out again, off screen, at the new size, with the same constraints ([TextMeasurer]: about a millisecond for a
 *     long paragraph), which tells where the character will be inside the block;
 *  3. the new size and the new scroll position (`requestScrollToItem(block, offset)`) are applied in one snapshot, so that the next
 *     measure of the list lays out the new text already at the right place: no frame shows the reflowed text in the wrong place;
 *  4. when the block has been laid out for real, the position is checked frame after frame and, if it differs by more than a pixel
 *     or two (a difference between the off-screen layout and the real one), corrected with `dispatchRawDelta`.
 *
 * Build it with [rememberReaderZoomController]. The reader reads [zoom] (`zoom.committed` is the size its style is built from).
 */
@Stable
class ReaderZoomController(
    val zoom: ReflowZoomState,
    private val listState: LazyListState,
    val registry: BlockLayoutRegistry,
    private val measurer: TextMeasurer,
    private val scope: CoroutineScope,
    private val styles: StyleResolver,
    /** Constraints a block's text gets at the new size (the column's maximum width may follow the text size). Default: unchanged. */
    private val constraintsFor: (block: Int, scale: Float, old: Constraints) -> Constraints = { _, _, old -> old },
    /** Stores the new size (the view model's `updateReader`). Called once per reflow, never per frame. */
    private val persist: (Float) -> Unit,
    /** The detector's numbers; [reflowZoomInput] and the touch-pad rest time read them from here. */
    val tuning: PinchTuning = PinchTuning(),
) : PinchListener {
    /** Coordinates of the lazy list, taken by an `onGloballyPositioned` placed after `reflowPreview` so that they ignore the preview. */
    var listCoords: LayoutCoordinates? = null

    /** Off only in tests, to see the position the plan alone gives, without the correction that follows the real layout. */
    internal var settleEnabled: Boolean = true

    private var settleJob: Job? = null
    private var touchpadJob: Job? = null

    /** What this controller has handed to [persist] and has not yet seen come back through [syncFromSettings], oldest first. */
    private val pending = ArrayDeque<Pair<Float, Long>>()

    /**
     * The passage a pinch holds, taken at its first reflow and kept to its end. Every later reflow of the same gesture puts the same
     * character under the fingers: taking "the character under the fingers" again each time would let it slide along the line, by up
     * to a line's width at each reflow, and the passage would end a line or more away.
     */
    private var gestureAnchor: ZoomAnchor? = null

    /**
     * The passage the last button press held. The next press holds the same one as long as it is still where the last press left it
     * (the person has not scrolled in between): pressing "larger" three times does not let the passage drift along its line.
     */
    private var buttonAnchor: ZoomAnchor? = null

    override fun onBegin(centroid: Offset) {
        gestureAnchor = null
        zoom.begin(centroid)
    }

    override fun onUpdate(zoomChange: Float, centroid: Offset) {
        zoom.update(zoomChange, centroid)
        if (zoom.drifted()) reflowGesture(ending = false)
    }

    override fun onPause(centroid: Offset) {
        if (zoom.factor != 1f) reflowGesture(ending = false)
    }

    override fun onEnd(centroid: Offset) {
        reflowGesture(ending = true)
    }

    /** The preview becomes a layout. The content under the fingers is the one at the preview's pivot; the fingers now hold it at pivot + translation. */
    private fun reflowGesture(ending: Boolean) {
        // Fingers that did not change the size leave it as it is: a size that is not a multiple of 5 % (an old setting) is not rounded
        // by merely touching the text.
        val size = if (zoom.factor == 1f) zoom.committed else TextZoom.settle(zoom.target)
        reflowTo(size, contentPoint = zoom.pivot, focal = zoom.pivot + zoom.translation, ending = ending, inGesture = true)
    }

    /** One step of the display sheet from the current size: +1 to enlarge, -1 to reduce (Ctrl + wheel, Ctrl + "+" and "-"). */
    fun step(direction: Int) {
        val now = zoom.committed
        setScale(if (direction > 0) TextZoom.stepUp(now) else TextZoom.stepDown(now))
    }

    /** The normal size. */
    fun reset() = setScale(TextZoom.DEFAULT)

    /**
     * The buttons and the slider of the display sheet, the keyboard: the middle of the list stays where it is. Go through here
     * rather than writing the setting, so that the passage being read does not jump and the style has one source.
     */
    fun setScale(value: Float) {
        val size = listCoords?.takeIf { it.isAttached }?.size
        if (size == null) {
            zoom.set(value)
            store(zoom.committed)
            return
        }
        val middle = Offset(size.width / 2f, size.height / 2f)
        reflowTo(TextZoom.clamp(value), contentPoint = middle, focal = middle, ending = true, inGesture = false)
    }

    /**
     * A size that was changed outside the gesture (a restored or synchronised setting, the settings page): show it, if no pinch is
     * in progress and it is not the size already shown. Nothing is stored: it came from the store.
     */
    fun syncFromSettings(value: Float) {
        val shown = TextZoom.clamp(value)
        val now = System.nanoTime()
        while (pending.isNotEmpty() && now - pending.first().second > ECHO_NANOS) pending.removeFirst()
        // The store hands back, a little late, what this controller wrote (several writes during one pinch, the last of them
        // after the fingers lifted): the older ones must not put the text back to a size it has already left.
        val echo = pending.indexOfFirst { abs(it.first - shown) <= SAME_SCALE }
        if (echo >= 0) {
            repeat(echo + 1) { pending.removeFirst() }
            return
        }
        pending.clear()
        if (!zoom.active && abs(shown - zoom.committed) > SAME_SCALE) zoom.set(shown)
    }

    /** Hands the size to the store and remembers it, so that its return is told from a change made elsewhere. */
    private fun store(value: Float) {
        pending.addLast(value to System.nanoTime())
        while (pending.size > MAX_PENDING) pending.removeFirst()
        persist(value)
    }

    /**
     * A touch-pad pinch (continuous events, no "fingers up"): the preview follows it, and the text is laid out when the events stop
     * for a moment ([PinchTuning.idleCommitMillis]).
     */
    fun onTouchpadScale(factor: Float, focal: Offset) {
        if (!zoom.active) onBegin(focal)
        onUpdate(factor, focal)
        touchpadJob?.cancel()
        touchpadJob =
            scope.launch {
                delay(tuning.idleCommitMillis)
                if (zoom.active) onEnd(focal)
            }
    }

    private fun reflowTo(newScale: Float, contentPoint: Offset, focal: Offset, ending: Boolean, inGesture: Boolean) {
        if (abs(newScale - zoom.committed) < SAME_SCALE) {
            Snapshot.withMutableSnapshot { zoom.commit(zoom.committed, if (ending) null else focal) }
            if (ending) zoom.end()
            if (ending && inGesture) gestureAnchor = null
            return
        }
        val anchor =
            if (inGesture) {
                gestureAnchor?.let(::refreshed) ?: capture(contentPoint)
            } else {
                buttonAnchor?.let(::refreshed)?.takeIf { abs(currentY(it) - focal.y) <= HELD_TOLERANCE_PX } ?: capture(contentPoint)
            }
        if (inGesture) gestureAnchor = if (ending) null else anchor else buttonAnchor = anchor
        val plan = anchor?.let { plan(it, newScale, focal.y) }
        val measuredBefore = listState.layoutInfo // the settle step waits for a measure that comes after this one
        val layoutBefore = anchor?.let { registry.layoutOf(it.block) } // ... and for the block's text to be laid out again
        Snapshot.withMutableSnapshot {
            zoom.commit(newScale, if (ending) null else focal)
            if (plan != null) listState.requestScrollToItem(plan.first, plan.second)
        }
        if (ending) zoom.end()
        store(newScale)
        settleJob?.cancel()
        settleJob = if (anchor != null && settleEnabled) scope.launch { settle(anchor, focal.y, measuredBefore, layoutBefore) } else null
    }

    /** The same passage, found again in the layout that is on screen now; null when it has left the screen (the caller captures anew). */
    private fun refreshed(anchor: ZoomAnchor): ZoomAnchor? {
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == anchor.block } ?: return null
        if (anchor !is ZoomAnchor.InText) return anchor // the fraction of a block's height holds whatever its size
        val layout = registry.layoutOf(anchor.block)
        val coords = registry.coordsOf(anchor.block)
        val list = listCoords
        if (layout == null || coords == null || list == null || !coords.isAttached || !list.isAttached) return null
        if (anchor.charOffset >= layout.layoutInput.text.length) return null
        val textTop = list.localPositionOf(coords, Offset.Zero).y
        return ZoomAnchor.InText(anchor.block, anchor.charOffset, textTop - (item.offset + info.beforeContentPadding))
    }

    private fun capture(point: Offset): ZoomAnchor? {
        val info = listState.layoutInfo
        val pad = info.beforeContentPadding
        val items = info.visibleItemsInfo
        val hit =
            items.firstOrNull { point.y >= it.offset + pad && point.y < it.offset + pad + it.size }
                ?: items.minByOrNull { abs(it.offset + pad + it.size / 2f - point.y) }
                ?: return null
        val itemTop = (hit.offset + pad).toFloat()
        val layout = registry.layoutOf(hit.index)
        val coords = registry.coordsOf(hit.index)
        val list = listCoords
        if (layout != null && coords != null && coords.isAttached && list != null && list.isAttached && layout.layoutInput.text.isNotEmpty()) {
            val topLeft = list.localPositionOf(coords, Offset.Zero)
            // A finger well under the registered text is on something else of the item (a translation shown under the original): the
            // text's last line would be the wrong passage, so the place is kept as a fraction of the item's height.
            val below = point.y - (topLeft.y + layout.size.height)
            if (below > layout.layoutInput.density.density * BELOW_TEXT_DP) {
                return ZoomAnchor.InBox(hit.index, ((point.y - itemTop) / hit.size.coerceAtLeast(1)).coerceIn(0f, 1f))
            }
            val local =
                Offset(
                    (point.x - topLeft.x).coerceIn(0f, layout.size.width.toFloat()),
                    (point.y - topLeft.y).coerceIn(0f, layout.size.height.toFloat()),
                )
            return ZoomAnchor.InText(hit.index, layout.getOffsetForPosition(local), topLeft.y - itemTop)
        }
        return ZoomAnchor.InBox(hit.index, ((point.y - itemTop) / hit.size.coerceAtLeast(1)).coerceIn(0f, 1f))
    }

    /** (block, scrollOffset) for `requestScrollToItem`, or null when the new position cannot be known before the real layout. */
    private fun plan(anchor: ZoomAnchor, newScale: Float, focalY: Float): Pair<Int, Int>? {
        if (anchor !is ZoomAnchor.InText) return null
        val old = registry.layoutOf(anchor.block) ?: return null
        val input = old.layoutInput
        if (input.text.length > MAX_PLANNED_CHARS) return null // the real layout will do, and the settle step corrects the rest
        val measured =
            measurer.measure(
                text = input.text,
                // What the text really gets is the theme's own style (letter spacing, line-height style...) with the reader's style
                // over it: the old layout carries the first, the resolver gives the second.
                style = input.style.merge(styles.styleOf(anchor.block, newScale)),
                overflow = input.overflow,
                softWrap = input.softWrap,
                maxLines = input.maxLines,
                placeholders = input.placeholders,
                constraints = constraintsFor(anchor.block, newScale, input.constraints),
                layoutDirection = input.layoutDirection,
                density = input.density,
                fontFamilyResolver = input.fontFamilyResolver,
                skipCache = true,
            )
        val last = (input.text.length - 1).coerceAtLeast(0)
        val box = measured.getBoundingBox(anchor.charOffset.coerceIn(0, last))
        // The item must sit so that the character's middle lands on [focalY]. Item offsets are counted from the start of the content,
        // which is `beforeContentPadding` below the top edge of the list; a scroll offset of +n puts the item n pixels higher.
        val offset = listState.layoutInfo.beforeContentPadding + anchor.textTopInItem + box.center.y - focalY
        return anchor.block to offset.roundToInt()
    }

    /**
     * After the real layout: how far is the passage from where the fingers are? A pixel or two is left alone. It looks once per frame
     * and stops after two quiet frames, after half a second, or when the list cannot move any further (the start or the end of the
     * document). The block's text must be a new layout, not the one of before the commit: whatever the style resolver said, the check
     * is made on what is really on screen.
     */
    private suspend fun settle(anchor: ZoomAnchor, focalY: Float, measuredBefore: LazyListLayoutInfo, layoutBefore: TextLayoutResult?) {
        var quietFrames = 0
        withTimeoutOrNull(SETTLE_MILLIS) {
            while (quietFrames < 2) {
                withFrameNanos { }
                // The list has not been measured since the commit, or the block still has its old text: look again next frame.
                if (listState.layoutInfo === measuredBefore) continue
                if (anchor is ZoomAnchor.InText && registry.layoutOf(anchor.block) === layoutBefore) continue
                val error = currentY(anchor) - focalY
                if (error.isNaN()) continue
                if (abs(error) > SETTLE_TOLERANCE_PX) {
                    val moved = listState.dispatchRawDelta(error)
                    if (abs(moved) < 0.5f) break // the edge of the document: the passage cannot be brought any closer
                    quietFrames = 0
                } else {
                    quietFrames++
                }
            }
        }
    }

    private fun currentY(anchor: ZoomAnchor): Float {
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == anchor.block } ?: return Float.NaN
        val itemTop = (item.offset + info.beforeContentPadding).toFloat()
        return when (anchor) {
            is ZoomAnchor.InBox -> itemTop + anchor.fraction * item.size
            is ZoomAnchor.InText -> {
                val layout = registry.layoutOf(anchor.block) ?: return Float.NaN
                val coords = registry.coordsOf(anchor.block)
                val list = listCoords
                if (coords == null || list == null || !coords.isAttached || !list.isAttached) return Float.NaN
                val last = (layout.layoutInput.text.length - 1).coerceAtLeast(0)
                list.localPositionOf(coords, Offset.Zero).y + layout.getBoundingBox(anchor.charOffset.coerceIn(0, last)).center.y
            }
        }
    }

    private companion object {
        const val SAME_SCALE = 0.005f

        /** A finger this far (dp) under the registered text is not on it: the room a block leaves under its text is smaller. */
        const val BELOW_TEXT_DP = 7f
        const val SETTLE_MILLIS = 500L
        const val SETTLE_TOLERANCE_PX = 1.5f

        /** A size written to the store is expected back within this time; later than that it is taken for a change made elsewhere. */
        const val ECHO_NANOS = 5_000_000_000L
        const val MAX_PENDING = 16

        /** A passage this close to the row it was put on is still "where it was left". */
        const val HELD_TOLERANCE_PX = 4f

        /** A paragraph of this many characters or more is laid out only once (for real): two layouts of it would cost more than they gain. */
        const val MAX_PLANNED_CHARS = 4_000
    }
}

/**
 * The controller of a reader, remembered for the life of its list. [styles], [constraintsFor] and [persist] are read at the time of
 * each reflow (the latest lambda is used), so the reader can pass lambdas that capture its current settings; [initialScale] is read
 * once (later outside changes go through [ReaderZoomController.syncFromSettings]). Its `registry` is what blocks register with.
 *
 * The reader's wiring:
 *  - `val zoom = controller.zoom`; build the style from `zoom.committed`;
 *  - on the outer box: `Modifier.reflowZoomInput(controller, enabled)`, then `focusable()`;
 *  - on the list: `Modifier.reflowList(controller)`; in every block's text: [rememberBlockTracker];
 *  - `ZoomBadge(zoom)` over the text; the display sheet's [TextSizeControl] calls [ReaderZoomController.setScale] and
 *    [ReaderZoomController.reset].
 */
@Composable
fun rememberReaderZoomController(
    listState: LazyListState,
    initialScale: Float,
    styles: StyleResolver,
    persist: (Float) -> Unit,
    constraintsFor: (block: Int, scale: Float, old: Constraints) -> Constraints = { _, _, old -> old },
    tuning: PinchTuning = PinchTuning(),
): ReaderZoomController {
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val scope = rememberCoroutineScope()
    val registry = remember { BlockLayoutRegistry() }
    val latestStyles by rememberUpdatedState(styles)
    val latestConstraints by rememberUpdatedState(constraintsFor)
    val latestPersist by rememberUpdatedState(persist)
    return remember(listState, registry, measurer, scope, tuning) {
        ReaderZoomController(
            zoom = ReflowZoomState(initialScale),
            listState = listState,
            registry = registry,
            measurer = measurer,
            scope = scope,
            styles = { block, scale -> latestStyles.styleOf(block, scale) },
            constraintsFor = { block, scale, old -> latestConstraints(block, scale, old) },
            persist = { latestPersist(it) },
            tuning = tuning,
        )
    }
}

/** The preview of the pinch on the lazy list, and the list's coordinates for the controller, in the order that keeps them clean. */
fun Modifier.reflowList(controller: ReaderZoomController): Modifier =
    reflowPreview(controller.zoom).onGloballyPositioned { controller.listCoords = it }

/**
 * Pinch, Ctrl + wheel / touch-pad pinch and Ctrl + "+", "-", "0" for the controller, on the reader's outer box. [enabled] is false
 * while a sheet, the original pages, the player or the picture viewer is shown. Add `focusable()` after it (keys need a focused
 * ancestor) and ask for focus when the reader opens.
 */
fun Modifier.reflowZoomInput(controller: ReaderZoomController, enabled: Boolean): Modifier =
    this
        .reflowKeys(enabled, onStep = controller::step, onReset = controller::reset)
        .reflowWheel(enabled, onStep = controller::step, onScale = controller::onTouchpadScale)
        .reflowPinch(enabled, controller, controller.tuning)

/**
 * The same three actions for a screen reader, as custom actions of the node that holds the text (TalkBack lists them in its actions
 * menu). They are an addition to the buttons of the display sheet, which stay the reliable route.
 */
@Composable
fun Modifier.reflowAccessibilityActions(controller: ReaderZoomController): Modifier {
    val larger = stringResource(R.string.ui_zoom_larger)
    val smaller = stringResource(R.string.ui_zoom_smaller)
    val normal = stringResource(R.string.ui_zoom_reset)
    return semantics {
        customActions =
            listOf(
                CustomAccessibilityAction(larger) {
                    controller.step(1)
                    true
                },
                CustomAccessibilityAction(smaller) {
                    controller.step(-1)
                    true
                },
                CustomAccessibilityAction(normal) {
                    controller.reset()
                    true
                },
            )
    }
}
