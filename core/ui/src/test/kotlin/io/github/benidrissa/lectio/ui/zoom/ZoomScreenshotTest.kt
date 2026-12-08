package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Pictures of the screens, in the light and the dark theme, saved under build/screenshots to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ZoomScreenshotTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val themes = listOf("light" to ThemeMode.LIGHT, "dark" to ThemeMode.DARK)

    private fun shot(name: String) {
        compose.onRoot().saveScreenshot(name)
        assertTrue("$name.png is empty", File(System.getProperty("user.dir"), "build/screenshots/$name.png").length() > 1_000)
    }

    @Test
    fun `text size control at 100 and 400 percent`() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        var scale by mutableFloatStateOf(1f)
        compose.setContent {
            LectioTheme(mode) {
                Box(Modifier.padding(24.dp)) { TextSizeControl(scale = scale, onScale = { scale = it }, onReset = { scale = 1f }) }
            }
        }
        for ((name, theme) in themes) {
            for (value in listOf(1f, 4f)) {
                mode = theme
                scale = value
                compose.waitForIdle()
                shot("text_size_control_${name}_${(value * 100).toInt()}")
            }
        }
    }

    @Test
    fun `the reading column at 100, 200 and 400 percent`() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        var controller: ReaderZoomController? = null
        val listState = LazyListState()
        compose.setContent { ReaderHarness(harnessParagraphs(300), listState, mode = mode, onController = { controller = it }) }
        for ((name, theme) in themes) {
            mode = theme
            for (value in listOf(1f, 2f, 4f)) {
                compose.runOnUiThread { checkNotNull(controller).zoom.set(value) }
                compose.runOnIdle { listState.requestScrollToItem(3, 0) }
                compose.waitForIdle()
                shot("reading_column_${name}_${(value * 100).toInt()}")
            }
        }
    }

    @Test
    fun `the percentage badge while pinching`() {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        var controller: ReaderZoomController? = null
        compose.setContent { ReaderHarness(harnessParagraphs(300), LazyListState(), mode = mode, onController = { controller = it }) }
        for ((name, theme) in themes) {
            mode = theme
            compose.runOnUiThread {
                val zoom = checkNotNull(controller).zoom
                zoom.set(1f)
                zoom.begin(Offset(360f, 600f))
                zoom.update(1.5f, Offset(360f, 560f))
            }
            compose.waitForIdle()
            shot("zoom_badge_${name}_preview_150")
        }
        compose.runOnUiThread {
            val zoom = checkNotNull(controller).zoom
            zoom.end()
            zoom.set(3.5f)
            zoom.begin(Offset(360f, 600f))
            zoom.update(1.5f, Offset(360f, 600f))
        }
        compose.waitForIdle()
        shot("zoom_badge_dark_maximum")
    }

    @Test
    fun `the picture viewer whole, enlarged and with a long caption`() {
        val path = writePicture(folder.newFile("figure.png"), 1600, 1000).path
        var mode by mutableStateOf(ThemeMode.LIGHT)
        var caption by mutableStateOf<String?>("Figure 3. Les trois étapes de la méthode, de la lecture rapide à la révision.")
        compose.setContent { LectioTheme(mode) { PictureViewer(path, "Image", caption, onClose = {}) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(PictureViewerTags.IMAGE).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        shot("picture_viewer_light_whole")

        repeat(3) {
            compose.onNodeWithTag(PictureViewerTags.ZOOM_IN).performClick()
            compose.waitForIdle()
        }
        shot("picture_viewer_light_enlarged")

        mode = ThemeMode.DARK
        caption =
            "Figure 3. Les trois étapes de la méthode, de la lecture rapide à la révision. La première étape sert à décider si le document " +
            "mérite d'être lu en entier ; la deuxième à comprendre ; la troisième à retenir, à intervalles espacés, ce qui a été compris. " +
            "Les durées indiquées sont indicatives."
        compose.onNodeWithTag(PictureViewerTags.FIT).performClick()
        compose.waitForIdle()
        shot("picture_viewer_dark_long_caption")
    }

    @Test
    fun `the picture viewer with a transparent picture on the dark theme and with a missing file`() {
        val transparent = writePicture(folder.newFile("transparent.png"), 900, 700, transparent = true).path
        var path by mutableStateOf(transparent)
        compose.setContent { LectioTheme(ThemeMode.DARK) { PictureViewer(path, "Image", null, onClose = {}) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(PictureViewerTags.IMAGE).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        shot("picture_viewer_dark_transparent")
        path = File(folder.root, "absent.png").path
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(PictureViewerTags.ERROR).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        shot("picture_viewer_dark_missing")
    }
}
