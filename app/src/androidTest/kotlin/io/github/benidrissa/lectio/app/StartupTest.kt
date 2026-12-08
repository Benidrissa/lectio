package io.github.benidrissa.lectio.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.navigation.tabTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The tag the Flux screen puts on its root (FluxScreenTag in feature/feed, which these on-device tests do not depend on). */
private const val FLUX_SCREEN_TAG = "flux-screen"

/** The app starts on a real device and shows Flux with its bottom bar. */
@RunWith(AndroidJUnit4::class)
class StartupTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun theAppStartsOnFlux() {
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(tabTag(Routes.FEED))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(5, Routes.TABS.size)
        for (tab in Routes.TABS) compose.onNodeWithTag(tabTag(tab)).assertIsDisplayed()
        assertTrue(compose.onAllNodes(hasText("Flux")).fetchSemanticsNodes().isNotEmpty())
        // The screen of Flux itself, whatever its state (a fresh install has nothing to ask yet).
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(FLUX_SCREEN_TAG)).fetchSemanticsNodes().isNotEmpty() }
    }
}
