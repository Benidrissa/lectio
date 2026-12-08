package io.github.benidrissa.lectio.feature.feed

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w410dp-h900dp-xhdpi")
class ClozeFaceTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val sentence = "La mémoire de travail garde environ _____ éléments à la fois."

    private fun blankItem() =
        FeedSamples.item(0).let {
            it.copy(key = "${it.fact.id.value}:CLOZE:5", kind = ItemKind.CLOZE, variant = 5, prompt = sentence, expected = "4", minWords = 1)
        }

    private fun show(service: FeedService) {
        val graph = FakeGraph()
        val viewModel = FluxViewModel(feed = service, supply = null, documents = graph.documents, dictation = { graph.dictation }, workDispatcher = Dispatchers.Unconfined)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph, LocalFeed provides service, LocalFeedSupply provides null) {
                LectioTheme(io.github.benidrissa.lectio.model.ThemeMode.DARK) {
                    FluxRoute(viewModel, onOpenLibrary = {}, onOpenDocument = {}, onOpenSettings = {})
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aBlankShowsItsSentenceTheInstructionTheFieldAndTheTwoBetButtons() {
        show(FakeFeedService(run = FeedSamples.run().let { it.copy(items = listOf(blankItem()) + it.items.drop(1)) }))
        compose.onNodeWithText(sentence).assertIsDisplayed()
        compose.onNodeWithTag(ClozeInstructionTag).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.flux_cloze_instruction)).assertIsDisplayed()
        compose.onNodeWithTag(AnswerFieldTag).assertIsDisplayed()
        compose.onNodeWithTag(AnswerFieldTag).performTextInput("4")
        compose.waitForIdle()
        compose.onNodeWithTag(SureTag).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag(UnsureTag).assertIsDisplayed().assertIsEnabled()
    }
}
