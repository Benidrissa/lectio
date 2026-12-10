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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.PageClip
import io.github.benidrissa.lectio.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tables: lines inside a cell, and the way back to the page a PDF table was rebuilt from. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class TableBlockTest {
    @get:Rule val compose = createComposeRule()

    private val clip = PageClip(page = 2, x = 40f, y = 80f, width = 300f, height = 120f, textSize = 10f)
    private val text = "Fruit\tPrix\nPommes\u2028rouges\t2,50\nPoires\t3"

    private object NoPages : ClipSource {
        override fun cached(clip: PageClip, widthPx: Int): Bitmap? = null

        override suspend fun ink(clip: PageClip, widthPx: Int, heightPx: Int): Bitmap? = null

        override fun cachedPicture(clip: PageClip, widthPx: Int): Bitmap? = null

        override suspend fun picture(clip: PageClip, widthPx: Int, heightPx: Int, keep: Boolean): Bitmap? = null
    }

    private fun env(onOpen: (Int) -> Unit = {}, clips: ClipSource? = NoPages) =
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

    private fun show(block: Block, onOpen: (Int) -> Unit = {}, clips: ClipSource? = NoPages) {
        val env = env(onOpen, clips)
        compose.setContent {
            MaterialTheme {
                Surface {
                    CompositionLocalProvider(LocalBlockMaxHeight provides Dp.Infinity) {
                        Column(Modifier.width(360.dp)) { BlockItem(block, env) }
                    }
                }
            }
        }
    }

    @Test
    fun aTableRebuiltFromAPageOffersItsOriginalAndOpensTheViewerOnIt() {
        val opened = ArrayList<Int>()
        show(Block(7, BlockKind.TABLE, text, listOf(0), clip = clip), { opened.add(it) })
        compose.onNodeWithTag("reader_table_original_7").assertIsDisplayed().performClick()
        compose.onNodeWithText("Voir l'original").assertIsDisplayed()
        assertEquals(listOf(7), opened)
    }

    @Test
    fun aTableWithoutClipOffersNothingAndAShowsItsCellOnTwoLines() {
        show(Block(3, BlockKind.TABLE, text, listOf(0)))
        compose.onNodeWithTag("reader_table_original_3", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Pommes\nrouges", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aRebuiltTableOffersNothingWhenTheOriginalPdfIsNotAtHand() {
        show(Block(5, BlockKind.TABLE, text, listOf(0), clip = clip), clips = null)
        compose.onNodeWithTag("reader_table_original_5", useUnmergedTree = true).assertDoesNotExist()
    }
}
