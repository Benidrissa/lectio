package io.github.benidrissa.lectio.ui.zoom

import io.github.benidrissa.lectio.model.ReaderSettings
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The text-size multiplier ("zoom") of the reader. One source of truth for the numbers that the reader, its display sheet and the
 * settings page share: the limits come from the contract ([ReaderSettings]), the steps and the typography rules are here.
 * Pure Kotlin, no Android: tested on the JVM.
 *
 * 1.0 is the reader's normal body size (17 sp, before the phone's own font size, which `sp` already applies).
 */
object TextZoom {
    const val MIN: Float = ReaderSettings.MIN_FONT_SCALE
    const val MAX: Float = ReaderSettings.MAX_FONT_SCALE
    const val DEFAULT: Float = 1f

    /**
     * What the "-" and "+" buttons and the slider go through. A step is 10 to 25 %: about one perceptible jump, 13 stops over the
     * whole range of the contract.
     */
    val STOPS: List<Float> = listOf(0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.35f, 1.5f, 1.75f, 2f, 2.5f, 3f, 3.5f, 4f)

    /** A value that is not a number (a corrupted setting) is the normal size; anything else is held inside the limits. */
    fun clamp(value: Float): Float = if (value.isNaN() || value.isInfinite()) DEFAULT else value.coerceIn(MIN, MAX)

    /**
     * What a pinch leaves behind: a multiple of 0.05 (5 %), and exactly 1.0 when the person lets go within 4 % of it, so that the
     * normal size can be found again by feel.
     */
    fun settle(value: Float): Float {
        val v = clamp(value)
        if (abs(v - DEFAULT) < DETENT) return DEFAULT
        return clamp((v * 20f).roundToInt() / 20f)
    }

    /** The whole percentage to show: 1.35 is 135. */
    fun percent(value: Float): Int = (clamp(value) * 100f).roundToInt()

    /** The next stop above [value] (not [value] itself), or the maximum. */
    fun stepUp(value: Float): Float = STOPS.firstOrNull { it > value + STEP_EPSILON } ?: MAX

    /** The next stop below [value] (not [value] itself), or the minimum. */
    fun stepDown(value: Float): Float = STOPS.lastOrNull { it < value - STEP_EPSILON } ?: MIN

    /** Index in [STOPS] of the stop nearest to [value]: where the slider's thumb sits. */
    fun nearestStop(value: Float): Int = STOPS.indices.minByOrNull { abs(STOPS[it] - value) } ?: 0

    // ---- typography that depends on the zoom ------------------------------------------------------------------------------

    /**
     * Headings shrink toward the body size as the zoom grows: a level-1 title is 1.55 times the body at 100 %, but only 1.14 times
     * at 400 %, so that a word of a title still has a chance to fit a narrow column. Below 100 % they keep the full factor.
     */
    fun headingFactor(levelFactor: Float, zoom: Float): Float = 1f + (levelFactor - 1f) / maxOf(finiteOr(zoom, DEFAULT), 1f)

    /** Rough count of characters on a line: an average letter of a text face is about half an em wide. For decisions, not drawing. */
    fun charsPerLine(columnDp: Float, bodyDp: Float): Float = if (bodyDp <= 0f) 0f else columnDp / (AVERAGE_CHAR_EM * bodyDp)

    /** The column is never wider than this many ems: about 68 characters, the comfortable measure of a line. */
    const val MAX_MEASURE_EM: Float = 34f

    /** The widest the reading column may be at a body size of [bodyDp] (a font size taken in dp, so it includes the phone's own scale). */
    fun maxColumnDp(bodyDp: Float): Float = MAX_MEASURE_EM * bodyDp

    /** Below this many characters per line justified text opens big gaps between words: it falls back to ragged right. */
    const val MIN_CHARS_FOR_JUSTIFY: Float = 30f

    /** [requested] is the person's setting; it is never changed, only not applied when the lines are too short. */
    fun justifyAllowed(requested: Boolean, charsPerLine: Float): Boolean = requested && charsPerLine >= MIN_CHARS_FOR_JUSTIFY

    /** Narrow columns break long words: let the platform hyphenate them (`Hyphens.Auto`), as well as when the text is justified. */
    fun hyphenate(justified: Boolean, charsPerLine: Float): Boolean = justified || charsPerLine < MIN_CHARS_FOR_JUSTIFY

    /**
     * Width of a picture in the column: its natural size (one pixel is one dp, as on the web) times the zoom, never more than the
     * column. Continuous in the zoom (no threshold at which a picture jumps to full width). [naturalPx] is the width of the file;
     * a file whose width is unknown takes the column.
     */
    fun pictureWidthDp(naturalPx: Int, columnDp: Float, zoom: Float): Float =
        if (naturalPx <= 0) columnDp else min(columnDp, naturalPx * finiteOr(zoom, DEFAULT))

    /** Indent of one list level: about one font size, kept between 20 and 32 dp. */
    fun listIndentStepDp(bodyDp: Float): Float = bodyDp.coerceIn(20f, 32f)

    /** The whole indent of a list item never takes more than a third of the column. */
    fun listIndentDp(level: Int, bodyDp: Float, columnDp: Float): Float = min(level.coerceAtLeast(0) * listIndentStepDp(bodyDp), columnDp / 3f)

    /** Width of the bullet cell: wide enough for the glyph at any size, narrow enough to leave the text its room. */
    fun bulletCellDp(bodyDp: Float): Float = (0.6f * bodyDp).coerceIn(20f, 40f)

    /**
     * Width of the gutter that holds the question-mark button of a marked passage. From 150 % it is narrower (the button keeps its
     * 48 dp touch area, drawn over the start of the text), or the gutter would eat a sixth of a phone's column.
     */
    fun gutterDp(zoom: Float): Float = if (finiteOr(zoom, DEFAULT) >= GUTTER_NARROW_FROM) 28f else 48f

    /** Narrowest a table cell may be: it grows with the text above 100 % (a fixed width holds a few characters at 400 %). */
    fun tableCellMinDp(zoom: Float): Float = 64f * tableFactor(zoom)

    /** Widest a table cell may be, grown with the text in the same way. */
    fun tableCellMaxDp(zoom: Float): Float = 260f * tableFactor(zoom)

    /** The highest a picture of the flow may be, whatever the zoom: 560 dp, or 70 % of the screen when that is more. */
    fun pictureMaxHeightDp(viewportHeightDp: Float): Float = maxOf(PICTURE_MIN_CAP_DP, PICTURE_CAP_SHARE * finiteOr(viewportHeightDp, 0f))

    private fun tableFactor(zoom: Float): Float = maxOf(finiteOr(zoom, DEFAULT), 1f)

    /** A zoom that is not a number must not turn a measure into one. */
    private fun finiteOr(value: Float, fallback: Float): Float = if (value.isNaN() || value.isInfinite()) fallback else value

    private const val GUTTER_NARROW_FROM = 1.5f
    private const val PICTURE_MIN_CAP_DP = 560f
    private const val PICTURE_CAP_SHARE = 0.7f
    private const val AVERAGE_CHAR_EM = 0.5f
    private const val DETENT = 0.04f
    private const val STEP_EPSILON = 0.001f
}
