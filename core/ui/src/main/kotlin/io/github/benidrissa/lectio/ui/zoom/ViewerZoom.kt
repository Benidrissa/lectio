package io.github.benidrissa.lectio.ui.zoom

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The numbers of the picture viewer, with no Android in them (tested on the JVM). A "zoom" here is relative to the whole picture:
 * 1 shows it entire (the largest size that fits the view), 2 shows it twice as large.
 */
object ViewerZoom {
    /** One press of the "larger" or "smaller" button multiplies or divides the zoom by this. */
    const val BUTTON_STEP: Float = 1.5f

    /** A zoom this close to 1 counts as "whole picture". */
    const val WHOLE_TOLERANCE: Float = 1.05f

    /** A double tap on a picture that is shown entire goes at least this far in. */
    const val DOUBLE_TAP_MIN: Float = 2.5f

    /** The most the viewer ever enlarges, whatever the picture: past it nobody sees more, only blur. */
    const val MAX_ZOOM_LIMIT: Float = 8f

    /** At least this, so that a small picture (an icon, an equation) can still be looked at closely. */
    const val MAX_ZOOM_FLOOR: Float = 3f

    /** View pixels per picture pixel when the whole picture is shown. */
    fun fitScale(viewW: Float, viewH: Float, imageW: Float, imageH: Float): Float = min(viewW / imageW, viewH / imageH)

    /** The zoom at which the picture just covers the view (no empty band on either side). Never below 1. */
    fun fillZoom(viewW: Float, viewH: Float, imageW: Float, imageH: Float): Float {
        // A view or a picture with no size yet (the first frame): nothing to cover.
        if (viewW <= 0f || viewH <= 0f || imageW <= 0f || imageH <= 0f) return 1f
        val fit = fitScale(viewW, viewH, imageW, imageH)
        return max(1f, max(viewW / (imageW * fit), viewH / (imageH * fit)))
    }

    /**
     * Zoom beyond which a decoded bitmap shows no more detail: at 1/fit one bitmap pixel is one screen pixel, and the viewer allows
     * up to twice that (a softer but still readable enlargement). [MAX_ZOOM_FLOOR] to [MAX_ZOOM_LIMIT]. Computed from the decoded
     * size, which is what is in memory.
     */
    fun maxUsefulZoom(decodedW: Float, decodedH: Float, viewW: Float, viewH: Float): Float {
        val fit = fitScale(viewW, viewH, decodedW, decodedH)
        if (!(fit > 0f) || fit.isInfinite()) return MAX_ZOOM_FLOOR // no size to judge by yet
        return (2f / fit).coerceIn(MAX_ZOOM_FLOOR, MAX_ZOOM_LIMIT)
    }

    /** Where a double tap goes: back to the whole picture when it is enlarged, else to the zoom that fills the view (at least 2.5). */
    fun doubleTapTarget(zoom: Float, fillZoom: Float, maxZoom: Float): Float =
        if (zoom > WHOLE_TOLERANCE) 1f else min(maxZoom, max(DOUBLE_TAP_MIN, fillZoom))

    /** The "larger" button. */
    fun stepIn(zoom: Float, maxZoom: Float): Float = min(maxZoom, zoom * BUTTON_STEP)

    /** The "smaller" button: a zoom that would end up close to the whole picture is the whole picture. */
    fun stepOut(zoom: Float): Float {
        val next = zoom / BUTTON_STEP
        return if (next < WHOLE_TOLERANCE) 1f else next
    }

    fun percent(zoom: Float): Int = (zoom * 100f).roundToInt()
}
