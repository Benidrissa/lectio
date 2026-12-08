package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/** Five pages of solid colours: all A4-like, except the second one, which is square. */
private class FakePages(override val pageCount: Int = 5) : PageSource {
    override suspend fun render(index: Int, widthPx: Int): RenderedPage? {
        val aspect = if (index == 1) 1f else 1.414f
        val bitmap = Bitmap.createBitmap(widthPx, (widthPx * aspect).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (index % 2 == 0) AndroidColor.LTGRAY else AndroidColor.GRAY)
        return RenderedPage(bitmap, aspect)
    }

    override fun close() = Unit
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
class OriginalPagesTwoUpTest {
    @get:Rule val compose = createComposeRule()

    private fun show(twoPages: TwoPages = TwoPages.AUTO, initialPage: Int? = null, opens: Boolean = true) {
        compose.setContent {
            Themed(FakeGraph(), ThemeMode.LIGHT) {
                OriginalPagesView(
                    path = "unused.pdf",
                    initialPage = initialPage,
                    onClose = {},
                    twoPages = twoPages,
                    open = { _, holder ->
                        if (opens) holder.offer(FakePages())
                        opens
                    },
                )
            }
        }
    }

    private fun waitForPage(index: Int) {
        compose.await { compose.exists("reader_original_item_$index") }
        compose.waitForIdle()
    }

    private fun bounds(index: Int) = compose.onNodeWithTag("reader_original_item_$index").fetchSemanticsNode().boundsInRoot

    private fun indicator(text: String) = compose.onNodeWithTag("reader_original_page").assertTextEquals(text)

    @Test
    fun twoPagesShareARowOnAWideScreen() {
        show()
        waitForPage(1)
        val first = bounds(0)
        val second = bounds(1)
        assertEquals(first.top, second.top, 0.5f)
        assertTrue(first.left < second.left)
        assertTrue(first.right <= second.left)
        assertEquals(first.width, second.width, 1f)
        indicator("Pages 1–2 sur 5")
    }

    @Test
    fun theIndicatorNamesBothPagesOfTheRowOpened() {
        show(initialPage = 4)
        waitForPage(3)
        indicator("Pages 3–4 sur 5")
    }

    @Test
    fun aLastPageAloneKeepsTheWidthOfThePagesOfAPair() {
        show(initialPage = 5)
        waitForPage(4)
        val rootWidth = compose.onRoot().fetchSemanticsNode().size.width
        val page = bounds(4)
        // Half of the reader, less half the gap between two pages: not the whole width.
        assertTrue("a single page is blown up: ${page.width} of $rootWidth", page.width < rootWidth * 0.55f)
        assertTrue(page.width > rootWidth * 0.4f)
        indicator("Page 5 sur 5")
    }

    @Test
    fun neverKeepsOnePagePerRow() {
        show(TwoPages.NEVER)
        waitForPage(0)
        val rootWidth = compose.onRoot().fetchSemanticsNode().size.width
        assertTrue(bounds(0).width > rootWidth * 0.9f)
        assertTrue(!compose.exists("reader_original_item_1") || bounds(1).top > bounds(0).bottom - 0.5f)
        indicator("Page 1 sur 5")
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun aPhoneKeepsOnePagePerRow() {
        show()
        waitForPage(0)
        val rootWidth = compose.onRoot().fetchSemanticsNode().size.width
        assertTrue(bounds(0).width > rootWidth * 0.9f)
        indicator("Page 1 sur 5")
    }

    @Test
    @Config(qualifiers = "w700dp-h400dp-land-mdpi")
    fun landscapeAsksForTwoPagesOnAMidSizedScreen() {
        show(TwoPages.LANDSCAPE)
        waitForPage(1)
        assertEquals(bounds(0).top, bounds(1).top, 0.5f)
        assertTrue(bounds(0).right <= bounds(1).left)
        indicator("Pages 1–2 sur 5")
    }

    @Test
    @Config(qualifiers = "w700dp-h400dp-land-mdpi")
    fun autoKeepsOnePageOnAMidSizedScreen() {
        show(TwoPages.AUTO)
        waitForPage(0)
        indicator("Page 1 sur 5")
    }

    @Test
    fun aSourceThatFailsToOpenSaysSo() {
        show(opens = false)
        compose.await { compose.exists("reader_original_error") }
    }

    @Test
    fun rowsAreCountedAndFoundFromThePages() {
        assertEquals(3, pageRowCount(5, 2))
        assertEquals(5, pageRowCount(5, 1))
        assertEquals(0, pageRowCount(0, 2))
        assertEquals(2, rowOfPage(4, 2))
        assertEquals(1, rowOfPage(3, 2))
        assertEquals(2..3, pagesOfRow(1, 2, 4))
        assertEquals(4..4, pagesOfRow(2, 2, 5))
    }
}
