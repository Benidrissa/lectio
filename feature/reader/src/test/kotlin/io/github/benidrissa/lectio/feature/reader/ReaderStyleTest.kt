package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The typography rules of the reader at any size: pure functions of the settings and the screen's width. */
class ReaderStyleTest {
    private val density = Density(density = 1f, fontScale = 1f)

    private fun style(scale: Float, justify: Boolean = true, width: Float? = 360f) =
        buildReaderStyle(ReaderSettings(fontScale = scale, justify = justify), "fr", width, if (width == null) null else density)

    @Test
    fun theLimitsAreTheContractsEightyToFourHundredPercent() {
        assertEquals(17f * 4f, style(4f).body.fontSize.value, 0.001f)
        assertEquals("above the limit it is held at 400 %", 17f * 4f, style(9f).body.fontSize.value, 0.001f)
        assertEquals("under the limit it is held at 80 %", 17f * 0.8f, style(0.1f).body.fontSize.value, 0.001f)
        assertEquals("not a number is the normal size", 17f, style(Float.NaN).body.fontSize.value, 0.001f)
    }

    @Test
    fun aHeadingKeepsLessOfItsExcessAsTheTextGrows() {
        fun ratio(scale: Float) = style(scale).heading(1).fontSize.value / style(scale).body.fontSize.value
        assertEquals(1.55f, ratio(1f), 0.01f)
        assertEquals(1.28f, ratio(2f), 0.01f)
        assertEquals(1.14f, ratio(4f), 0.01f)
        assertEquals("under 100 % the full factor", 1.55f, ratio(0.8f), 0.01f)
    }

    @Test
    fun justificationIsKeptWhereTheLineIsLongEnoughAndDroppedWhereItIsNot() {
        assertEquals(TextAlign.Justify, style(1f).body.textAlign)
        assertEquals(LineBreak.Paragraph, style(1f).body.lineBreak)
        assertEquals("a line of 15 characters is not justified", TextAlign.Start, style(4f).body.textAlign)
        assertEquals(LineBreak.Simple, style(4f).body.lineBreak)
        assertEquals("the person's wish is never changed, only not applied", TextAlign.Start, style(1f, justify = false).body.textAlign)
        assertEquals("without a width the setting is applied as it is", TextAlign.Justify, style(4f, width = null).body.textAlign)
    }

    @Test
    fun narrowColumnsHyphenateAndRoomyOnesDoNot() {
        assertEquals("justified text is hyphenated", Hyphens.Auto, style(1f).body.hyphens)
        assertEquals("ragged and roomy: no hyphen", Hyphens.None, style(1f, justify = false).body.hyphens)
        assertEquals("ragged and narrow: hyphens keep the words whole on a line", Hyphens.Auto, style(3f, justify = false).body.hyphens)
        assertEquals("a title hyphenates only from 150 %", Hyphens.None, style(1f).heading(1).hyphens)
        assertEquals(Hyphens.Auto, style(2f).heading(1).hyphens)
    }

    @Test
    fun everyStyleSaysItsHyphensAndItsLineBreakItself() {
        for (scale in listOf(0.8f, 1f, 2f, 4f)) {
            val s = style(scale)
            val all = listOf(s.body, s.quote, s.caption, s.small, s.code, s.formula, s.table) + (1..6).map { s.heading(it) }
            for (t in all) {
                assertNotEquals("hyphens at $scale", Hyphens.Unspecified, t.hyphens)
                assertNotEquals("line break at $scale", LineBreak.Unspecified, t.lineBreak)
            }
        }
        assertEquals("code is never hyphenated", Hyphens.None, style(4f).code.hyphens)
    }

    @Test
    fun theStyleOfABlockIsTheOneOfItsKind() {
        val s = style(1f)
        fun of(kind: BlockKind, level: Int = 0) = s.of(Block(index = 0, kind = kind, text = "x", level = level))
        assertEquals(s.heading(2), of(BlockKind.HEADING, 2))
        assertEquals(s.body, of(BlockKind.PARAGRAPH))
        assertEquals(s.body, of(BlockKind.LIST_ITEM))
        assertEquals(s.quote, of(BlockKind.QUOTE))
        assertEquals(s.caption, of(BlockKind.CAPTION))
        assertEquals(s.small, of(BlockKind.FOOTNOTE))
        assertEquals(s.small, of(BlockKind.REFERENCE))
        assertEquals(s.formula, of(BlockKind.FORMULA))
        assertEquals(s.code, of(BlockKind.CODE))
        assertEquals(s.body, of(BlockKind.TABLE))
    }

    // ---- the column and the width of the text ------------------------------------------------------------------------------

    @Test
    fun theColumnIsAsWideAsItAlwaysWasAtOneHundredPercentAndOnlyGrowsWithTheText() {
        val wide = ReaderMetrics(1200f, density)
        assertEquals("the 720 dp cap of before, not 34 em of 17 dp", 720f, wide.columnDp(1f), 0.001f)
        assertEquals("a window of 900 dp, landscape", 720f, ReaderMetrics(900f, density).columnDp(1f), 0.001f)
        assertEquals("34 em of 34 dp from 200 %", 1156f, wide.columnDp(2f), 0.5f)
        assertEquals("never more than the screen", 800f, ReaderMetrics(800f, density).columnDp(2f), 0.5f)
        assertEquals(360f, ReaderMetrics(360f, density).columnDp(1f), 0.001f)
        assertEquals("below 100 %, the cap of before", 720f, wide.columnDp(0.8f), 0.001f)
    }

    @Test
    fun theWidthOfTheTextFollowsPaddingGutterIndentAndBullet() {
        val m = ReaderMetrics(360f, density)
        assertEquals(328f, m.textWidthDp(BlockKind.PARAGRAPH, 0, hasMarks = false, zoom = 1f), 0.01f)
        assertEquals("the gutter of a marked passage, 48 dp then 28 dp", 296f, m.textWidthDp(BlockKind.PARAGRAPH, 0, true, 1f), 0.01f)
        assertEquals(316f, m.textWidthDp(BlockKind.PARAGRAPH, 0, true, 2f), 0.01f)
        assertEquals("quote: the bar and its space", 313f, m.textWidthDp(BlockKind.QUOTE, 0, false, 1f), 0.01f)
        val list = m.textWidthDp(BlockKind.LIST_ITEM, 1, false, 1f)
        assertTrue("indent of one step and the bullet's cell come off the text: $list", list < 328f - 17f)
        val big = m.textWidthDp(BlockKind.LIST_ITEM, 3, false, 4f)
        assertTrue("never less than something to write in: $big", big >= 1f)
    }

    @Test
    fun theConstraintsOfABlockGetTheNewWidthButUnboundedTextKeepsItsOwn() {
        val m = ReaderMetrics(360f, density)
        val block = Block(index = 0, kind = BlockKind.PARAGRAPH, text = "x")
        val old = Constraints(maxWidth = 300, maxHeight = Constraints.Infinity)
        assertEquals(328, m.constraintsFor(block, false, 1f, old).maxWidth)
        val code = Block(index = 1, kind = BlockKind.CODE, text = "x")
        val unbounded = Constraints(maxWidth = Constraints.Infinity)
        assertEquals(Constraints.Infinity, m.constraintsFor(code, false, 2f, unbounded).maxWidth)
    }
}
