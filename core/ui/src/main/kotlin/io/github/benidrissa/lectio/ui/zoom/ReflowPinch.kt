package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.fastForEach
import kotlin.math.abs
import kotlin.math.min

/** Numbers that can only be settled on the phone (a thin protective case, a thumb on the edge): all in one place. */
data class PinchTuning(
    /** The two fingers must start at least this many touch slops apart, or the ratio of their distances is noise. */
    val minSpanSlops: Float = 4f,
    /**
     * Each finger must have travelled this many slops along the line between them, in opposite directions: a palm that rests while
     * the other finger scrolls does not make a pinch.
     */
    val bothMoveSlops: Float = 0.35f,
    /** Fingers down but still for this long: lay the text out at the size reached so far, and go on from there. */
    val idleCommitMillis: Long = 180L,
)

/** Who listens to a recognised pinch. A long-lived object (the controller), so that the detector is not restarted at every recomposition. */
interface PinchListener {
    /** The pinch is recognised; [centroid] is the middle of the two fingers, in the pixel space of the modifier's node. */
    fun onBegin(centroid: Offset)

    /** [zoomChange] is the ratio of the distance between the fingers now and at the previous event. */
    fun onUpdate(zoomChange: Float, centroid: Offset)

    /** The fingers have not moved for [PinchTuning.idleCommitMillis] and are still down. Called once per rest. */
    fun onPause(centroid: Offset)

    /** All fingers are up (or the system took the gesture away: Compose then reports every pointer as up), or the modifier was removed. */
    fun onEnd(centroid: Offset)
}

/**
 * Recognises a two-finger pinch on its node without ever getting in the way of one finger.
 *
 *  - It watches the **Initial** pass, before the lazy list's scroll gets the events in the Main pass, and consumes **nothing** until
 *    the pinch is recognised: the first finger's touch, tap, link, long press and the beginning of a scroll all run as if it were
 *    not there.
 *  - Once recognised it consumes every change of the gesture, up to the last finger lifting. The scroll of the list sees consumed
 *    changes, stops without a fling, and does not pick the remaining finger up as a new scroll while others are still down.
 *  - Only the first two touch pointers count; a third (a palm, a thumb on the edge) is ignored. Mice and styluses are not pinches.
 *
 * Put it on a node that contains the list and everything that must not scroll under the fingers (the bars), and turn it off
 * ([enabled] false) while a sheet, a full-screen view or the player is shown, or its Initial pass would take their own pinches.
 * [listener] must be the same object from one recomposition to the next.
 */
fun Modifier.reflowPinch(enabled: Boolean, listener: PinchListener, tuning: PinchTuning = PinchTuning()): Modifier =
    if (!enabled) this else pointerInput(listener, tuning) { detectReflowPinch(listener, tuning) }

/** Movement of the fingers below this fraction of a touch slop is a finger's own tremor, not a movement. */
private const val QUIET_SLOPS = 0.25f

