package io.github.benidrissa.lectio.feature.feed

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w410dp-h900dp-xhdpi")
class FeedTheFluxTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private var fed = 0
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    /** The composable on a feeder that works at once, so that a tap and its effect are in the same frame. */
    private fun show() {
        val feeder = FluxFeeder(graph.documents, { graph.questions }, Dispatchers.Unconfined)
        feeder.refresh()
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.DARK) { FeedTheFluxContent(feeder, onFed = { fed++ }) }
            }
        }
        // Explicit rather than assumed: the feeder has answered before anything is asserted.
        compose.waitUntil(timeoutMillis = 5_000) { feeder.state.value != FeederState.Checking }
        compose.waitForIdle()
    }

    @Test
    fun nothingIsDrawnWhenNothingWasRead() {
        show()
        compose.onNodeWithTag(FeedButtonTag).assertDoesNotExist()
    }

    @Test
    fun theButtonShowsTheDocumentAndTheEngineBeforeThePress() {
        graph.documents.seen[Samples.ARTICLE_ID] = mutableSetOf(1, 2)
        show()
        compose.onNodeWithTag(FeedButtonTag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(text(R.string.flux_feeder_button)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_feeder_source, Samples.article().title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_feeder_engine_rules)).assertIsDisplayed()
        assertTrue(graph.questions.all.value.isEmpty())
    }

    @Test
    fun aPressCreatesTheQuestionsAndCallsOnFedOnce() {
        graph.documents.seen[Samples.ARTICLE_ID] = mutableSetOf(1, 2)
        show()
        compose.onNodeWithTag(FeedButtonTag).performClick()
        compose.waitForIdle()
        val created = graph.questions.all.value.size
        assertTrue(created > 0)
        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.flux_feeder_done, created, created)).assertIsDisplayed()
        assertEquals(1, fed)
    }

    @Test
    fun theCloudNeedsAConfirmationBeforeAnythingIsSent() {
        graph.questions.currentEngine = AiEngineKind.CLOUD
        graph.documents.seen[Samples.ARTICLE_ID] = mutableSetOf(1, 2)
        show()
        compose.onNodeWithText(text(R.string.flux_feeder_engine_cloud)).assertIsDisplayed()
        compose.onNodeWithTag(FeedButtonTag).performClick()
        compose.waitForIdle()
        assertTrue(graph.questions.all.value.isEmpty())
        compose.onNodeWithText(text(R.string.flux_feeder_cloud_confirm)).assertIsDisplayed()
        compose.onNodeWithTag(FeedConfirmTag).performClick()
        compose.waitForIdle()
        assertTrue(graph.questions.all.value.isNotEmpty())
        assertEquals(1, fed)
    }
}
