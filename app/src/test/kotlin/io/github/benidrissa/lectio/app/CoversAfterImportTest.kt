package io.github.benidrissa.lectio.app

import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search for a cover that follows an import: only where the person turned it on, and never in the way of the import. */
@OptIn(ExperimentalCoroutinesApi::class)
class CoversAfterImportTest {
    private val graph = FakeGraph(emptyList()).apply { covers.searchResult = CoverSearch.Found(listOf(CoverCandidate("7", "Un livre")), byIsbn = true) }

    @Test
    fun `nothing is looked up until the person turns it on`() = runTest {
        val importer = CoversAfterImport(graph.importer, { graph.covers }, { graph.settings }, backgroundScope)
        val events = importer.importUrl("https://exemple.org/livre.pdf").toList()
        assertTrue(events.last() is ImportProgress.Done)
        testScheduler.advanceUntilIdle()
        assertTrue(graph.covers.calls.isEmpty())
        assertFalse(graph.documents.all.value.single().coverChosen)
    }

    @Test
    fun `turned on, each import is followed by the search for its cover, whatever way the document came in`() = runTest(UnconfinedTestDispatcher()) {
        graph.settings.update { it.copy(coverLookup = true) }
        val importer = CoversAfterImport(graph.importer, { graph.covers }, { graph.settings }, backgroundScope)

        val first = importer.importUrl("https://exemple.org/livre.pdf").toList().last() as ImportProgress.Done
        assertEquals(listOf("isbn ${first.document.id}", "candidate ${first.document.id} 7"), graph.covers.calls)
        assertTrue(graph.documents.get(first.document.id)!!.coverChosen)

        val second = importer.importUri("content://x/1").toList().last() as ImportProgress.Done
        val third = importer.importText("Notes", "Un texte collé.").toList().last() as ImportProgress.Done
        assertEquals(listOf(first, second, third).map { "isbn ${it.document.id}" }, graph.covers.calls.filter { it.startsWith("isbn") })

        // Turned off again: the very next import is followed by nothing.
        graph.settings.update { it.copy(coverLookup = false) }
        importer.importUrl("https://exemple.org/autre.pdf").toList()
        assertEquals(3, graph.covers.calls.count { it.startsWith("isbn") })
    }

    @Test
    fun `an import that fails is followed by nothing, and the events of an import are passed on as they are`() = runTest(UnconfinedTestDispatcher()) {
        graph.settings.update { it.copy(coverLookup = true) }
        graph.importer.failure = ImportProgress.Failed(ImportError.NETWORK)
        val importer = CoversAfterImport(graph.importer, { graph.covers }, { graph.settings }, backgroundScope)
        val plain = graph.importer.importUrl("https://exemple.org/a.pdf").toList()
        assertEquals(plain, importer.importUrl("https://exemple.org/a.pdf").toList())
        assertTrue(graph.covers.calls.isEmpty())
    }
}