private suspend fun PointerInputScope.detectReflowPinch(listener: PinchListener, tuning: PinchTuning) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var first: PointerId? = null
        var second: PointerId? = null
        var startA = Offset.Zero
        var startB = Offset.Zero
        var lastSpan = 0f
        var lastCentroid = Offset.Zero
        var recognised = false
        var idleArmed = false
        // Where the fingers were when they last really moved, and when (the events' own clock): a finger that rests still trembles
        // by a pixel or two, and those events must not keep the rest from being noticed.
        var restSpan = 0f
        var restCentroid = Offset.Zero
        var restTime = 0L
        var lastEventTime = 0L
        val quiet = slop * QUIET_SLOPS
        try {
            while (true) {
                val next: PointerEvent? =
                    if (recognised && idleArmed) {
                        // Time left before the rest counts: what trembling events have already used is taken off.
                        val left = (tuning.idleCommitMillis - (lastEventTime - restTime)).coerceIn(1L, tuning.idleCommitMillis)
                        withTimeoutOrNull(left) { awaitPointerEvent(PointerEventPass.Initial) }
                    } else {
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                if (next == null) { // the fingers are down but still: reflow at the size reached, then go on from there
                    listener.onPause(lastCentroid)
                    idleArmed = false
                    continue
                }
                val event: PointerEvent = next
                lastEventTime = event.changes.fastFirstOrNull { it.pressed }?.uptimeMillis ?: event.changes.firstOrNull()?.uptimeMillis ?: lastEventTime
                val allUp = event.changes.fastAll { !it.pressed }

                if (!recognised) {
                    if (allUp) break // every finger is up and it never was a pinch: nothing was touched, nothing to undo
                    if (event.changes.fastAny { it.isConsumed }) continue // somebody above us took it: not ours
                    if (first == null || second == null) {
                        // Pair the first two touch fingers that are down.
                        var a: PointerId? = null
                        var b: PointerId? = null
                        event.changes.fastForEach { c ->
                            if (c.pressed && c.type == PointerType.Touch) {
                                if (a == null) a = c.id else if (b == null) b = c.id
                            }
                        }
                        val ida = a
                        val idb = b
                        if (ida != null && idb != null) {
                            first = ida
                            second = idb
                            startA = event.changes.fastFirstOrNull { it.id == ida }?.position ?: Offset.Zero
                            startB = event.changes.fastFirstOrNull { it.id == idb }?.position ?: Offset.Zero
                        }
                        continue
                    }
                    val pa = event.changes.fastFirstOrNull { it.id == first }
                    val pb = event.changes.fastFirstOrNull { it.id == second }
                    if (pa == null || pb == null || !pa.pressed || !pb.pressed) {
                        first = null // one of the pair left before it was a pinch: the next two fingers may form a new pair
                        second = null
                        continue
                    }
                    val axis = startB - startA
                    val axisLength = axis.getDistance()
                    if (axisLength < tuning.minSpanSlops * slop) {
                        // Two fingertips that start almost together: the ratio of their distances means nothing yet. Let the
                        // reference follow them until they are far enough apart for the movement to be measured.
                        startA = pa.position
                        startB = pb.position
                        continue
                    }
                    val ux = axis.x / axisLength
                    val uy = axis.y / axisLength
                    val ra = (pa.position.x - startA.x) * ux + (pa.position.y - startA.y) * uy
                    val rb = (pb.position.x - startB.x) * ux + (pb.position.y - startB.y) * uy
                    val spread = rb - ra
                    val bothMove = ra * rb < 0f && min(abs(ra), abs(rb)) >= tuning.bothMoveSlops * slop
                    if (bothMove && abs(spread) / 2f > slop) {
                        recognised = true
                        lastSpan = (pb.position - pa.position).getDistance()
                        lastCentroid = (pa.position + pb.position) / 2f
                        listener.onBegin(lastCentroid)
                        idleArmed = true
                        restSpan = lastSpan
                        restCentroid = lastCentroid
                        restTime = lastEventTime
                        event.changes.fastForEach { it.consume() }
                    }
                    continue
                }

                // Recognised: nobody else may see this gesture.
                val pa = event.changes.fastFirstOrNull { it.id == first }
                val pb = event.changes.fastFirstOrNull { it.id == second }
                if (pa != null && pb != null && pa.pressed && pb.pressed) {
                    val span = (pb.position - pa.position).getDistance()
                    val centroid = (pa.position + pb.position) / 2f
                    if (lastSpan > 0f && span > 0f && span != lastSpan) {
                        listener.onUpdate(span / lastSpan, centroid) // the preview follows every change, however small
                    } else if (centroid != lastCentroid) {
                        listener.onUpdate(1f, centroid) // the fingers only slid
                    }
                    lastSpan = span
                    lastCentroid = centroid
                    if (abs(span - restSpan) > quiet || (centroid - restCentroid).getDistance() > quiet) {
                        // A real movement: the rest starts again from here.
                        restSpan = span
                        restCentroid = centroid
                        restTime = lastEventTime
                        idleArmed = true
                    } else if (idleArmed && lastEventTime - restTime >= tuning.idleCommitMillis) {
                        // Only trembling since the rest began, and long enough: the fingers are at rest.
                        listener.onPause(centroid)
                        idleArmed = false
                    }
                }
                // The last "up" is consumed too: the drag node would otherwise see its tracked finger lift unconsumed and fling.
                event.changes.fastForEach { it.consume() }
                if (allUp) break
            }
        } finally {
            if (recognised) listener.onEnd(lastCentroid)
        }
    }
}

/**
 * Control + mouse wheel, and the pinch of a touch pad (ChromeOS, Android on a desktop). One wheel notch is one step of the display
 * sheet ([onStep] gets +1 to enlarge, -1 to reduce); a touch-pad pinch is continuous ([onScale] gets the ratio and the pointer's
 * place). The event is consumed in the Initial pass, and the lazy list's own wheel logic skips events that are already consumed, so
 * the text does not scroll at the same time. Fingers on the screen are not touched by it. The lambdas may be new at every recomposition:
 * the loop that listens holds no state, restarting it costs nothing.
 */
fun Modifier.reflowWheel(enabled: Boolean, onStep: (direction: Int) -> Unit, onScale: (factor: Float, focal: Offset) -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        pointerInput(onStep, onScale) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when (event.type) {
                        PointerEventType.Scroll ->
                            if (event.keyboardModifiers.isCtrlPressed && event.changes.none { it.isConsumed }) {
                                val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                // Compose reports a wheel turned away from the person as a negative y, like browsers: zoom in.
                                if (dy != 0f) {
                                    onStep(if (dy < 0f) 1 else -1)
                                    event.changes.fastForEach { it.consume() }
                                }
                            }
                        PointerEventType.ScaleChange -> {
                            var factor = 1f
                            event.changes.fastForEach { factor *= it.scaleFactor }
                            if (factor != 1f && factor > 0f) {
                                onScale(factor, event.changes.firstOrNull()?.position ?: Offset.Zero)
                                event.changes.fastForEach { it.consume() }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

/**
 * Control + "+", "-" and "0" on a hardware keyboard ([onStep] gets +1 or -1, [onReset] the normal size). Attach it BEFORE
 * `focusable()` on the focusable ancestor of the text, and ask for focus when the reader opens.
 */
fun Modifier.reflowKeys(enabled: Boolean, onStep: (direction: Int) -> Unit, onReset: () -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed) {
                false
            } else {
                when (event.key) {
                    Key.Plus, Key.Equals, Key.NumPadAdd -> {
                        onStep(1)
                        true
                    }
                    Key.Minus, Key.NumPadSubtract -> {
                        onStep(-1)
                        true
                    }
                    Key.Zero, Key.NumPad0 -> {
                        onReset()
                        true
                    }
                    else -> false
                }
            }
        }
    }
