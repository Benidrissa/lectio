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
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.LibraryLayout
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
        show(FakeGraph(variedLibrary()).shownAsList())
        compose.onNodeWithText("Survoler un texte : ce que montrent les expériences").assertIsDisplayed()
        compose.onNodeWithText("La Route sous la pluie").assertIsDisplayed()
        compose.onNodeWithText("G. Duggan, S. Payne").assertIsDisplayed()
        compose.onNodeWithText("Terminé").assertIsDisplayed()
        compose.onNodeWithText("42 %".replace(' ', ' ')).assertIsDisplayed()
        compose.onNodeWithText("Pourquoi lire lentement").assertIsDisplayed()
    }

    @Test
    fun `opens on covers, each with its title and how far the reading is`() {
        show(FakeGraph(variedLibrary()))
        compose.onNodeWithText("Survoler un texte : ce que montrent les expériences").assertIsDisplayed()
        compose.onNodeWithText("La Route sous la pluie").assertIsDisplayed()
        compose.onNodeWithText("Pourquoi lire lentement").assertIsDisplayed()
        // The details of the list are not squeezed under a cover, and a cover has no ⋮ button.
        compose.onNodeWithText("G. Duggan, S. Payne").assertDoesNotExist()
        compose.onNodeWithTag(documentMenuTag(Samples.ARTICLE_ID)).assertDoesNotExist()
        // Read aloud in one go: the title, then the progress written on the cover.
        compose.onNode(hasDescription("Survoler un texte : ce que montrent les expériences, 42")).assertIsDisplayed()
        compose.onNode(hasDescription("La Route sous la pluie, Terminé")).assertIsDisplayed()
        compose.onNode(hasDescription("Pourquoi lire lentement, Pas encore commencé")).assertIsDisplayed()
    }

    @Test
    fun `three covers stand side by side on a phone`() {
        show(FakeGraph(variedLibrary()))
        val tops = variedLibrary().map { compose.onNodeWithTag(documentRowTag(it.id)).fetchSemanticsNode().boundsInRoot.top }
        // Four documents, most recent first: three on the first row, the fourth under them.
        assertEquals(2, tops.distinct().size)
        assertEquals(3, tops.count { it == tops.min() })
    }

    @Test
    fun `the layout button goes to the list and back, and the choice is kept`() {
        val graph = FakeGraph(variedLibrary())
        show(graph)
        compose.onNode(hasDescription("Afficher en liste")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("G. Duggan, S. Payne").assertIsDisplayed()
        compose.onNodeWithTag(documentMenuTag(Samples.ARTICLE_ID)).assertIsDisplayed()
        assertEquals(LibraryLayout.LIST, graph.settings.state.value.libraryLayout)

        compose.onNode(hasDescription("Afficher en grille")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("G. Duggan, S. Payne").assertDoesNotExist()
        assertEquals(LibraryLayout.GRID, graph.settings.state.value.libraryLayout)
    }

    @Test
    fun `a long press on a cover opens the same actions as a line of the list`() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag(documentRowTag(Samples.NOVEL_ID)).performTouchInput { longClick() }
        // The menu may open over other covers: it says which document it is about.
        compose.onNodeWithTag(DocumentMenuTitleTag).assertTextEquals("La Route sous la pluie")
        compose.onNodeWithText("Renommer").assertIsDisplayed()
        compose.onNodeWithText("Supprimer").performClick()
        compose.onNodeWithText("Supprimer ce document", substring = true).assertIsDisplayed()
        assertNotNull("nothing is deleted before the confirmation", graph.doc(Samples.NOVEL_ID))
        compose.onNodeWithText("Supprimer").performClick()
        compose.waitForIdle()
        assertNull(graph.doc(Samples.NOVEL_ID))
        compose.onNodeWithTag(documentRowTag(Samples.NOVEL_ID)).assertDoesNotExist()
    }

    @Test
    fun `a document can be opened whether the picture of its cover is there or gone`() {
        val directory = java.io.File(System.getProperty("java.io.tmpdir"), "lectio-covers-${System.nanoTime()}")
        val docs =
            variedLibrary().map {
                when (it.id) {
                    Samples.ARTICLE_ID -> it.copy(coverPath = coverFile(directory, "article", android.graphics.Color.rgb(20, 60, 110)))
                    Samples.NOVEL_ID -> it.copy(coverPath = java.io.File(directory, "gone.jpg").absolutePath)
                    else -> it
                }
            }
        show(FakeGraph(docs))
        // Both stay documents one can open, whatever became of the picture.
        compose.onNodeWithTag(documentRowTag(Samples.ARTICLE_ID)).assertIsDisplayed()
        compose.onNodeWithTag(documentRowTag(Samples.NOVEL_ID)).performClick()
        assertEquals(Samples.NOVEL_ID, opened)
        directory.deleteRecursively()
    }

    /** Opens the actions of a cover of the grid and asks to change the cover. */
    private fun openCoverSheet(id: String) {
        compose.onNodeWithTag(documentRowTag(id)).performTouchInput { longClick() }
        compose.onNodeWithText("Changer la couverture").performClick()
        compose.waitForIdle()
    }

    @Test
    fun `a page of the book can be made its cover`() {
        val graph = FakeGraph(listOf(articleWithOriginal(), Samples.novel()))
        show(graph)
        openCoverSheet(Samples.ARTICLE_ID)
        compose.onNodeWithTag(CoverPageChoiceTag).assertIsDisplayed()
        compose.onNodeWithTag(CoverPictureChoiceTag).assertIsDisplayed()
        // Nothing to put back: the cover is still the one of the import.
        compose.onNodeWithTag(CoverOriginalChoiceTag).assertDoesNotExist()

        compose.onNodeWithTag(CoverPageChoiceTag).performClick()
        compose.waitForIdle()
        // The first pages, a dozen of them, and a way to see the next ones.
        compose.onNodeWithTag(coverPageTag(1)).assertExists()
        compose.onNodeWithTag(coverPageTag(12)).assertExists()
        compose.onNodeWithTag(coverPageTag(13)).assertDoesNotExist()
        assertEquals(listOf("pages ${Samples.ARTICLE_ID} 1..12"), graph.covers.calls)

        compose.onNode(hasDescription("Page 3")).performClick()
        compose.waitForIdle()
        assertEquals("page ${Samples.ARTICLE_ID} 3", graph.covers.calls.last())
        assertTrue(graph.doc(Samples.ARTICLE_ID)!!.coverChosen)
        compose.onNodeWithText("Couverture changée.").assertIsDisplayed()
        // The sheet has closed.
        compose.onNodeWithTag(CoverPictureChoiceTag).assertDoesNotExist()
    }

    @Test
    fun `more pages are shown on request, up to the end of the book`() {
        val graph = FakeGraph(listOf(articleWithOriginal(pages = 20)))
        show(graph)
        openCoverSheet(Samples.ARTICLE_ID)
        compose.onNodeWithTag(CoverPageChoiceTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(CoverMorePagesTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(coverPageTag(20)).assertExists()
        assertEquals(listOf("pages ${Samples.ARTICLE_ID} 1..12", "pages ${Samples.ARTICLE_ID} 13..20"), graph.covers.calls)
        // The end is reached: nothing more to ask for.
        compose.onNodeWithTag(CoverMorePagesTag).assertDoesNotExist()
    }

    @Test
    fun `a document that kept no original offers no page, and a cover that was chosen can be put back`() {
        val graph = FakeGraph()
        // An EPUB whose cover was changed earlier.
        kotlinx.coroutines.runBlocking { graph.documents.setCover(Samples.NOVEL_ID, java.io.File("/nonexistent/chosen.jpg")) }
        show(graph)
        openCoverSheet(Samples.NOVEL_ID)
        compose.onNodeWithTag(CoverPageChoiceTag).assertDoesNotExist()
        compose.onNodeWithTag(CoverPictureChoiceTag).assertIsDisplayed()
        compose.onNodeWithTag(CoverOriginalChoiceTag).performClick()
        compose.waitForIdle()
        assertFalse(graph.doc(Samples.NOVEL_ID)!!.coverChosen)
        compose.onNodeWithText("Couverture d'origine remise.").assertIsDisplayed()
    }

    @Test
    fun `a picture of the phone becomes the cover`() {
        val picked = Uri.parse("content://media/external/images/media/42")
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
        val graph = FakeGraph()
        show(graph, registry = registry)
        openCoverSheet(Samples.REPORT_ID)
        compose.onNodeWithTag(CoverPictureChoiceTag).performClick()
        compose.waitForIdle()
        assertEquals("only pictures are offered", listOf("image/*"), asked?.toList())
        assertEquals(listOf("picture ${Samples.REPORT_ID} $picked"), graph.covers.calls)
        assertTrue(graph.doc(Samples.REPORT_ID)!!.coverChosen)
        compose.onNodeWithText("Couverture changée.").assertIsDisplayed()
    }

    @Test
    fun `a cover that cannot be changed says so and stays what it was`() {
        val graph = FakeGraph(listOf(articleWithOriginal()))
        graph.covers.failing = true
        show(graph)
        openCoverSheet(Samples.ARTICLE_ID)
        compose.onNodeWithTag(CoverPageChoiceTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(coverPageTag(1)).performClick()
        compose.waitForIdle()
        assertFalse(graph.doc(Samples.ARTICLE_ID)!!.coverChosen)
        compose.onNodeWithText("La couverture n'a pas pu être changée.").assertIsDisplayed()
    }

    private val algorithms = CoverCandidate("2341462", "Introduction to Algorithms", "Thomas H. Cormen", 1989)
    private val otherEdition = CoverCandidate("966008", "Introduction to Algorithms, 2nd edition", null, 2001)

    @Test
    fun `the first search for a cover says what it sends, and waits for the person to go on`() {
        val graph = FakeGraph(listOf(articleWithOriginal()))
        graph.covers.searchResult = CoverSearch.Found(listOf(algorithms), byIsbn = true)
        show(graph)
        openCoverSheet(Samples.ARTICLE_ID)
        compose.onNodeWithTag(CoverSearchChoiceTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("envoie au catalogue Open Library (Internet Archive) l'ISBN du livre", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Rien d'autre ne part de votre téléphone.", substring = true).assertIsDisplayed()
        // The title goes too when the ISBN finds nothing: the note says so before anything is sent.
        compose.onNodeWithText("ou si le catalogue ne le connaît pas, il envoie son titre et son auteur", substring = true).assertIsDisplayed()
        assertTrue("nothing is asked before the person says so", graph.covers.calls.isEmpty())

        compose.onNodeWithTag(CoverSearchStartTag).performClick()
        compose.waitForIdle()
        assertEquals(listOf("search ${Samples.ARTICLE_ID}"), graph.covers.calls)
        assertTrue(AppSettings.HINT_COVER_SEARCH in graph.settings.state.value.hintsSeen)
        compose.onNodeWithText("Trouvée par l'ISBN du livre.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Catalogue : Open Library (Internet Archive)").assertExists()

        // The cover found is shown, and taken only when the person touches it.
        assertFalse(graph.doc(Samples.ARTICLE_ID)!!.coverChosen)
        compose.onNode(hasDescription("Introduction to Algorithms, Thomas H. Cormen, 1989")).performClick()
        compose.waitForIdle()
        assertEquals("candidate ${Samples.ARTICLE_ID} 2341462", graph.covers.calls.last())
        assertTrue(graph.doc(Samples.ARTICLE_ID)!!.coverChosen)
        compose.onNodeWithText("Couverture changée.").assertIsDisplayed()
    }

    @Test
    fun `once the note has been read the search starts at once, and covers found by the title are to be checked`() {
        val graph = FakeGraph()
        graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = setOf(AppSettings.HINT_COVER_SEARCH))
        graph.covers.searchResult = CoverSearch.Found(listOf(algorithms, otherEdition), byIsbn = false)
        show(graph)
        openCoverSheet(Samples.NOVEL_ID)
        compose.onNodeWithTag(CoverSearchChoiceTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(CoverSearchStartTag).assertDoesNotExist()
        assertEquals(listOf("search ${Samples.NOVEL_ID}"), graph.covers.calls)
        compose.onNodeWithText("ce n'est pas forcément votre livre ni votre édition", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(coverCandidateTag("2341462")).assertExists()
        compose.onNodeWithTag(coverCandidateTag("966008")).performClick()
        compose.waitForIdle()
        assertEquals("candidate ${Samples.NOVEL_ID} 966008", graph.covers.calls.last())
    }

    @Test
    fun `the catalogue is asked once, not each time its answer comes back on screen`() {
        val graph = FakeGraph()
        graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = setOf(AppSettings.HINT_COVER_SEARCH))
        graph.covers.searchResult = CoverSearch.Found(listOf(algorithms), byIsbn = true)
        show(graph)
        openCoverSheet(Samples.NOVEL_ID)
        compose.onNodeWithTag(CoverSearchChoiceTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(coverCandidateTag("2341462")).assertExists()

        // Back to the choices, then to the search again: the covers found are still there, and nothing was sent again.
        compose.onNode(hasDescription("Retour aux choix de couverture")).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(CoverSearchChoiceTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(coverCandidateTag("2341462")).assertExists()
        assertEquals(1, graph.covers.calls.count { it.startsWith("search") })
    }

    @Test
    fun `turning the phone keeps the covers found without asking the catalogue again`() {
        val graph = FakeGraph()
        graph.covers.searchResult = CoverSearch.Found(listOf(algorithms, otherEdition), byIsbn = false)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LectioTheme(ThemeMode.LIGHT) {
                CoverSheetContent(Samples.novel(), graph.covers, CoverActions(), initialPage = CoverPage.SEARCH, searchNoteSeen = true)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(coverCandidateTag("966008")).assertExists()
        assertEquals(1, graph.covers.calls.size)

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag(coverCandidateTag("2341462")).assertExists()
        compose.onNodeWithTag(coverCandidateTag("966008")).assertExists()
        compose.onNodeWithText("ce n'est pas forcément votre livre ni votre édition", substring = true).assertExists()
        assertEquals("nothing was sent again", 1, graph.covers.calls.size)
    }

    @Test
    fun `a catalogue with nothing says so, and one that does not answer can be asked again`() {
        val graph = FakeGraph()
        graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = setOf(AppSettings.HINT_COVER_SEARCH))
        graph.covers.searchResult = CoverSearch.Unreachable
        show(graph)
        openCoverSheet(Samples.NOVEL_ID)
        compose.onNodeWithTag(CoverSearchChoiceTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Le catalogue n'a pas répondu.", substring = true).assertIsDisplayed()

        graph.covers.searchResult = CoverSearch.NoneFound
        compose.onNodeWithTag(CoverSearchRetryTag).performClick()
        compose.waitForIdle()
        assertEquals(2, graph.covers.calls.count { it.startsWith("search") })
        compose.onNodeWithText("Le catalogue n'a pas de couverture pour ce document.").assertIsDisplayed()
        compose.onNodeWithTag(CoverSearchRetryTag).assertDoesNotExist()
        assertFalse(graph.doc(Samples.NOVEL_ID)!!.coverChosen)
    }

    @Test
    fun `the list offers the same change of cover from its menu`() {
        val graph = FakeGraph(listOf(articleWithOriginal())).shownAsList()
        show(graph)
        compose.onNodeWithTag(documentMenuTag(Samples.ARTICLE_ID)).performClick()
        compose.onNodeWithText("Changer la couverture").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(CoverPageChoiceTag).assertIsDisplayed()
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

        // The type is chosen from the top of the library, with nothing to unfold first.
        compose.onNode(hasDescription("Type de document")).performClick()
        // Only the types that have documents are offered.
        compose.onNodeWithText("Manuel ou cours").assertDoesNotExist()
        compose.onNodeWithText("Récit ou roman").performClick()
        compose.onNodeWithText("La Route sous la pluie").assertIsDisplayed()
        compose.onNodeWithTag(documentRowTag(Samples.ARTICLE_ID)).assertDoesNotExist()

        // The source is behind the button of the header.
        compose.onNode(hasDescription("Source")).assertDoesNotExist()
        compose.onNode(hasDescription("Filtrer par source")).performClick()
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
        val graph = FakeGraph().shownAsList()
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
        val graph = FakeGraph().shownAsList()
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
