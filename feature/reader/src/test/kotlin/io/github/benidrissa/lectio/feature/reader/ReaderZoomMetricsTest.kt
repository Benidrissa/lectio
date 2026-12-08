package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The width the zoom's off-screen layout gives a block's text at another size. */
class ReaderZoomMetricsTest {
    private val density = Density(2f)
    private val metrics = ReaderMetrics(screenWidthDp = 360f, density = density)

    private fun px(dp: Float) = with(density) { dp.dp.roundToPx() }

    @Test
    fun aListItemThatGetsNarrowerWithTheSizeIsPlannedAtTheNarrowerWidth() {
        val block = Block(index = 0, kind = BlockKind.LIST_ITEM, text = "Un point", level = 1)
        // A text in a weighted row is measured tight: minimum and maximum are the same width.
        val old = Constraints.fixedWidth(px(metrics.textWidthDp(BlockKind.LIST_ITEM, 1, false, 1.1f)))
        val planned = metrics.constraintsFor(block, false, 2f, old)
        assertTrue("narrower: ${planned.maxWidth} < ${old.maxWidth}", planned.maxWidth < old.maxWidth)
        assertEquals("still tight", planned.maxWidth, planned.minWidth)
        assertEquals(px(metrics.textWidthDp(BlockKind.LIST_ITEM, 1, false, 2f)), planned.maxWidth)
    }

    @Test
    fun aLooseTextKeepsItsMinimumAndTakesTheNewMaximum() {
        val block = Block(index = 0, kind = BlockKind.PARAGRAPH, text = "Un paragraphe")
        val old = Constraints(minWidth = 0, maxWidth = px(300f))
        val planned = metrics.constraintsFor(block, false, 2f, old)
        assertEquals(0, planned.minWidth)
        assertEquals(px(metrics.textWidthDp(BlockKind.PARAGRAPH, 0, false, 2f)), planned.maxWidth)
    }

    @Test
    fun aTextThatNeverWrapsIsLeftAlone() {
        val block = Block(index = 0, kind = BlockKind.CODE, text = "x = 1")
        val old = Constraints(maxWidth = Constraints.Infinity)
        assertEquals(old, metrics.constraintsFor(block, false, 2f, old))
    }
}
