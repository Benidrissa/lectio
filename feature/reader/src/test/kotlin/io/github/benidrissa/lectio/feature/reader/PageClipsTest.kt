package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.CLIP_MARK
import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.asBlock
import io.github.benidrissa.lectio.model.clips
import io.github.benidrissa.lectio.model.isClipFormula
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Collections

/** Formulas that a book prints as shapes: the reader shows the piece of the original page, at the size and in the colour of its text. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class PageClipsTest {
    @get:Rule val compose = createComposeRule()

    /** A piece 40 points wide and 12 high in text of 8 points, 3 points of it under the baseline. */
    private val inlineClip = PageClip(page = 12, x = 100f, y = 200f, width = 40f, height = 12f, textSize = 8f, descent = 3f)
    private val displayClip = PageClip(page = 12, x = 150f, y = 300f, width = 200f, height = 30f, textSize = 8f)

    private val sentence = "La valeur de $CLIP_MARK reste positive. Elle ne change pas ensuite."
    private val markAt = sentence.indexOf(CLIP_MARK)
    private val paragraph =
        Block(0, BlockKind.PARAGRAPH, sentence, listOf(0, sentence.indexOf("Elle")), spans = listOf(TextSpan(markAt, markAt + CLIP_MARK.length, SpanKind.CLIP, clip = inlineClip)))
    private val formula = Block(1, BlockKind.FORMULA, "$CLIP_MARK (2.3)", listOf(0), spans = listOf(TextSpan(0, CLIP_MARK.length, SpanKind.CLIP, clip = displayClip)))

    // ---- sizes ----

    @Test
    fun aClipIsScaledSoThatTheTextPrintedAroundItHasTheSizeOfTheReadersText() {
        // Text of 8 points on the page, of 16 sp in the reader: everything is twice as large.
        val size = clipSize(inlineClip, fontSp = 16f, maxWidthSp = 300f)
        assertEquals(80f, size.width, 0.01f)
        assertEquals(24f, size.height, 0.01f)
        // What hangs under the baseline is left out of the part that stands on it.
        assertEquals(18f, size.rise, 0.01f)
    }

    @Test
    fun aClipWiderThanTheColumnIsReducedToFitItAndADisplayFormulaNoFurtherThanItCanBeRead() {
        // 200 points at twice the size would take 400 sp: the column has 300.
        val fitted = clipSize(displayClip, fontSp = 16f, maxWidthSp = 300f)
        assertEquals(300f, fitted.width, 0.01f)
        assertEquals(45f, fitted.height, 0.01f)
        // With a floor of 60 % of the natural size, a column of 150 sp gets 240: the formula then scrolls sideways.
        val floored = clipSize(displayClip, fontSp = 16f, maxWidthSp = 150f, minScale = 0.6f)
        assertEquals(240f, floored.width, 0.01f)
        assertEquals(36f, floored.height, 0.01f)
    }

    // ---- ink ----

    private fun gray(tone: Int): Int = (0xFF shl 24) or (tone shl 16) or (tone shl 8) or tone

    @Test
    fun theInkOfAPieceIsWhatDiffersFromItsPaperWhateverTheTintOfTheBoxItStandsIn() {
        // A tinted box (230) with black ink in the middle and an anti-aliased edge.
        val width = 5
        val height = 3
        val pixels = IntArray(width * height) { gray(230) }
        pixels[1 * width + 2] = gray(0)
        pixels[1 * width + 1] = gray(115)
        inkOf(pixels, width, height)
        assertEquals(0, pixels[0] ushr 24)
        assertEquals(255, pixels[1 * width + 2] ushr 24)
        val edge = pixels[1 * width + 1] ushr 24
        assertTrue("half-covered pixel: $edge", edge in 90..150)
        // Every pixel is white ink: the screen gives it the colour of its text.
        assertTrue(pixels.all { it and 0x00FFFFFF == 0x00FFFFFF })
    }

    @Test
    fun aFormulaPrintedInGreyIsAsStrongAsOneInBlackAndAFaintEdgeIsNotInk() {
        val width = 6
        val height = 3
        val pixels = IntArray(width * height) { gray(255) }
        // Grey ink (120), and the corner of a tinted box (240) that the piece happens to hold.
        pixels[1 * width + 2] = gray(120)
        pixels[1 * width + 4] = gray(240)
        inkOf(pixels, width, height)
        assertEquals(255, pixels[1 * width + 2] ushr 24)
        assertEquals(0, pixels[1 * width + 4] ushr 24)
    }

    @Test
    fun aPieceWithNothingThatStandsOutIsEmpty() {
        val pixels = IntArray(12) { gray(250 - it) }
        inkOf(pixels, 4, 3)
        assertTrue(pixels.all { it == 0 })
    }

    // ---- text ----

    @Test
    fun theSignOfAClipBecomesInlineContentUnderTheSameCharacters() {
        val palette = BlockPalette(Color.Gray, Color.Yellow, Color.Cyan, Color.Red, Color.Blue, Color.Blue, Color.LightGray)
        val text = buildBlockText(paragraph, BlockOverlay(), palette, null)
        // The text keeps every character: the offsets of sentences, marks and matches mean what they meant.
        assertEquals(sentence, text.text)
        val inline = text.getStringAnnotations("androidx.compose.foundation.text.inlineContent", 0, text.length).single()
        assertEquals(markAt, inline.start)
        assertEquals(markAt + CLIP_MARK.length, inline.end)
        assertEquals(clipId(paragraph.clips.single()), inline.item)
    }

    @Test
    fun aTranslationKeepsTheClipsWhereItsSignsStandAndNoneWhenTheyDoNotAgree() {
        val english = "The value of $CLIP_MARK stays positive. It does not change afterwards."
        val kept = TranslatedBlock(0, english, listOf(0, english.indexOf("It ")), listOf(0, 1)).asBlock(paragraph)
        val span = kept.clips.single()
        assertEquals(CLIP_MARK, kept.text.substring(span.start, span.end))
        assertEquals(inlineClip, span.clip)
        val lost = TranslatedBlock(0, "The value stays positive. It does not change afterwards.", listOf(0, 26), listOf(0, 1)).asBlock(paragraph)
        assertTrue(lost.clips.isEmpty())
        val doubled = TranslatedBlock(0, "The value $CLIP_MARK of $CLIP_MARK stays.", listOf(0), listOf(0)).asBlock(paragraph)
        assertTrue(doubled.clips.isEmpty())
    }

    @Test
    fun aFormulaThatIsOnePieceOfThePageIsToldFromOneWrittenAsText() {
        assertTrue(formula.isClipFormula)
        assertFalse(Block(2, BlockKind.FORMULA, "E = mc²", listOf(0)).isClipFormula)
        assertFalse(paragraph.isClipFormula)
    }

    // ---- screen ----

    private class Asked(val clip: PageClip, val widthPx: Int, val heightPx: Int)

    private class FakeClips : ClipSource {
        val asked: MutableList<Asked> = Collections.synchronizedList(ArrayList())

        override fun cached(clip: PageClip, widthPx: Int): Bitmap? = null

        override suspend fun ink(clip: PageClip, widthPx: Int, heightPx: Int): Bitmap? {
            asked.add(Asked(clip, widthPx, heightPx))
            return Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        }

        override fun cachedPicture(clip: PageClip, widthPx: Int): Bitmap? = null

        override suspend fun picture(clip: PageClip, widthPx: Int, heightPx: Int, keep: Boolean): Bitmap? = null
    }

    private fun env(clips: ClipSource?) =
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
            clips = clips,
        )

    private fun show(clips: ClipSource?) {
        val env = env(clips)
        compose.setContent {
            MaterialTheme {
                Surface {
                    Column(Modifier.width(360.dp)) {
                        BlockItem(paragraph, env)
                        BlockItem(formula, env)
                    }
                }
            }
        }
    }

    @Test
    fun theReaderShowsThePiecesOfThePageInTheSentenceAndOnALineOfTheirOwn() {
        val clips = FakeClips()
        show(clips)
        compose.await { clips.asked.size >= 2 }
        compose.onNodeWithTag("reader_clip_0_$markAt").assertExists()
        compose.onNodeWithTag("reader_formula_1").assertExists()
        // The paragraph still reads as its text, sign included, for search, the voice and a screen reader.
        assertEquals(sentence, compose.paragraph("La valeur de").styledText().text)

        val inline = clips.asked.first { it.clip == inlineClip }
        val display = clips.asked.first { it.clip == displayClip }
        // Each piece is asked for at the shape it has on the page.
        assertEquals(40f / 12f, inline.widthPx.toFloat() / inline.heightPx, 0.2f)
        assertEquals(200f / 30f, display.widthPx.toFloat() / display.heightPx, 0.3f)
        // The text of the reader is about twice the 8 points of the page: the pieces follow, and the wide one stays in its column.
        assertTrue("inline ${inline.widthPx}", inline.widthPx > 2 * 40)
        val column = (360 - 32) * 2
        assertTrue("display ${display.widthPx}", display.widthPx in (column / 2)..column)
        // The number of the equation stays readable beside it.
        compose.onNodeWithTag("reader_formula_1").assertExists()
        assertTrue(compose.onNode(androidx.compose.ui.test.hasText("(2.3)")).fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Text))
    }

    @Test
    fun withoutTheOriginalFileTheTextStaysWithAFrameWhereEachPieceBelongs() {
        show(null)
        compose.waitForIdle()
        compose.onNodeWithTag("reader_clip_0_$markAt").assertExists()
        compose.onNodeWithTag("reader_formula_1").assertExists()
        assertEquals(sentence, compose.paragraph("La valeur de").styledText().text)
    }
}
