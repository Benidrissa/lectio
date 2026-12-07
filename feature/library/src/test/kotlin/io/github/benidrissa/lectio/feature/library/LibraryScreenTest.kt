package io.github.benidrissa.lectio.feature.library

import android.net.Uri
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class LibraryScreenTest {
    @get:Rule val compose = createComposeRule()

    private var opened: String? = null
    private var consumed = 0

    private fun show(
        graph: FakeGraph,
        pending: ImportRequest? = null,
        registry: ActivityResultRegistry? = null,
    ) {
        compose.setContent {
            val providers = buildList<ProvidedValue<*>> {
                add(LocalGraph provides graph)
                if (registry != null) {
                    add(
                        LocalActivityResultRegistryOwner provides
                            object : ActivityResultRegistryOwner {
                                override val activityResultRegistry: ActivityResultRegistry = registry
                            },
                    )
                }
            }
            CompositionLocalProvider(*providers.toTypedArray()) {
                LectioTheme(ThemeMode.LIGHT) {
                    LibraryScreen(onOpenDocument = { opened = it }, pendingImport = pending, onImportConsumed = { consumed++ })
                }
            }
        }
        compose.waitForIdle()
    }

    /**
     * Lets the screen settle. `waitUntil` would not do here: under Robolectric it never lets the main looper run, so the state
     * written by the view model would not reach the screen. Idling does.
     */
    private fun awaitOpened() {
        repeat(20) {
            compose.waitForIdle()
            if (opened != null) return
            compose.mainClock.advanceTimeByFrame()
        }
    }

    private fun FakeGraph.doc(id: String) = documents.all.value.firstOrNull { it.id == id }

    private fun hasDescription(start: String) = hasContentDescription(start, substring = true)

    @Test
    fun `lists the documents with their title, author and type`() {
        show(FakeGraph(variedLibrary()))
        compose.onNodeWithText("Survoler un texte : ce que montrent les expériences").assertIsDisplayed()
        compose.onNodeWithText("La Route sous la pluie").assertIsDisplayed()
        compose.onNodeWithText("G. Duggan, S. Payne").assertIsDisplayed()
        compose.onNodeWithText("Terminé").assertIsDisplayed()
        compose.onNodeWithText("42 %".replace(' ', ' ')).assertIsDisplayed()
        compose.onNodeWithText("Pourquoi lire lentement").assertIsDisplayed()
    }

    @Test
    fun `touching a document opens its sheet`() {
        show(FakeGraph())
        compose.onNodeWithTag(documentRowTag(Samples.NOVEL_ID)).performClick()
        assertEquals(Samples.NOVEL_ID, opened)
    }

    @Test
    fun `an empty library welcomes honestly and offers the import button`() {
        show(FakeGraph(emptyList()))
        compose.onNodeWithText("Bienvenue dans Lectio").assertIsDisplayed()
        compose.onNodeWithText("comprendre et à retenir plus en moins de temps", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Aucune promesse de lecture ultra-rapide", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(ImportButtonTag).assertIsDisplayed()
    }

    @Test
    fun `filters by type and by source with a way back`() {
        show(FakeGraph(variedLibrary()))
        compose.onNodeWithTag(FiltersToggleTag).performClick()

        compose.onNode(hasDescription("Type de document")).performClick()
        compose.onNodeWithText("Récit ou roman").performClick()
        compose.onNodeWithText("La Route sous la pluie").assertIsDisplayed()
        compose.onNodeWithTag(documentRowTag(Samples.ARTICLE_ID)).assertDoesNotExist()

        compose.onNode(hasDescription("Source")).performClick()
        compose.onNodeWithText("Téléphone").performClick()
        compose.onNodeWithText("Aucun document ne correspond").assertIsDisplayed()

        compose.onNodeWithText("Effacer les filtres").performClick()
        compose.onNodeWithText("La Route sous la pluie").assertIsDisplayed()
        compose.onNodeWithTag(documentRowTag(Samples.ARTICLE_ID)).assertIsDisplayed()
    }

    @Test
    fun `the search finds a title and ignores accents`() {
        val many = (1..7).map { Samples.article().copy(id = "d$it", title = "Étude numéro $it", addedAt = it.toLong()) } +
            Samples.novel().copy(id = "roman", title = "Le Rouge et le Noir")
        show(FakeGraph(many))
        compose.onNodeWithTag(SearchFieldTag).performTextInput("rouge")
        compose.onNodeWithText("Le Rouge et le Noir").assertIsDisplayed()
        compose.onAllNodes(hasTestTagStartingWith("document-row-")).assertCountEquals(1)
        compose.onNodeWithTag(SearchFieldTag).performTextInput(" bleu")
        compose.onNodeWithText("Aucun document ne correspond").assertIsDisplayed()
    }

    @Test
    fun `a successful import opens the document sheet and the request is reported as consumed`() {
        val graph = FakeGraph(emptyList())
        show(graph, pending = ImportRequest.FromUrl("https://exemple.org/article.pdf"))
        awaitOpened()
        assertEquals(graph.documents.all.value.single().id, opened)
        assertEquals(1, consumed)
    }

    @Test
    fun `an import from another app keeps its source`() {
        val graph = FakeGraph(emptyList())
        show(graph, pending = ImportRequest.FromUri("content://com.exemple/doc/1", SourceKind.SHARED))
        awaitOpened()
        assertEquals(SourceKind.SHARED, graph.documents.all.value.single().source)
    }

    @Test
    fun `a locked book gets the DRM message and no retry`() {
        val graph = FakeGraph(emptyList())
        graph.importer.failure = ImportProgress.Failed(ImportError.DRM_PROTECTED)
        show(graph, pending = ImportRequest.FromUri("content://com.exemple/doc/1"))
        compose.onNodeWithTag(ImportFailureTag).assertIsDisplayed()
        compose.onNodeWithText("verrou numérique (DRM)", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Réessayer").assertDoesNotExist()
        assertNull(opened)
        compose.onNodeWithText("Fermer").performClick()
        compose.onNodeWithTag(ImportFailureTag).assertDoesNotExist()
    }

    @Test
    fun `a network failure shows its detail and can be retried`() {
        val graph = FakeGraph(emptyList())
        graph.importer.failure = ImportProgress.Failed(ImportError.NETWORK, "délai dépassé")
        show(graph, pending = ImportRequest.FromUrl("https://exemple.org/a.pdf"))
        compose.onNodeWithText("Connexion impossible", substring = true).assertIsDisplayed()
        compose.onNodeWithText("délai dépassé", substring = true).assertIsDisplayed()
        graph.importer.failure = null
        compose.onNodeWithText("Réessayer").performClick()
        awaitOpened()
    }

    @Test
    fun `deleting asks first and says what goes with the document`() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag(documentMenuTag(Samples.NOVEL_ID)).performClick()
        compose.onNodeWithText("Supprimer").performClick()
        compose.onNodeWithText("Supprimer ce document", substring = true).assertIsDisplayed()
        compose.onNodeWithText("ses questions, ses cartes de révision et son audio", substring = true).assertIsDisplayed()
        assertNotNull("nothing is deleted before the confirmation", graph.doc(Samples.NOVEL_ID))

        compose.onNodeWithText("Annuler").performClick()
        assertNotNull(graph.doc(Samples.NOVEL_ID))

        compose.onNodeWithTag(documentMenuTag(Samples.NOVEL_ID)).performClick()
        compose.onNodeWithText("Supprimer").performClick()
        compose.onNodeWithText("Supprimer").performClick()
        compose.waitForIdle()
        assertNull(graph.doc(Samples.NOVEL_ID))
        compose.onNodeWithTag(documentRowTag(Samples.NOVEL_ID)).assertDoesNotExist()
    }

    @Test
    fun `a long press opens the actions, which mark a document finished or not`() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag(documentRowTag(Samples.NOVEL_ID)).performTouchInput { longClick() }
        compose.onNodeWithText("Renommer").assertIsDisplayed()
        compose.onNodeWithText("Marquer comme terminé").performClick()
        compose.waitForIdle()
        assertNotNull(graph.doc(Samples.NOVEL_ID)?.finishedAt)

        compose.onNodeWithTag(documentMenuTag(Samples.NOVEL_ID)).performClick()
        compose.onNodeWithText("Marquer comme non terminé").performClick()
        compose.waitForIdle()
        assertNull(graph.doc(Samples.NOVEL_ID)?.finishedAt)
    }

    @Test
    fun `the import sheet offers the three choices with Drive and the no-account promise`() {
        show(FakeGraph())
        compose.onNodeWithTag(ImportButtonTag).performClick()
        compose.onNodeWithText("Fichier du téléphone ou Google Drive").assertIsDisplayed()
        compose.onNodeWithText("Lien ou DOI").assertIsDisplayed()
        compose.onNodeWithText("Coller du texte").assertIsDisplayed()
        compose.onNodeWithText("Google Drive apparaît dans le sélecteur", substring = true).assertIsDisplayed()
        compose.onNodeWithText("aucun compte", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a file picked from Google Drive is imported as coming from Drive`() {
        val picked = Uri.parse("content://com.google.android.apps.docs.storage/document/acc%3D1%3Bdoc%3Dabc")
        var asked: Array<*>? = null
        val registry =
            object : ActivityResultRegistry() {
                override fun <I : Any?, O : Any?> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    asked = input as? Array<*>
                    @Suppress("UNCHECKED_CAST")
                    dispatchResult(requestCode, picked as O)
                }
            }
        val graph = FakeGraph(emptyList())
        show(graph, registry = registry)
        compose.onNodeWithTag(ImportButtonTag).performClick()
        compose.onNodeWithTag(ImportFileChoiceTag).performClick()
        awaitOpened()
        assertEquals(SourceKind.DRIVE, graph.documents.all.value.single().source)
        assertEquals(PickerMimeTypes.toList(), asked?.toList())
    }

    @Test
    fun `a link is checked, then imported`() {
        val graph = FakeGraph(emptyList())
        show(graph)
        compose.onNodeWithTag(ImportButtonTag).performClick()
        compose.onNodeWithTag(ImportLinkChoiceTag).performClick()
        compose.onNodeWithTag(LinkSubmitTag).assertIsNotEnabled()
        compose.onNodeWithTag(LinkFieldTag).performTextInput("bonjour")
        compose.onNodeWithTag(LinkSubmitTag).performClick()
        compose.onNodeWithText("Saisissez l'adresse d'une page ou d'un fichier", substring = true).assertIsDisplayed()
        assertTrue(graph.documents.all.value.isEmpty())

        compose.onNodeWithTag(LinkFieldTag).performTextReplacement("10.1037/a0016995")
        compose.onNodeWithTag(LinkSubmitTag).performClick()
        awaitOpened()
        assertEquals(SourceKind.URL, graph.documents.all.value.single().source)
    }

    @Test
    fun `pasted text is imported with its title`() {
        val importer = ScriptedImporter { kotlinx.coroutines.flow.flowOf(ImportProgress.Failed(ImportError.EMPTY_DOCUMENT)) }
        val graph = FakeGraph(emptyList())
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graphWith(graph, importer)) {
                LectioTheme(ThemeMode.LIGHT) { LibraryScreen(onOpenDocument = {}) }
            }
        }
        compose.onNodeWithTag(ImportButtonTag).performClick()
        compose.onNodeWithTag(ImportTextChoiceTag).performClick()
        compose.onNodeWithTag(TextSubmitTag).assertIsNotEnabled()
        compose.onNodeWithTag(TextTitleFieldTag).performTextInput("Mes notes")
        compose.onNodeWithTag(TextFieldTag).performTextInput("Un texte collé depuis une autre application.")
        compose.onNodeWithTag(TextSubmitTag).performClick()
        compose.waitForIdle()
        assertEquals(listOf<ImportRequest>(ImportRequest.FromText("Mes notes", "Un texte collé depuis une autre application.")), importer.calls)
        assertFalse(importer.calls.isEmpty())
    }

    @Test
    fun `an import in progress shows its stage and can be cancelled`() {
        val never = kotlinx.coroutines.CompletableDeferred<Unit>()
        val importer =
            ScriptedImporter {
                kotlinx.coroutines.flow.flow {
                    emit(ImportProgress.Working(io.github.benidrissa.lectio.model.ImportStage.OCR, 0.25f))
                    never.await()
                }
            }
        val graph = FakeGraph(emptyList())
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graphWith(graph, importer)) {
                LectioTheme(ThemeMode.LIGHT) { LibraryScreen(onOpenDocument = {}, pendingImport = ImportRequest.FromUri("content://x/1")) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(ImportProgressTag).assertIsDisplayed()
        compose.onNodeWithText("Reconnaissance du texte (OCR)…").assertIsDisplayed()
        compose.onNodeWithText("25 %").assertIsDisplayed()

        compose.onNodeWithTag(ImportButtonTag).performClick()
        compose.onNodeWithText("Un import est déjà en cours", substring = true).assertIsDisplayed()

        compose.onNodeWithText("Annuler").performClick()
        compose.onNodeWithTag(ImportProgressTag).assertDoesNotExist()
    }
}
