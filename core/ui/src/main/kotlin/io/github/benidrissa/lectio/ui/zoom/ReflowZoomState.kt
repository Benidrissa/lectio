package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer

/**
 * The zoom of a reflowing column, in two layers.
 *
 *  - [committed] is the text-size multiplier the layout is built with. Changing it makes the text break its lines again. It is the
 *    only source of the reader's style: the stored setting follows it, never the other way round during a gesture.
 *  - [factor], [pivot] and [translation] are a picture of the column, enlarged or shrunk on the graphics card while the fingers are
 *    down. Reading them happens in the layer lambda of [reflowPreview] (draw phase): no recomposition, no layout, no text measuring.
 *
 * When the gesture is over (or pauses), the controller turns the preview into a new [committed] value and sets [factor] back to 1
 * in the same snapshot, so that the column is laid out once at the new size.
 */
@Stable
class ReflowZoomState(initial: Float = TextZoom.DEFAULT) {
    var committed: Float by mutableFloatStateOf(TextZoom.clamp(initial))
        private set

    /** Preview scale, relative to [committed]. 1 at rest. */
    var factor: Float by mutableFloatStateOf(1f)
        private set

    /** Fixed point of the preview scale, in the pixel space of the column (its top-left corner is the origin). */
    var pivot: Offset by mutableStateOf(Offset.Zero)
        private set

    /** How far the fingers' centre has travelled since the preview began. */
    var translation: Offset by mutableStateOf(Offset.Zero)
        private set

    /** Fingers are down on a recognised pinch. Read it to hide things that would flicker or to show the percentage. */
    var active: Boolean by mutableStateOf(false)
        private set

    private var startCentroid = Offset.Zero

    /** The size the person is asking for right now, kept inside the limits. The percentage badge shows (a settled form of) this. */
    val target: Float get() = TextZoom.clamp(committed * factor)

    /** The pinch begins at [centroid] (pixels in the column's space). */
    fun begin(centroid: Offset) {
        active = true
        startCentroid = centroid
        pivot = centroid
        translation = Offset.Zero
        factor = 1f
    }

    /** [zoomChange] is the ratio of the fingers' spread since the previous event. The preview never goes past the limits of the setting. */
    fun update(zoomChange: Float, centroid: Offset) {
        val low = TextZoom.MIN / committed
        val high = TextZoom.MAX / committed
        factor = (factor * zoomChange).coerceIn(low, high)
        translation = centroid - startCentroid
    }

    /** True when the preview has drifted so far that its blur and its overflow would be unpleasant: reflow now, fingers still down. */
    fun drifted(): Boolean = factor < DRIFT_LOW || factor > DRIFT_HIGH

    /**
     * The column has been laid out at [value]: the preview is dropped. Call it in the same snapshot as the scroll request. With
     * [newCentroid] the pinch goes on from there (the fingers are still down), without it the preview simply restarts at the origin.
     */
    fun commit(value: Float, newCentroid: Offset? = null) {
        committed = TextZoom.clamp(value)
        factor = 1f
        translation = Offset.Zero
        if (newCentroid != null) {
            startCentroid = newCentroid
            pivot = newCentroid
        }
    }

    /** The gesture is over: no preview, no fingers. [committed] stays. */
    fun end() {
        active = false
        factor = 1f
        translation = Offset.Zero
    }

    /** A new value that did not come from a pinch (the sheet's buttons, a restored setting): nothing to preview. */
    fun set(value: Float) {
        committed = TextZoom.clamp(value)
        factor = 1f
        translation = Offset.Zero
    }

    private companion object {
        const val DRIFT_LOW = 0.7f
        const val DRIFT_HIGH = 1.5f
    }
}

/**
 * Draws the column enlarged or shrunk around the fingers while they are down. Put it on the lazy list itself, then
 * `onGloballyPositioned` after it (see [reflowList]) so that the list's coordinates ignore the preview.
 *
 * The scale is applied to a render node: glyphs are drawn again at the new size, so they stay sharp (no offscreen buffer is made
 * while alpha stays 1, see `CompositingStrategy.Auto`). `clip` is left false so that the picture may run past the edges of the list.
 */
fun Modifier.reflowPreview(state: ReflowZoomState): Modifier =
    graphicsLayer {
        val f = state.factor
        val t = state.translation
        if (f != 1f || t != Offset.Zero) {
            scaleX = f
            scaleY = f
            transformOrigin =
                TransformOrigin(
                    if (size.width > 0f) state.pivot.x / size.width else 0.5f,
                    if (size.height > 0f) state.pivot.y / size.height else 0.5f,
                )
            translationX = t.x
            translationY = t.y
        }
    }
