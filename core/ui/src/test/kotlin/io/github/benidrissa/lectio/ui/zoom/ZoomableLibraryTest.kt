package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.engawapg.lib.zoomable.ZoomState
import net.engawapg.lib.zoomable.rememberZoomState
import net.engawapg.lib.zoomable.zoomable
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the viewer asks of the `zoomable` library, without the viewer around it: a zoom state that is told to go to a larger scale
 * twice in a row (the "larger" button pressed twice) really gets there.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ZoomableLibraryTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var state: ZoomState
    private lateinit var scope: CoroutineScope

    private fun show() {
        compose.setContent {
            state = rememberZoomState(maxScale = 3f, contentSize = Size(800f, 600f))
            scope = rememberCoroutineScope()
            Box(Modifier.fillMaxSize().zoomable(state)) { Box(Modifier.fillMaxSize()) }
        }
        compose.waitForIdle()
    }

    private fun goTo(target: Float) {
        compose.runOnUiThread { scope.launch { state.changeScale(target, Offset(360f, 740f)) } }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test
    fun `the scale can be raised twice in a row`() {
        show()
        goTo(1.5f)
        assertEquals(1.5f, state.scale, 0.01f)
        goTo(2.25f)
        assertEquals(2.25f, state.scale, 0.01f)
        goTo(1f)
        assertEquals(1f, state.scale, 0.01f)
    }
}
