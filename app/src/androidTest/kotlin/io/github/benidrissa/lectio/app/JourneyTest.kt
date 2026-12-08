package io.github.benidrissa.lectio.app

import android.content.Context
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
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

    private fun present(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun step(message: String) {
        Log.i(TAG, message)
    }

    /** The texts of what can be touched on screen, to understand a wait that timed out. */
    private fun screenDump(): String =
        runCatching {
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().joinToString(" | ") { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString("/") { it.text }
                    ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("/")
                    ?: "?"
            }
        }.getOrElse { "(screen could not be read: $it)" }

    private fun waitFor(what: String, timeoutMs: Long = 60_000, condition: () -> Boolean) {
        step("waiting for $what")
        try {
            compose.waitUntil(timeoutMs, condition)
        } catch (error: Throwable) {
            Log.e(TAG, "Timed out waiting for $what. Clickable on screen: ${screenDump()}", error)
            throw error
        }
    }

    /** True on the library screen itself: its import button, or the menu of one of its documents. No other screen has either. */
    private fun onTheLibrary(): Boolean =
        present(hasTestTag(LIBRARY_IMPORT_TAG)) || present(hasContentDescription(LIBRARY_ROW_MENU, substring = true))

    private fun clickText(text: String, substring: Boolean = false, timeoutMs: Long = 60_000) {
        waitFor("'$text'", timeoutMs) { present(clickable(text, substring)) }
        step("click '$text'")
        compose.onAllNodes(clickable(text, substring))[0].performClick()
    }

    @Test
    fun fromTheLibraryToTheWrapUpAndBack() {
        try {
            journey()
            step("journey finished")
        } catch (error: Throwable) {
            // Logged here, before the rule tears the activity down: a failure at teardown must not hide the first one.
            Log.e(TAG, "Journey failed. Clickable on screen: ${screenDump()}", error)
            throw error
        }
    }

    private fun journey() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Outside the app's own data: the importer refuses file:// paths inside it.
        val file = File(context.externalCacheDir ?: context.cacheDir, "parcours.epub").also(TestDocuments::writeEpub)
        step("importing the EPUB")
        val done = realGraph.importer.importFile(file) as? ImportProgress.Done
        assertTrue("The test document could not be imported", done != null)
        documentId = done?.document?.id
        file.delete()

        // The app opens on Flux: the library tab shows the document; touch it (1), then « Commencer » (2): the reading starts.
        waitFor("the library tab") { present(hasTestTag(tabTag(Routes.LIBRARY))) }
        compose.onNodeWithTag(tabTag(Routes.LIBRARY)).performClick()
        // The import button is the library's own: a card of Flux with the same title cannot be touched by mistake.
        waitFor("the library screen") { onTheLibrary() }
        clickText(TestDocuments.EPUB_TITLE, substring = true)
        clickText("Commencer")
        // Pre-questions come first when the suggestion includes them: go on to the text without answering.
        waitFor("the reader or the pre-questions") { present(clickable("Rappel")) || present(clickable("Commencer la lecture")) }
        if (present(clickable("Commencer la lecture"))) clickText("Commencer la lecture")

        // The reader, with its toolbar.
        waitFor("the reader's toolbar") { present(clickable("Rappel")) }
        clickText("Survol")
        compose.waitForIdle()

        // The recall: write what was kept, compare, go on.
        clickText("Rappel")
        waitFor("the recall field") { present(hasSetTextAction()) }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("La mémoire retient mieux quand on se pose des questions avant de lire et qu'on se rappelle le texte après.")
        clickText("Comparer")
        waitFor("the comparison", 120_000) { present(clickable("Continuer")) }
        clickText("Continuer")

        // The wrap-up, then the library.
        clickText("Terminer")
        // Back on the library itself (not on Flux, which has the same tab bar): only the library shows its import button.
        waitFor("the library screen") { onTheLibrary() }
        compose.onNodeWithTag(tabTag(Routes.LIBRARY)).assertIsDisplayed()
        waitFor("the document in the library") { present(hasText(TestDocuments.EPUB_TITLE, substring = true)) }
    }

    private companion object {
        const val TAG = "LectioJourney"

        /**
         * The tag of the library's import button (ImportButtonTag in feature/library), which no other screen shows. Its label is
         * not a reliable mark: on a device the button can show its icon alone.
         */
        const val LIBRARY_IMPORT_TAG = "import-button"

        /** The start of the description of a document's menu in the library: « Actions pour « titre » ». */
        const val LIBRARY_ROW_MENU = "Actions pour"
    }
}
