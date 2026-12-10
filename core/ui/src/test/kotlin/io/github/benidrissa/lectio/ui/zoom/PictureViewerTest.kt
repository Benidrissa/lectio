package io.github.benidrissa.lectio.ui.zoom

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import androidx.compose.ui.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class PictureViewerTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private var closed = 0

    private fun picture(width: Int = 800, height: Int = 600): String = writePicture(folder.newFile("figure.png"), width, height).path

    private fun show(path: String, caption: String? = "Figure 3. Les trois étapes de la méthode.", release: (Bitmap) -> Unit = {}) {
        compose.setContent {
            LectioTheme(ThemeMode.LIGHT) {
                PictureViewerContent(path, "Image", caption, onClose = { closed++ }, modifier = Modifier, release = release) { width -> decodePictureForViewer(path, width) }
            }
        }
    }

    private fun awaitPicture() {
        compose.waitUntil(timeoutMillis = 15_000) { compose.onAllNodesWithTag(PictureViewerTags.IMAGE).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun awaitError() {
        compose.waitUntil(timeoutMillis = 15_000) { compose.onAllNodesWithTag(PictureViewerTags.ERROR).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun stateOf(tag: String): String? = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    /** Presses a button and lets the animation it starts run to its end. */
    private fun press(tag: String) {
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun percent(n: Int) = "Image agrandie à $n %"

    @Test
    fun `the picture is shown with its caption and a hint`() {
        show(picture())
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.IMAGE).assertIsDisplayed()
        compose.onNodeWithText("Figure 3. Les trois étapes de la méthode.").assertIsDisplayed()
        compose.onNodeWithText("Pincez l'image ou touchez-la deux fois pour l'agrandir.").assertIsDisplayed()
        compose.onNodeWithText("Image").assertIsDisplayed() // the title in the bar
        assertNull("not enlarged: no state", stateOf(PictureViewerTags.IMAGE))
        val description = compose.onNodeWithTag(PictureViewerTags.IMAGE).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
        assertEquals(listOf("Figure 3. Les trois étapes de la méthode."), description)
    }

    @Test
    fun `without a caption the title describes the picture and no caption strip is made`() {
        show(picture(), caption = null)
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.CAPTION).assertDoesNotExist()
        val description = compose.onNodeWithTag(PictureViewerTags.IMAGE).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
        assertEquals(listOf("Image"), description)
    }

    @Test
    fun `the close button closes`() {
        show(picture())
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.CLOSE).performClick()
        assertEquals(1, closed)
    }

    @Test
    fun `the buttons are at least 48 dp and have names`() {
        show(picture())
        awaitPicture()
        for (tag in listOf(PictureViewerTags.CLOSE, PictureViewerTags.ZOOM_IN, PictureViewerTags.ZOOM_OUT, PictureViewerTags.FIT)) {
            compose.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        for (name in listOf("Fermer l'image", "Agrandir", "Réduire", "Image entière")) {
            compose.onNodeWithContentDescription(name).assertExists()
        }
    }

    @Test
    fun `the buttons zoom in, out and back to the whole picture`() {
        show(picture())
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.ZOOM_OUT).assertIsNotEnabled()
        compose.onNodeWithTag(PictureViewerTags.FIT).assertIsNotEnabled()
        compose.onNodeWithTag(PictureViewerTags.ZOOM_IN).assertIsEnabled()

        press(PictureViewerTags.ZOOM_IN)
        assertEquals(percent(150), stateOf(PictureViewerTags.IMAGE))
        compose.onNodeWithTag(PictureViewerTags.ZOOM_OUT).assertIsEnabled()
        compose.onNodeWithTag(PictureViewerTags.FIT).assertIsEnabled()

        press(PictureViewerTags.ZOOM_IN)
        assertEquals(percent(225), stateOf(PictureViewerTags.IMAGE))

        press(PictureViewerTags.ZOOM_OUT)
        assertEquals(percent(150), stateOf(PictureViewerTags.IMAGE))

        press(PictureViewerTags.ZOOM_IN)
        press(PictureViewerTags.FIT)
        assertNull(stateOf(PictureViewerTags.IMAGE))
        compose.onNodeWithTag(PictureViewerTags.FIT).assertIsNotEnabled()
        compose.onNodeWithText("Pincez l'image ou touchez-la deux fois pour l'agrandir.").assertIsDisplayed()
    }

    @Test
    fun `an enlarged picture does not take the touches meant for the buttons of the bar`() {
        show(picture())
        awaitPicture()
        // 150 %, 225 %, 300 %: the enlarged picture is bigger than its area, and the area is clipped, or it would cover the bar.
        repeat(3) { press(PictureViewerTags.ZOOM_IN) }
        assertEquals(percent(300), stateOf(PictureViewerTags.IMAGE))
        press(PictureViewerTags.ZOOM_OUT)
        assertEquals(percent(200), stateOf(PictureViewerTags.IMAGE))
        compose.onNodeWithTag(PictureViewerTags.CLOSE).performClick()
        assertEquals("the close button answers", 1, closed)
    }

    @Test
    fun `the zoom in button stops at the maximum`() {
        show(picture(400, 300))
        awaitPicture()
        repeat(12) {
            if (compose.onNodeWithTag(PictureViewerTags.ZOOM_IN).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null) {
                press(PictureViewerTags.ZOOM_IN)
            }
        }
        compose.onNodeWithTag(PictureViewerTags.ZOOM_IN).assertIsNotEnabled()
        val state = stateOf(PictureViewerTags.IMAGE)
        assertNotNull(state)
        // A small picture can still be looked at closely: at least 300 %; no more than 800 %.
        val shown = Regex("\\d+").find(state.orEmpty())?.value?.toInt() ?: 0
        assertTrue("maximum shown as $state", shown in 300..800)
    }

    @Test
    fun `a double tap zooms in and a second one comes back to the whole picture`() {
        show(picture())
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.IMAGE).performTouchInput { doubleClick(center) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val zoomed = stateOf(PictureViewerTags.IMAGE)
        assertNotNull("a double tap zoomed in", zoomed)
        compose.onNodeWithTag(PictureViewerTags.IMAGE).performTouchInput { doubleClick(center) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertNull("and the second one came back", stateOf(PictureViewerTags.IMAGE))
    }

    @Test
    fun `a pinch enlarges the picture`() {
        show(picture())
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.IMAGE).performTouchInput {
            val c = center
            pinch(c + Offset(-40f, 0f), c + Offset(-200f, 0f), c + Offset(40f, 0f), c + Offset(200f, 0f), durationMillis = 400)
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val state = stateOf(PictureViewerTags.IMAGE)
        assertNotNull("a pinch zoomed in", state)
    }

    @Test
    fun `a missing file gives a quiet message and the bar still works`() {
        show(File(folder.root, "absent.png").path)
        awaitError()
        compose.onNodeWithText("Cette image ne peut pas être affichée en grand.").assertIsDisplayed()
        compose.onNodeWithTag(PictureViewerTags.ZOOM_IN).assertIsNotEnabled()
        compose.onNodeWithTag(PictureViewerTags.ZOOM_OUT).assertIsNotEnabled()
        compose.onNodeWithTag(PictureViewerTags.FIT).assertIsNotEnabled()
        compose.onNodeWithTag(PictureViewerTags.CLOSE).performClick()
        assertEquals(1, closed)
    }

    @Test
    fun `a file that is not a picture gives the same message`() {
        val broken = folder.newFile("broken.png").apply { writeText("this is not a picture") }
        show(broken.path)
        awaitError()
        compose.onNodeWithText("Cette image ne peut pas être affichée en grand.").assertIsDisplayed()
    }

    @Test
    fun `a picture with transparency is shown too`() {
        val file = writePicture(folder.newFile("transparent.png"), 500, 500, transparent = true)
        show(file.path)
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.IMAGE).assertIsDisplayed()
    }

    @Test
    fun `the bitmap is decoded within the size rules and freed when the viewer goes`() {
        val released = mutableListOf<Bitmap>()
        var visible by mutableStateOf(true)
        val path = picture(1200, 800)
        compose.setContent {
            LectioTheme(ThemeMode.LIGHT) {
                if (visible) PictureViewerContent(path, "Image", null, onClose = {}, modifier = Modifier, release = { released += it }) { width -> decodePictureForViewer(path, width) }
            }
        }
        awaitPicture()
        assertTrue("nothing is freed while the picture is shown", released.isEmpty())
        visible = false
        compose.waitForIdle()
        assertEquals(1, released.size)
        val bitmap = released.single()
        // 1200 px is less than twice the width of the view: read whole, as the rules say.
        assertEquals(1200, bitmap.width)
        assertEquals(800, bitmap.height)
        assertTrue(bitmap.width.toLong() * bitmap.height <= PictureLimits.MAX_PIXELS)
    }

    @Test
    fun `a picture made by a loader is shown with the width of the view and freed when the viewer goes`() {
        val released = mutableListOf<Bitmap>()
        val widths = mutableListOf<Int>()
        var visible by mutableStateOf(true)
        compose.setContent {
            LectioTheme(ThemeMode.LIGHT) {
                if (visible) {
                    PictureViewerContent("figure-1", "Image", "Légende", onClose = {}, modifier = Modifier, release = { released += it }) { width ->
                        widths += width
                        Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
                    }
                }
            }
        }
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.IMAGE).assertIsDisplayed()
        assertTrue("the loader is told the width of the view", widths.isNotEmpty() && widths.all { it > 0 })
        assertTrue(released.isEmpty())
        visible = false
        compose.waitForIdle()
        assertEquals(1, released.size)
        assertEquals(600, released.single().width)
    }

    @Test
    fun `a loader that has nothing to show gives the quiet message`() {
        compose.setContent {
            LectioTheme(ThemeMode.LIGHT) {
                PictureViewer("figure-2", "Image", null, onClose = {}) { null }
            }
        }
        awaitError()
        compose.onNodeWithTag(PictureViewerTags.ERROR).assertIsDisplayed()
    }

    @Test
    fun `a bitmap handed to releaseBitmapLater is freed a little later and not before`() {
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        releaseBitmapLater(bitmap)
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        assertFalse(bitmap.isRecycled)
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        assertTrue(bitmap.isRecycled)
    }

    @Test
    fun `the system back closes the viewer without the screen that shows it doing anything`() {
        val path = picture()
        var dispatcher: OnBackPressedDispatcher? = null
        compose.setContent {
            LectioTheme(ThemeMode.LIGHT) {
                dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                PictureViewer(path, "Image", "Légende", onClose = { closed++ })
            }
        }
        awaitPicture()
        compose.runOnUiThread { checkNotNull(dispatcher).onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun `touches on the viewer never reach what it covers`() {
        val path = picture()
        var under = 0
        compose.setContent {
            LectioTheme(ThemeMode.LIGHT) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().clickable { under++ })
                    PictureViewer(path, "Image", "Légende de la figure.", onClose = { closed++ })
                }
            }
        }
        awaitPicture()
        compose.onNodeWithTag(PictureViewerTags.CAPTION).performClick()
        compose.onNodeWithTag(PictureViewerTags.IMAGE).performClick()
        compose.onNodeWithText("Image").performClick() // the title in the bar
        compose.waitForIdle()
        assertEquals("a touch went through the viewer to the reader under it", 0, under)
    }

    @Test
    fun `another picture starts at the whole picture, not at the zoom of the one before`() {
        val first = picture()
        val second = writePicture(folder.newFile("second.png"), 600, 800).path
        var path by mutableStateOf(first)
        compose.setContent { LectioTheme(ThemeMode.LIGHT) { PictureViewer(path, "Image", null, onClose = { closed++ }) } }
        awaitPicture()
        press(PictureViewerTags.ZOOM_IN)
        assertNotNull(stateOf(PictureViewerTags.IMAGE))
        compose.runOnUiThread { path = second }
        compose.waitForIdle()
        awaitPicture()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertNull("the second picture is shown whole", stateOf(PictureViewerTags.IMAGE))
    }
}
