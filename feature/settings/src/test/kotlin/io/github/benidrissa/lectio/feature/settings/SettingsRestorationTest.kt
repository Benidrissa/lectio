package io.github.benidrissa.lectio.feature.settings

import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SettingsRestorationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `the page on screen and the way back survive the recreation of the screen`() {
        val graph = FakeGraph()
        val restoring = StateRestorationTester(compose)
        restoring.setContent { Provided(graph, null, ThemeMode.LIGHT) { SettingsHost() } }
        compose.waitForIdle()

        compose.onNodeWithTag(mainRowTag(SettingsPage.AI)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(pageTag(SettingsPage.AI)).assertExists()

        restoring.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag(pageTag(SettingsPage.AI)).assertExists()
        compose.onNodeWithTag(pageTag(SettingsPage.MAIN)).assertDoesNotExist()
    }

    @Test
    fun `the page asked for by the app is the one restored, not the first one again`() {
        val graph = FakeGraph()
        val restoring = StateRestorationTester(compose)
        restoring.setContent { Provided(graph, null, ThemeMode.LIGHT) { SettingsHost(start = SettingsPage.SOURCES) } }
        compose.waitForIdle()
        compose.onNodeWithTag(pageTag(SettingsPage.SOURCES)).assertExists()

        restoring.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag(pageTag(SettingsPage.SOURCES)).assertExists()
    }
}
