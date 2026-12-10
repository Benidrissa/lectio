package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.PageClip
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The room a figure takes on the screen, in dp. */
internal data class FigureSize(val widthDp: Float, val heightDp: Float)

/**
 * How large the figure [clip] is shown: at the scale that makes the text printed on its page the size of the reader's text
 * ([fontDp]), so that a small diagram stays small and a figure the width of the page fills the column. One that is nearly as wide
 * as the column (85 % or more) takes all of it, and one that is wider is reduced to it. Never higher than [maxHeightDp], the room
 * the figure itself may take (the caller keeps the padding out of it): width and height are reduced together.
 */
internal fun figureSize(clip: PageClip, columnDp: Float, fontDp: Float, maxHeightDp: Float): FigureSize {
    if (clip.width <= 0f || clip.height <= 0f) return FigureSize(0f, 0f)
    var scale = fontDp / clip.textSize.coerceIn(4f, 72f)
    if (columnDp > 0f && clip.width * scale >= columnDp * NEARLY_FULL_WIDTH) scale = columnDp / clip.width
    if (maxHeightDp > 0f && clip.height * scale > maxHeightDp) scale = maxHeightDp / clip.height
    return FigureSize(clip.width * scale, clip.height * scale)
}

private const val NEARLY_FULL_WIDTH = 0.85f

/** The most pixels a figure is drawn with on the page: a large screen's worth, as for the formulas. */
private const val MAX_FIGURE_PIXELS = 4_000_000f

/** The pixels to ask the source for a figure that takes [widthPx] by [heightPx] on screen: the same shape, with no more than about 4 million. */
internal fun figurePixels(widthPx: Int, heightPx: Int): Pair<Int, Int> {
    val reduction = maxOf(1f, sqrt(widthPx.toFloat() * heightPx / MAX_FIGURE_PIXELS))
    return (widthPx / reduction).roundToInt().coerceAtLeast(1) to (heightPx / reduction).roundToInt().coerceAtLeast(1)
}

/**
 * A figure of a PDF: the piece of the original page, in its own colours on white paper (also in the dark theme: it was drawn for
 * paper), centred in the column. Its box has its final size from the start, so that the text does not move when the picture
 * arrives. Without the original file, or when the piece cannot be drawn, the box of a missing picture stands instead. Like a file
 * picture it is not touched itself; the viewer opens from the small button over its corner.
 */
@Composable
internal fun PageFigureBlock(block: Block, env: BlockEnv) {
    val clip = block.clip
    val source = env.clips
    val description = block.text.ifBlank { stringResource(R.string.reader_image_default) }
    if (clip == null || source == null) {
        MissingPicture(description, missing = true)
        return
    }
    val density = LocalDensity.current
    val columnDp = clipRoomDp(block, env, under = false)
    val fontDp = with(density) { env.style.body.fontSize.toDp().value }
    val room = (minOf(PICTURE_MAX_HEIGHT_DP.dp, LocalBlockMaxHeight.current).value - 2 * FIGURE_PADDING_DP).coerceAtLeast(40f)
    val size = remember(clip, columnDp, fontDp, room) { figureSize(clip, columnDp, fontDp, room) }
    val widthPx = with(density) { size.widthDp.dp.toPx() }.roundToInt().coerceAtLeast(1)
    val heightPx = with(density) { size.heightDp.dp.toPx() }.roundToInt().coerceAtLeast(1)
    val (drawWidth, drawHeight) = figurePixels(widthPx, heightPx)
    var bitmap by remember(clip, drawWidth, source) { mutableStateOf(source.cachedPicture(clip, drawWidth)) }
    var failed by remember(clip, drawWidth, source) { mutableStateOf(false) }
    LaunchedEffect(clip, drawWidth, source) {
        if (bitmap == null) {
            val drawn = source.picture(clip, drawWidth, drawHeight)
            bitmap = drawn
            failed = drawn == null
        }
    }
    if (failed) {
        MissingPicture(description, missing = true)
        return
    }
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    Box(Modifier.fillMaxWidth().padding(vertical = FIGURE_PADDING_DP.dp), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.size(size.widthDp.dp, size.heightDp.dp)) {
            val paper = if (image != null) Color.White else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(4.dp))
                    .background(paper)
                    .semantics { contentDescription = description }
                    .testTag("reader_image_${block.index}"),
            ) {
                if (image != null) {
                    Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
                }
            }
            if (minOf(size.widthDp, size.heightDp) >= PICTURE_BUTTON_MIN_DP) {
                OpenInViewerButton(
                    block.index,
                    env,
                    Modifier.align(Alignment.TopStart).offset(x = size.widthDp.dp - MarkTarget - 4.dp, y = 4.dp),
                )
            }
        }
    }
}

private const val FIGURE_PADDING_DP = 8
