package io.github.benidrissa.lectio.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The translation page and the display page at 100 % and 400 %, light and dark, into build/screenshots. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1500dp-xhdpi")
class TranslationScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, page: SettingsPage, graph: FakeGraph, endTag: String? = null) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { Provided(graph, null, mode) { SettingsHost(start = page) } }
        compose.settle()
        for (theme in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            mode = theme
            compose.settle()
            val suffix = theme.name.lowercase()
            compose.onRoot().saveScreenshot("${name}_$suffix")
            if (endTag != null) {
                compose.onNodeWithTag(endTag).performScrollTo()
                compose.settle()
                compose.onRoot().saveScreenshot("${name}_${suffix}_end")
            }
        }
    }

    @Test
    fun translationPageWithSomethingMissing() {
        val graph = FakeGraph()
        graph.translator.stored = 4L * 1024 * 1024
        shoot("translation_missing", SettingsPage.TRANSLATION, graph, TranslationClearTag)
    }

    @Test
    fun translationPageReady() {
        val graph = FakeGraph()
        graph.ai.set(graph.ai.status.value.copy(cloudKeySet = true, cloudConsent = true, installedModel = graph.ai.catalog.first()))
        graph.translator.stored = 4L * 1024 * 1024
        shoot("translation_ready", SettingsPage.TRANSLATION, graph, TranslationClearTag)
    }

    @Test
    fun displayAt100() {
        shoot("display_100", SettingsPage.DISPLAY, FakeGraph())
    }

    @Test
    fun displayAt400() {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(reader = ReaderSettings(fontScale = 4f))
        shoot("display_400", SettingsPage.DISPLAY, graph)
    }
}
