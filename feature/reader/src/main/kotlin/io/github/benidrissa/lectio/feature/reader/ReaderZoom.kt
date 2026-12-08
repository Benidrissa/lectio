package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.ui.zoom.ReaderZoomController
import io.github.benidrissa.lectio.ui.zoom.TextZoom
import io.github.benidrissa.lectio.ui.zoom.rememberReaderZoomController

/*
 * The zoom of the reader, in one place. What needs the lazy list (the anchor that keeps the passage under the fingers where it is)
 * is the controller built here; the rest of the reader only reads two things from it: the committed size, which the style is
 * built from, and the registry in which each text block records its layout.
 *
 * Where it hooks (ReaderScreen.kt, ReaderLoaded): the controller is made after the list state; `reflowZoomInput` sits on the outer
 * box (after imePadding), `reflowList` on the LazyColumn; each text block (BlockViews.kt, RichText) registers with the registry.
 */

/** Everything the zoom needs to know about the text at one size; the screen and the controller's off-screen layout both ask it. */
internal class ReaderMetrics(
    val screenWidthDp: Float,
    val density: Density,
) {
    /** The body's font size in dp at [zoom], the phone's own font size included. */
    fun bodyDp(zoom: Float): Float = with(density) { (BASE_TEXT_SP * zoom).sp.toDp().value }

    /** The reading column: the screen's width, never more than 720 dp, or than 34 ems of the body when that is more (see [readingColumnDp]). */
    fun columnDp(zoom: Float): Float = readingColumnDp(screenWidthDp, bodyDp(zoom))

    /** Width in dp left to the text of a block, from the column's rules: padding or gutter, list indent and bullet, quote bar. */
    fun textWidthDp(kind: BlockKind, level: Int, hasMarks: Boolean, zoom: Float): Float {
        val body = bodyDp(zoom)
        val column = columnDp(zoom)
        val left = if (hasMarks) TextZoom.gutterDp(zoom) else TEXT_SIDE_PADDING_DP
        var width = column - left - TEXT_SIDE_PADDING_DP
        when (kind) {
            BlockKind.LIST_ITEM -> width -= TextZoom.listIndentDp(level.coerceIn(0, 6), body, column) + TextZoom.bulletCellDp(body)
            BlockKind.QUOTE -> width -= QUOTE_RULE_DP
            else -> Unit
        }
        return width.coerceAtLeast(1f)
    }

    /** The constraints a block's text gets at [zoom]: [old] with the width that the new size gives it (text that never wraps keeps its own). */
    fun constraintsFor(block: Block, hasMarks: Boolean, zoom: Float, old: Constraints): Constraints {
        if (old.maxWidth == Constraints.Infinity) return old
        val width = with(density) { textWidthDp(block.kind, block.level, hasMarks, zoom).dp.roundToPx() }
        // A text in a weighted row is measured tight (min = max): the new width replaces both, even when it is the narrower one.
        return old.copy(minWidth = if (old.minWidth == old.maxWidth) width else minOf(old.minWidth, width), maxWidth = width)
    }

    private companion object {
        /** The quote's rule (3 dp) and the space after it (12 dp). */
        const val QUOTE_RULE_DP = 15f
    }
}

@Composable
internal fun rememberReaderMetrics(): ReaderMetrics {
    val density = LocalDensity.current
    val width = LocalConfiguration.current.screenWidthDp.toFloat()
    return remember(density, width) { ReaderMetrics(width, density) }
}

/**
 * The controller of this reader's zoom. The style of a block at any size is the one [buildReaderStyle] gives for that block's kind
 * (the same call as the screen's), [persist] writes the stored size once per reflow, and a size changed from outside (the settings
 * page, a restored backup) is shown without being written back.
 */
@Composable
internal fun rememberReaderZoom(
    listState: LazyListState,
    reader: ReaderSettings,
    /** The size the zoom starts at: the one the previous layout had settled on, which the stored setting may not hold yet. */
    initialScale: Float,
    language: String,
    blocks: List<Block>,
    metrics: ReaderMetrics,
    hasMarks: Boolean,
    persist: (Float) -> Unit,
): ReaderZoomController {
    val latestReader by rememberUpdatedState(reader)
    val latestBlocks by rememberUpdatedState(blocks)
    val latestMetrics by rememberUpdatedState(metrics)
    val latestMarks by rememberUpdatedState(hasMarks)
    val controller =
        rememberReaderZoomController(
            listState = listState,
            initialScale = initialScale,
            styles = { block, scale ->
                val style = buildReaderStyle(latestReader.copy(fontScale = scale), language, latestMetrics.screenWidthDp, latestMetrics.density)
                style.of(latestBlocks[block.coerceIn(0, latestBlocks.lastIndex)])
            },
            persist = persist,
            constraintsFor = { block, scale, old ->
                latestMetrics.constraintsFor(latestBlocks[block.coerceIn(0, latestBlocks.lastIndex)], latestMarks, scale, old)
            },
        )
    LaunchedEffect(controller, reader.fontScale) { controller.syncFromSettings(reader.fontScale) }
    return controller
}
