package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.model.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class BlockTextTest {
    @get:Rule val folder = TemporaryFolder()

    private val palette =
        BlockPalette(
            dimmed = Color(0x11111111),
            spoken = Color(0xFFFFF0A8),
            answerPassage = Color(0xFFD6ECFF),
            match = Color(0x66FFAA00),
            currentMatch = Color(0x880077AA),
            link = Color(0xFF1F5E7A),
            codeBackground = Color(0x33888888),
            codeKeyword = Color(0xFF0000AA),
            codeString = Color(0xFF00AA00),
            codeComment = Color(0xFF777777),
            codeNumber = Color(0xFFAA5500),
        )

    // 0         1         2
    // 0123456789012345678901234
    // Le survol aide. Voir ici.
    private val block =
        Block(
            index = 3,
            kind = BlockKind.PARAGRAPH,
            text = "Le survol aide. Voir ici.",
            sentenceStarts = listOf(0, 16),
            spans =
                listOf(
                    TextSpan(3, 9, SpanKind.BOLD),
                    TextSpan(10, 15, SpanKind.ITALIC),
                    TextSpan(16, 20, SpanKind.LINK, "https://exemple.org"),
                    TextSpan(21, 24, SpanKind.LINK, "chapitre2.xhtml#n3"),
                    TextSpan(0, 2, SpanKind.SUPERSCRIPT),
                    TextSpan(2, 3, SpanKind.SUBSCRIPT),
                    TextSpan(99, 120, SpanKind.BOLD),
                    TextSpan(5, 5, SpanKind.BOLD),
                ),
        )

    @Test
    fun inlineFormattingBecomesStylesAndOnlyWebLinksBecomeLinks() {
        val text = buildBlockText(block, BlockOverlay(), palette, null)
        assertEquals(block.text, text.text)
        assertTrue(text.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start == 3 && it.end == 9 })
        assertTrue(text.spanStyles.any { it.item.fontStyle == FontStyle.Italic && it.start == 10 && it.end == 15 })
        assertTrue(text.spanStyles.any { it.item.baselineShift == BaselineShift.Superscript })
        assertTrue(text.spanStyles.any { it.item.baselineShift == BaselineShift.Subscript })
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(1, links.size)
        assertEquals("https://exemple.org", (links.single().item as LinkAnnotation.Url).url)
        assertEquals(16, links.single().start)
    }

    @Test
    fun spansOutsideTheTextOrEmptyAreIgnoredWithoutFailing() {
        val text = buildBlockText(block, BlockOverlay(), palette, null)
        assertTrue(text.spanStyles.none { it.start >= it.end })
        assertTrue(text.spanStyles.all { it.end <= block.text.length })
    }

    @Test
    fun skimDimmingCoversTheRestAfterTheFirstSentenceOnly() {
        val text = buildBlockText(block, BlockOverlay(dimFrom = 16), palette, null)
        val dimmed = text.spanStyles.filter { it.item.color == palette.dimmed }
        assertEquals(1, dimmed.size)
        assertEquals(16, dimmed.single().start)
        assertEquals(block.text.length, dimmed.single().end)
    }

    @Test
    fun aSentenceChosenInTheMiddleIsHeavierAndKeptOutOfTheDimmingAroundIt() {
        // 0         1         2         3
        // 0123456789012345678901234567890123456789
        // Voyons cela. Le survol aide. Voir ici.
        val three = Block(index = 4, kind = BlockKind.PARAGRAPH, text = "Voyons cela. Le survol aide. Voir ici.", sentenceStarts = listOf(0, 13, 29))
        val chosen = TextRange(13, 28)
        val text = buildBlockText(three, BlockOverlay(dimFrom = 0, kept = listOf(chosen), emphasis = listOf(chosen)), palette, null)
        val heavy = text.spanStyles.single { it.item.fontWeight == SKIM_EMPHASIS_WEIGHT }
        assertEquals(13 to 28, heavy.start to heavy.end)
        // Dimmed before and after, and nowhere inside the chosen sentence.
        val dimmed = text.spanStyles.filter { it.item.color == palette.dimmed }.map { it.start to it.end }
        assertEquals(listOf(0 to 13, 28 to three.text.length), dimmed)

        // Two chosen sentences, given in the order the model named them: each is kept, the text between them is dimmed.
        val two = listOf(TextRange(29, 38), TextRange(0, 12))
        val both = buildBlockText(three, BlockOverlay(dimFrom = 0, kept = two, emphasis = two), palette, null)
        assertEquals(listOf(12 to 29), both.spanStyles.filter { it.item.color == palette.dimmed }.map { it.start to it.end })
        assertEquals(2, both.spanStyles.count { it.item.fontWeight == SKIM_EMPHASIS_WEIGHT })
        // A range that reaches past the text is cut to it, and nothing is drawn backwards.
        val odd = buildBlockText(three, BlockOverlay(dimFrom = 0, kept = listOf(TextRange(30, 500))), palette, null)
        assertEquals(listOf(0 to 30), odd.spanStyles.filter { it.item.color == palette.dimmed }.map { it.start to it.end })
    }

    @Test
    fun theSentencePutForwardBySkimIsHeavierAndTheRestIsDimmed() {
        val text = buildBlockText(block, BlockOverlay(dimFrom = 16, emphasis = listOf(TextRange(0, 15))), palette, null)
        val heavy = text.spanStyles.single { it.item.fontWeight == SKIM_EMPHASIS_WEIGHT }
        assertEquals(0, heavy.start)
        assertEquals(15, heavy.end)
        // The two never overlap: what is put forward keeps the colour of the text.
        val dimmed = text.spanStyles.single { it.item.color == palette.dimmed }
        assertTrue(dimmed.start >= heavy.end)
        assertTrue(buildBlockText(block, BlockOverlay(), palette, null).spanStyles.none { it.item.fontWeight == SKIM_EMPHASIS_WEIGHT })
    }

    @Test
    fun aListingIsColouredAndOrdinaryTextIsNot() {
        val source = "def carre(x):\n    # au carré\n    return x * 2  + len(\"ab\")"
        val code = Block(index = 0, kind = BlockKind.CODE, text = source, sentenceStarts = listOf(0))
        val text = buildBlockText(code, BlockOverlay(), palette, null)
        assertEquals(source, text.text)
        fun coloured(color: Color) = text.spanStyles.filter { it.item.color == color }.map { source.substring(it.start, it.end) }
        assertEquals(listOf("def", "return"), coloured(palette.codeKeyword))
        assertEquals(listOf("# au carré"), coloured(palette.codeComment))
        assertEquals(listOf("\"ab\""), coloured(palette.codeString))
        assertEquals(listOf("2"), coloured(palette.codeNumber))
        // The same words in a paragraph are only words.
        val prose = buildBlockText(code.copy(kind = BlockKind.PARAGRAPH), BlockOverlay(), palette, null)
        assertTrue(prose.spanStyles.isEmpty())
    }

    @Test
    fun aWholeBlockCanBeDimmedAndNothingIsDimmedByDefault() {
        val whole = buildBlockText(block, BlockOverlay(dimFrom = 0), palette, null)
        assertEquals(0, whole.spanStyles.single { it.item.color == palette.dimmed }.start)
        val none = buildBlockText(block, BlockOverlay(), palette, null)
        assertTrue(none.spanStyles.none { it.item.color == palette.dimmed })
    }

    @Test
    fun overlaysAreLaidOverTheTextInOrderOfImportance() {
        val overlay =
            BlockOverlay(
                passages = listOf(TextRange(0, 15)),
                spoken = TextRange(0, 15),
                matches = listOf(TextRange(3, 9)),
                currentMatch = TextRange(3, 9),
            )
        val text = buildBlockText(block, overlay, palette, null)
        val backgrounds = text.spanStyles.filter { it.item.background != Color.Unspecified }.map { it.item.background }
        // Later styles win where they overlap, so the order of addition is the order of importance.
        assertEquals(listOf(palette.answerPassage, palette.spoken, palette.match, palette.currentMatch), backgrounds)
    }

    @Test
    fun overlayRangesBeyondTheTextAreClamped() {
        val text = buildBlockText(block, BlockOverlay(spoken = TextRange(10, 500), passages = listOf(TextRange(40, 50))), palette, null)
        assertTrue(text.spanStyles.all { it.end <= block.text.length })
        assertTrue(text.spanStyles.none { it.item.background == palette.answerPassage })
    }

    @Test
    fun spokenRangeIsTheSentenceWithoutItsSurroundingSpaces() {
        assertEquals(TextRange(0, 15), spokenRange(block, 0))
        assertEquals(TextRange(16, 25), spokenRange(block, 1))
        assertEquals(TextRange(0, 25), spokenRange(block, -1))
        assertEquals(TextRange(0, 25), spokenRange(block, 9))
    }

    @Test
    fun pictureIsReducedByPowersOfTwoButNeverBelowTheScreenWidth() {
        assertEquals(1, sampleSizeFor(1000, 800, 1080))
        assertEquals(2, sampleSizeFor(4000, 3000, 1080))
        assertEquals(1, sampleSizeFor(1500, 1000, 1080))
        // A huge picture is also bounded in pixels.
        assertTrue(sampleSizeFor(20000, 20000, 1080) >= 8)
        assertEquals(1, sampleSizeFor(0, 0, 1080))
    }

    @Test
    fun aPictureIsDecodedAtAboutTheScreenWidth() {
        val file = File(folder.root, "figure.png")
        val source = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.RED) }
        file.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val decoded = decodeSampledBitmap(file.path, 200)
        assertNotNull(decoded)
        assertEquals(200, decoded?.width)
        assertEquals(100, decoded?.height)
    }

    @Test
    fun aMissingOrBrokenPictureGivesNullInsteadOfFailing() {
        assertNull(decodeSampledBitmap(File(folder.root, "absent.png").path, 200))
        val broken = folder.newFile("broken.png").apply { writeText("ceci n'est pas une image") }
        assertNull(decodeSampledBitmap(broken.path, 200))
    }
}
