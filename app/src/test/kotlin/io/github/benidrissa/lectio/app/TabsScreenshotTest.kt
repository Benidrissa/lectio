package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.feed.FeedModule
import io.github.benidrissa.lectio.app.feed.FluxSwitch
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.navigation.tabTag
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The five tabs with their bottom bar, over the real screens and the fake graph, in the light, dark and sepia themes. The pictures
 * go to `build/screenshots` and are looked at, not compared.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class TabsScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(theme: ThemeMode) {
        val graph = FakeGraph()
        graph.settings.state.value = AppSettings(theme = theme)
        graph.reviews.seed(dueAt = 0)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val feed = FeedModule(FakeFeedService(), null, FluxSwitch(context))
        compose.setContent { LectioApp(graph = graph, gate = NotificationGate(context), initialTheme = theme, feed = feed) }
        compose.waitForIdle()
        for (tab in Routes.TABS) {
            compose.onNodeWithTag(tabTag(tab)).performClick()
            compose.waitForIdle()
            // The number of cards due is counted off the main thread: give it a moment before the picture.
            if (tab == Routes.REVIEWS) Thread.sleep(300).also { compose.waitForIdle() }
            compose.onRoot().saveScreenshot("tabs_${theme.name.lowercase()}_$tab")
        }
    }

    @Test
    fun `tabs in the light theme`() = shoot(ThemeMode.LIGHT)

    @Test
    fun `tabs in the dark theme`() = shoot(ThemeMode.DARK)

    @Test
    fun `tabs in the sepia theme`() = shoot(ThemeMode.SEPIA)
}
