package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.isPageFigure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Collections

/** The figures of a PDF: a piece of the original page in its own colours, with the size the page gives it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class PageFigureTest {
    @get:Rule val compose = createComposeRule()

    /** Text of 10 points on the page; reader text of 16 dp or so: a scale of about 1.6. */
    private val small = PageClip(page = 4, x = 50f, y = 100f, width = 100f, height = 60f, textSize = 10f)
    private val wide = PageClip(page = 4, x = 50f, y = 100f, width = 300f, height = 100f, textSize = 10f)
    private val tall = PageClip(page = 4, x = 50f, y = 100f, width = 200f, height = 600f, textSize = 10f)
    private fun figure(clip: PageClip, index: Int = 0) = Block(index, BlockKind.IMAGE, "", listOf(0), clip = clip)

    // ---- size ----

    @Test
    fun aFigureIsDrawnAtTheScaleThatMakesItsTextTheSizeOfTheReadersText() {
        val size = figureSize(small, columnDp = 328f, fontDp = 20f, maxHeightDp = 500f)
        assertEquals(200f, size.widthDp, 0.01f)
        assertEquals(120f, size.heightDp, 0.01f)
    }

    @Test
    fun aFigureNearlyAsWideAsTheColumnTakesAllOfIt() {
        // 100 points at 2.7 is 270 dp: 82 % of 328, so it stays as it is; at 2.9 it is 290, 88 %: the whole column.
        assertEquals(270f, figureSize(small, 328f, 27f, 500f).widthDp, 0.01f)
        val full = figureSize(small, 328f, 29f, 500f)
        assertEquals(328f, full.widthDp, 0.01f)
        assertEquals(60f * 3.28f, full.heightDp, 0.01f)
    }

    @Test
    fun aFigureWiderThanTheColumnIsReducedToIt() {
        val size = figureSize(wide, columnDp = 328f, fontDp = 20f, maxHeightDp = 500f)
        assertEquals(328f, size.widthDp, 0.01f)
        assertEquals(100f * 328f / 300f, size.heightDp, 0.01f)
    }

    @Test
    fun aFigureHigherThanThePageIsReducedWithItsWidth() {
        val size = figureSize(tall, columnDp = 328f, fontDp = 20f, maxHeightDp = 300f)
        assertEquals(300f, size.heightDp, 0.01f)
        assertEquals(100f, size.widthDp, 0.01f)
    }

    @Test
    fun theTextSizeOfThePageIsKeptWithinReasonableBounds() {
        val tiny = small.copy(textSize = 0.5f)
        // Taken as 4 points: a scale of 5, not of 40.
        assertEquals(500f, figureSize(tiny, columnDp = 1000f, fontDp = 20f, maxHeightDp = 1000f).widthDp, 0.01f)
    }

    @Test
    fun theViewerAsksForTwiceTheWidthOfItsAreaWithinTheLimit() {
        val (width, height) = viewerPixels(wide, 1000)
        assertEquals(2000, width)
        assertEquals(667, height)
        val (w, h) = viewerPixels(wide, 6000)
        assertTrue(w.toLong() * h <= 12_100_000L)
        assertEquals(3f, w.toFloat() / h, 0.05f)
    }

    @Test
    fun aFigureIsDrawnFromNoMoreThanAboutFourMillionPixels() {
        val (w, h) = figurePixels(4000, 3000)
        assertTrue(w.toLong() * h <= 4_050_000L)
        assertEquals(4f / 3f, w.toFloat() / h, 0.01f)
        assertEquals(800 to 600, figurePixels(800, 600))
    }

    // ---- caption ----

    @Test
    fun theCaptionOfAFigureIsTheOneThatFollowsItOtherwiseTheOneBeforeIt() {
        val caption = { index: Int, text: String -> Block(index, BlockKind.CAPTION, text, listOf(0)) }
        val picture = figure(small, 1)
        assertEquals("Après", pictureCaption(listOf(caption(0, "Avant"), picture, caption(2, "Après")), picture))
        assertEquals("Avant", pictureCaption(listOf(caption(0, "Avant"), picture, Block(2, BlockKind.PARAGRAPH, "Texte", listOf(0))), picture))
        assertNull(pictureCaption(listOf(Block(0, BlockKind.PARAGRAPH, "Texte", listOf(0)), picture), picture))
    }

    @Test
    fun aFigureNeverBorrowsTheCaptionOfItsNeighbour() {
        val caption = { index: Int, text: String -> Block(index, BlockKind.CAPTION, text, listOf(0)) }
        // Captions under the figures: the second figure has none, and does not take the first one's.
        val first = figure(small, 0)
        val second = figure(small, 2)
        val below = listOf(first, caption(1, "Première"), second)
        assertEquals("Première", pictureCaption(below, first))
        assertNull(pictureCaption(below, second))
        // Captions over the figures: each figure takes the one before it, not the next figure's.
        val a = figure(small, 1)
        val b = figure(small, 3)
        val above = listOf(caption(0, "Une"), a, caption(2, "Deux"), b)
        assertEquals("Une", pictureCaption(above, a))
        assertEquals("Deux", pictureCaption(above, b))
    }

    // ---- screen ----

    private class Asked(val clip: PageClip, val widthPx: Int, val heightPx: Int, val keep: Boolean)

    private class FakeFigures(private val draws: Boolean = true) : ClipSource {
        val asked: MutableList<Asked> = Collections.synchronizedList(ArrayList())
        val inkAsked: MutableList<PageClip> = Collections.synchronizedList(ArrayList())

        override fun cached(clip: PageClip, widthPx: Int): Bitmap? = null

        override suspend fun ink(clip: PageClip, widthPx: Int, heightPx: Int): Bitmap? {
            inkAsked.add(clip)
            return null
        }

        override fun cachedPicture(clip: PageClip, widthPx: Int): Bitmap? = null

        override suspend fun picture(clip: PageClip, widthPx: Int, heightPx: Int, keep: Boolean): Bitmap? {
            asked.add(Asked(clip, widthPx, heightPx, keep))
            return if (draws) Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888) else null
        }
    }

    private fun env(clips: ClipSource?, onOpen: (Int) -> Unit = {}) =
        BlockEnv(
            style = buildReaderStyle(ReaderSettings(), "fr"),
            palette = BlockPalette(Color.Gray, Color.Yellow, Color.Cyan, Color.Red, Color.Blue, Color.Blue, Color.LightGray),
            skim = false,
            skeleton = null,
            revealed = emptySet(),
            marks = emptyMap(),
            spoken = null,
            audioActive = false,
            follow = false,
            followToken = 0,
            search = null,
            topMarginPx = 0f,
            bottomMarginPx = 0f,
            linkListener = LinkInteractionListener { },
            imagePath = { it },
            isOnScreen = { true },
            onToggleReveal = {},
            onSeek = { _, _ -> },
            onShowMarks = {},
            onDwell = {},
            onOpenImage = onOpen,
            clips = clips,
        )

    private fun show(block: Block, clips: ClipSource?, onOpen: (Int) -> Unit = {}, maxHeight: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Infinity) {
        val env = env(clips, onOpen)
        compose.setContent {
            MaterialTheme {
                Surface {
                    CompositionLocalProvider(LocalBlockMaxHeight provides maxHeight) {
                        Column(Modifier.width(360.dp)) { BlockItem(block, env) }
                    }
                }
            }
        }
    }

    @Test
    fun aFigureAsksTheSourceForAColourPictureOfTheSizeItTakesOnScreenAndNeverForInk() {
        val clips = FakeFigures()
        val block = figure(wide)
        assertTrue(block.isPageFigure)
        show(block, clips)
        compose.await { clips.asked.isNotEmpty() }
        compose.waitForIdle()
        val asked = clips.asked.first()
        assertEquals(wide, asked.clip)
        assertTrue(asked.keep)
        // The column of 360 dp less its margins is narrower than the figure at the reader's scale: it takes the column, at xhdpi.
        assertTrue("width ${asked.widthPx}", asked.widthPx in 560..720)
        assertEquals(3f, asked.widthPx.toFloat() / asked.heightPx, 0.05f)
        assertTrue(clips.inkAsked.isEmpty())
        compose.onNodeWithTag("reader_image_0").assertIsDisplayed()
    }

    @Test
    fun withoutTheOriginalFileAFigureShowsTheMissingPictureAndDoesNotCrash() {
        show(figure(small), null)
        compose.waitForIdle()
        compose.onNodeWithText("Image indisponible").assertExists()
        assertFalse(compose.exists("reader_image_open_0"))
    }

    @Test
    fun aFigureThatCannotBeDrawnShowsTheMissingPicture() {
        val clips = FakeFigures(draws = false)
        show(figure(small), clips)
        compose.await { clips.asked.isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithText("Image indisponible").assertExists()
    }

    @Test
    fun theButtonOverALargeFigureOpensTheViewerOnItsBlock() {
        val opened = mutableListOf<Int>()
        val clips = FakeFigures()
        show(figure(PageClip(page = 4, x = 0f, y = 0f, width = 200f, height = 150f, textSize = 10f), index = 7), clips, onOpen = { opened += it })
        compose.await { compose.exists("reader_image_open_7") }
        compose.onNodeWithTag("reader_image_open_7").performClick()
        assertEquals(listOf(7), opened)
    }

    @Test
    fun aFigureThatIsTooSmallForTheButtonHasNone() {
        val dot = PageClip(page = 1, x = 0f, y = 0f, width = 20f, height = 20f, textSize = 10f)
        show(figure(dot), FakeFigures())
        compose.waitForIdle()
        compose.onNodeWithTag("reader_image_0").assertExists()
        assertFalse(compose.exists("reader_image_open_0"))
    }

    @Test
    fun aFigureFitsTheHeightOfAPageOfASpread() {
        val clips = FakeFigures()
        show(figure(tall), clips, maxHeight = 400.dp)
        compose.await { clips.asked.isNotEmpty() }
        compose.waitForIdle()
        val height = compose.onNodeWithTag("reader_image_0").fetchSemanticsNode().size.height
        // 400 dp less the padding above and below, at xhdpi (2 px per dp).
        assertTrue("height $height", height <= (400 - 16) * 2)
    }
}
