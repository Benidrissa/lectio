package io.github.benidrissa.lectio.feature.library

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.LibraryLayout
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(graph: FakeGraph, importer: ImportService = graph.importer): LibraryViewModel {
        val viewModel = LibraryViewModel(graph.documents, importer, graph.settings, graph.covers)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    @Test
    fun `lists the library most recent first and counts by type and source`() =
        runTest {
            val graph = FakeGraph(variedLibrary())
            val viewModel = viewModelOf(graph)
            val state = viewModel.state.value
            assertFalse(state.loading)
            assertEquals(4, state.totalCount)
            assertEquals(Samples.ARTICLE_ID, state.items.first().id)
            assertEquals(1, state.typeCounts[DocType.NARRATIVE])
            assertEquals(1, state.sourceCounts[SourceKind.DRIVE])
            assertTrue(state.showFilters)
            assertFalse("the search field waits for a bigger library", state.showSearch)
        }

    @Test
    fun `the search field appears with a big library or as soon as something is typed`() =
        runTest {
            val many = (1..6).map { Samples.article().copy(id = "d$it", title = "Document $it") }
            val viewModel = viewModelOf(FakeGraph(many))
            assertTrue(viewModel.state.value.showSearch)
            val few = viewModelOf(FakeGraph(many.take(3)))
            assertFalse(few.state.value.showSearch)
            few.setQuery("doc")
            assertTrue(few.state.value.showSearch)
        }

    @Test
    fun `filters narrow the list and clearing them keeps the search`() =
        runTest {
            val viewModel = viewModelOf(FakeGraph(variedLibrary()))
            viewModel.setTypeFilter(DocType.NARRATIVE)
            assertEquals(listOf(Samples.NOVEL_ID), viewModel.state.value.items.map { it.id })
            viewModel.setSourceFilter(SourceKind.FILE)
            assertTrue(viewModel.state.value.hasNoMatch)
            viewModel.setQuery("route")
            viewModel.clearFilters()
            assertEquals("route", viewModel.state.value.filters.query)
            assertEquals(listOf(Samples.NOVEL_ID), viewModel.state.value.items.map { it.id })
        }

    @Test
    fun `the library opens on covers, and the layout chosen is kept in the settings`() =
        runTest {
            val graph = FakeGraph(variedLibrary())
            val viewModel = viewModelOf(graph)
            assertEquals(LibraryLayout.GRID, viewModel.state.value.layout)
            viewModel.setLayout(LibraryLayout.LIST)
            assertEquals(LibraryLayout.LIST, viewModel.state.value.layout)
            assertEquals(LibraryLayout.LIST, graph.settings.state.value.libraryLayout)
            // Another screen of the same app, later: it opens the way the library was left.
            assertEquals(LibraryLayout.LIST, viewModelOf(graph).state.value.layout)
            // Changing the layout leaves the filters where they were.
            viewModel.setTypeFilter(DocType.NARRATIVE)
            viewModel.setLayout(LibraryLayout.GRID)
            assertEquals(DocType.NARRATIVE, viewModel.state.value.filters.type)
            assertEquals(listOf(Samples.NOVEL_ID), viewModel.state.value.items.map { it.id })
        }

    @Test
    fun `changing a cover says how it went, and the library shows the new one`() =
        runTest {
            val graph = FakeGraph(listOf(articleWithOriginal()))
            val viewModel = viewModelOf(graph)
            viewModel.usePageAsCover(Samples.ARTICLE_ID, 2)
            assertEquals(Notice.COVER_CHANGED, viewModel.state.value.notice)
            assertTrue(viewModel.state.value.items.single().coverChosen)
            viewModel.noticeShown()

            viewModel.useOriginalCover(Samples.ARTICLE_ID)
            assertEquals(Notice.COVER_RESTORED, viewModel.state.value.notice)
            assertFalse(viewModel.state.value.items.single().coverChosen)
            viewModel.noticeShown()

            viewModel.usePictureAsCover(Samples.ARTICLE_ID, "content://media/1")
            assertEquals(Notice.COVER_CHANGED, viewModel.state.value.notice)
            viewModel.noticeShown()

            graph.covers.failing = true
            viewModel.usePageAsCover(Samples.ARTICLE_ID, 5)
            assertEquals(Notice.COVER_FAILED, viewModel.state.value.notice)
            assertEquals(
                listOf("page ${Samples.ARTICLE_ID} 2", "original ${Samples.ARTICLE_ID}", "picture ${Samples.ARTICLE_ID} content://media/1", "page ${Samples.ARTICLE_ID} 5"),
                graph.covers.calls,
            )
        }

    @Test
    fun `a cover of the catalogue is taken like any other, and the note on what a search sends is read once`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)
            assertFalse(viewModel.state.value.coverSearchNoteSeen)
            viewModel.coverSearchNoteSeen()
            assertTrue(viewModel.state.value.coverSearchNoteSeen)
            assertEquals(setOf(AppSettings.HINT_COVER_SEARCH), graph.settings.state.value.hintsSeen)
            // Another screen of the same app, later: the note has been read.
            assertTrue(viewModelOf(graph).state.value.coverSearchNoteSeen)

            viewModel.useCandidateAsCover(Samples.NOVEL_ID, CoverCandidate("42", "Un livre"))
            assertEquals(Notice.COVER_CHANGED, viewModel.state.value.notice)
            assertEquals(listOf("candidate ${Samples.NOVEL_ID} 42"), graph.covers.calls)
            viewModel.noticeShown()
            graph.covers.failing = true
            viewModel.useCandidateAsCover(Samples.NOVEL_ID, CoverCandidate("43", "Un autre"))
            assertEquals(Notice.COVER_FAILED, viewModel.state.value.notice)
        }

    @Test
    fun `an empty library is reported once it has been read`() =
        runTest {
            val viewModel = viewModelOf(FakeGraph(emptyList()))
            assertTrue(viewModel.state.value.isEmptyLibrary)
        }

    @Test
    fun `a successful import ends on the new document until the screen has opened it`() =
        runTest {
            val graph = FakeGraph(emptyList())
            val viewModel = viewModelOf(graph)
            viewModel.startImport(ImportRequest.FromUrl("https://exemple.org/article.pdf"))
            val done = viewModel.state.value.import as ImportUiState.Succeeded
            assertEquals(graph.documents.all.value.single().id, done.documentId)
            viewModel.importOpened()
            assertEquals(ImportUiState.Idle, viewModel.state.value.import)
        }

    @Test
    fun `each kind of request reaches the importer with its own data`() =
        runTest {
            val importer = ScriptedImporter { flowOf(ImportProgress.Failed(ImportError.UNSUPPORTED_FORMAT)) }
            val viewModel = viewModelOf(FakeGraph(), importer)
            val requests =
                listOf(
                    ImportRequest.FromUri("content://x/1", SourceKind.SHARED),
                    ImportRequest.FromUrl("10.1037/a0016995"),
                    ImportRequest.FromText("Notes", "Un texte collé."),
                )
            requests.forEach {
                viewModel.startImport(it)
                viewModel.dismissImport()
            }
            assertEquals(requests, importer.calls)
        }

    @Test
    fun `a failure keeps its kind, its detail and the request for a retry`() =
        runTest {
            val graph = FakeGraph(emptyList())
            graph.importer.failure = ImportProgress.Failed(ImportError.NETWORK, "délai dépassé")
            val viewModel = viewModelOf(graph)
            val request = ImportRequest.FromUrl("https://exemple.org/article.pdf")
            viewModel.startImport(request)
            val failed = viewModel.state.value.import as ImportUiState.Failed
            assertEquals(ImportError.NETWORK, failed.error)
            assertEquals("délai dépassé", failed.detail)
            assertEquals(request, failed.request)

            graph.importer.failure = null
            viewModel.retryImport()
            assertTrue(viewModel.state.value.import is ImportUiState.Succeeded)
            assertEquals(1, graph.documents.all.value.size)
        }

    @Test
    fun `a blank detail is dropped and DRM is reported as DRM`() =
        runTest {
            val graph = FakeGraph(emptyList())
            graph.importer.failure = ImportProgress.Failed(ImportError.DRM_PROTECTED, "  ")
            val viewModel = viewModelOf(graph)
            viewModel.startImport(ImportRequest.FromUri("content://x/1"))
            val failed = viewModel.state.value.import as ImportUiState.Failed
            assertEquals(ImportError.DRM_PROTECTED, failed.error)
            assertNull(failed.detail)
            viewModel.retryImport()
            assertTrue("a locked book stays locked on a second try", viewModel.state.value.import is ImportUiState.Failed)
        }

    @Test
    fun `an importer that throws becomes an unknown failure, not a crash`() =
        runTest {
            val importer = ScriptedImporter { flow { throw IllegalStateException("boum") } }
            val viewModel = viewModelOf(FakeGraph(), importer)
            viewModel.startImport(ImportRequest.FromText(null, "texte"))
            val failed = viewModel.state.value.import as ImportUiState.Failed
            assertEquals(ImportError.UNKNOWN, failed.error)
            assertEquals("boum", failed.detail)
        }

    @Test
    fun `running out of memory is reported as a document too large`() =
        runTest {
            val importer = ScriptedImporter { flow { throw OutOfMemoryError() } }
            val viewModel = viewModelOf(FakeGraph(), importer)
            viewModel.startImport(ImportRequest.FromUri("content://x/1"))
            assertEquals(ImportError.TOO_LARGE, (viewModel.state.value.import as ImportUiState.Failed).error)
        }

    @Test
    fun `a flow that ends without a result is a failure`() =
        runTest {
            val importer = ScriptedImporter { flowOf(ImportProgress.Working(ImportStage.READING, 0.5f)) }
            val viewModel = viewModelOf(FakeGraph(), importer)
            viewModel.startImport(ImportRequest.FromUri("content://x/1"))
            assertEquals(ImportError.UNKNOWN, (viewModel.state.value.import as ImportUiState.Failed).error)
        }

    @Test
    fun `progress shows the stage and the fraction, and a second import is refused while one runs`() =
        runTest {
            val finish = CompletableDeferred<Unit>()
            val importer =
                ScriptedImporter {
                    flow {
                        emit(ImportProgress.Working(ImportStage.EXTRACTING_TEXT, 0.4f))
                        finish.await()
                        emit(ImportProgress.Failed(ImportError.EMPTY_DOCUMENT))
                    }
                }
            val viewModel = viewModelOf(FakeGraph(), importer)
            viewModel.startImport(ImportRequest.FromUri("content://x/1"))
            val running = viewModel.state.value.import as ImportUiState.Running
            assertEquals(ImportStage.EXTRACTING_TEXT, running.stage)
            assertEquals(0.4f, running.fraction)

            viewModel.startImport(ImportRequest.FromUrl("https://exemple.org"))
            assertEquals(Notice.IMPORT_BUSY, viewModel.state.value.notice)
            assertEquals("the second request was not started", 1, importer.calls.size)
            viewModel.noticeShown()
            assertNull(viewModel.state.value.notice)

            finish.complete(Unit)
            assertEquals(ImportError.EMPTY_DOCUMENT, (viewModel.state.value.import as ImportUiState.Failed).error)
        }

    @Test
    fun `cancelling stops the import itself`() =
        runTest {
            var cancelled = false
            val importer =
                ScriptedImporter {
                    flow {
                        emit(ImportProgress.Working(ImportStage.DOWNLOADING, null))
                        try {
                            CompletableDeferred<Unit>().await()
                        } finally {
                            cancelled = true
                        }
                    }
                }
            val viewModel = viewModelOf(FakeGraph(), importer)
            viewModel.startImport(ImportRequest.FromUrl("https://exemple.org"))
            assertTrue(viewModel.state.value.import is ImportUiState.Running)
            viewModel.cancelImport()
            assertTrue("the importer's flow was cancelled", cancelled)
            assertEquals(ImportUiState.Idle, viewModel.state.value.import)
        }

    @Test
    fun `rename trims, refuses an empty title, and finish toggles`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)
            viewModel.rename(Samples.NOVEL_ID, "  Nouveau titre  ")
            assertEquals("Nouveau titre", graph.documents.get(Samples.NOVEL_ID)?.title)
            viewModel.rename(Samples.NOVEL_ID, "   ")
            assertEquals("Nouveau titre", graph.documents.get(Samples.NOVEL_ID)?.title)
            viewModel.setFinished(Samples.NOVEL_ID, true)
            assertTrue(graph.documents.get(Samples.NOVEL_ID)?.finishedAt != null)
            viewModel.setFinished(Samples.NOVEL_ID, false)
            assertNull(graph.documents.get(Samples.NOVEL_ID)?.finishedAt)
        }

    @Test
    fun `deleting removes the document and says so`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)
            viewModel.delete(Samples.REPORT_ID)
            assertNull(graph.documents.get(Samples.REPORT_ID))
            assertEquals(2, viewModel.state.value.totalCount)
            assertEquals(Notice.DELETED, viewModel.state.value.notice)
        }

    @Test
    fun `a repository that fails gives a notice instead of a crash`() =
        runTest {
            val graph = FakeGraph()
            val failing =
                object : DocumentRepository by graph.documents {
                    override suspend fun delete(id: String) = throw IllegalStateException("disque plein")
                }
            val viewModel = LibraryViewModel(failing, graph.importer, graph.settings)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
            viewModel.delete(Samples.ARTICLE_ID)
            assertEquals(Notice.ACTION_FAILED, viewModel.state.value.notice)
        }

    @Test
    fun `a parse exception keeps its own error kind`() =
        runTest {
            val importer = ScriptedImporter { flow { throw io.github.benidrissa.lectio.model.DocumentParseException(ImportError.DRM_PROTECTED, "Adobe") } }
            val viewModel = viewModelOf(FakeGraph(), importer)
            viewModel.startImport(ImportRequest.FromUri("content://x/1"))
            val failed = viewModel.state.value.import as ImportUiState.Failed
            assertEquals(ImportError.DRM_PROTECTED, failed.error)
        }

    @Test
    fun `an import goes on and is seen again by a new view model, as when the person leaves the tab and comes back`() =
        runTest {
            val finish = CompletableDeferred<Unit>()
            val importer =
                ScriptedImporter {
                    flow {
                        emit(ImportProgress.Working(ImportStage.OCR, 0.3f))
                        finish.await()
                        emit(ImportProgress.Failed(ImportError.OCR_FAILED))
                    }
                }
            val graph = FakeGraph()
            val first = viewModelOf(graph, importer)
            first.startImport(ImportRequest.FromUri("content://x/gros.pdf"))

            val second = viewModelOf(graph, importer)
            val running = second.state.value.import as ImportUiState.Running
            assertEquals(ImportStage.OCR, running.stage)
            second.startImport(ImportRequest.FromUrl("https://x.org"))
            assertEquals("the second screen cannot start a second import", 1, importer.calls.size)
            assertEquals(Notice.IMPORT_BUSY, second.state.value.notice)

            finish.complete(Unit)
            assertEquals(ImportError.OCR_FAILED, (second.state.value.import as ImportUiState.Failed).error)
            assertEquals(ImportError.OCR_FAILED, (first.state.value.import as ImportUiState.Failed).error)
        }

    @Test
    fun `a long technical detail is shortened and a blank one dropped`() {
        assertNull(cleanDetail("   "))
        assertNull(cleanDetail(null))
        assertEquals("abc", cleanDetail(" abc "))
        assertTrue(cleanDetail("x".repeat(1_000))!!.length <= 201)
    }
}
