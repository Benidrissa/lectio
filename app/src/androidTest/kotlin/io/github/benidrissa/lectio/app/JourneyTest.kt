package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.navigation.tabTag
import io.github.benidrissa.lectio.model.ImportProgress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The journey of the design on a real device, with the real screens: open an imported document, « Commencer », reach the reader,
 * switch the skim mode on, go on to the recall, compare, finish at the wrap-up and be back in the library.
 *
 * The screens are driven by their French labels; every wait is generous and nothing relies on an animation.
 */
@RunWith(AndroidJUnit4::class)
class JourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private var documentId: String? = null

    @After
    fun tearDown() {
        documentId?.let { id -> runBlocking { runCatching { realGraph.documents.delete(id) } } }
    }

    private fun clickable(text: String, substring: Boolean = false) = hasText(text, substring = substring) and hasClickAction()

    private fun present(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(timeoutMs: Long = 60_000, condition: () -> Boolean) = compose.waitUntil(timeoutMs, condition)

    private fun clickText(text: String, substring: Boolean = false, timeoutMs: Long = 60_000) {
        waitFor(timeoutMs) { present(clickable(text, substring)) }
        compose.onAllNodes(clickable(text, substring))[0].performClick()
    }

    @Test
    fun fromTheLibraryToTheWrapUpAndBack() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Outside the app's private data: the importer refuses a file:// address that points into it, by design.
        val file = File(context.externalCacheDir ?: context.cacheDir, "parcours.epub").also(TestDocuments::writeEpub)
        val done = realGraph.importer.importFile(file) as? ImportProgress.Done
        assertTrue("The test document could not be imported", done != null)
        documentId = done?.document?.id
        file.delete()

        // The library shows the document; touch it (1), then « Commencer » (2): the reading starts.
        clickText(TestDocuments.EPUB_TITLE, substring = true)
        clickText("Commencer")
        // Pre-questions come first when the suggestion includes them: go on to the text without answering.
        waitFor { present(clickable("Rappel")) || present(clickable("Commencer la lecture")) }
        if (present(clickable("Commencer la lecture"))) clickText("Commencer la lecture")

        // The reader, with its toolbar.
        waitFor { present(clickable("Rappel")) }
        clickText("Survol")
        compose.waitForIdle()

        // The recall: write what was kept, compare, go on.
        clickText("Rappel")
        waitFor { present(hasSetTextAction()) }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("La mémoire retient mieux quand on se pose des questions avant de lire et qu'on se rappelle le texte après.")
        clickText("Comparer")
        waitFor(120_000) { present(clickable("Continuer")) }
        clickText("Continuer")

        // The wrap-up, then the library.
        clickText("Terminer")
        waitFor { present(hasTestTag(tabTag(Routes.LIBRARY))) }
        compose.onNodeWithTag(tabTag(Routes.LIBRARY)).assertIsDisplayed()
        waitFor { present(hasText(TestDocuments.EPUB_TITLE, substring = true)) }
    }
}
