package io.github.benidrissa.lectio.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.navigation.tabTag
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The app starts on a real device and shows the library with its bottom bar. */
@RunWith(AndroidJUnit4::class)
class StartupTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun theAppStartsOnTheLibrary() {
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(tabTag(Routes.LIBRARY))).fetchSemanticsNodes().isNotEmpty() }
        for (tab in Routes.TABS) compose.onNodeWithTag(tabTag(tab)).assertIsDisplayed()
        assertTrue(compose.onAllNodes(hasText("Bibliothèque")).fetchSemanticsNodes().isNotEmpty())
    }
}
