package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.UnavailableTranslator
import io.github.benidrissa.lectio.translate.LectioTranslator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The graph's translator is the real engine, built once, reading and writing inside the documents' own directories. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AppGraphTranslatorTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private lateinit var root: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        root = folder.newFolder("lectio")
        graph = AppGraph(context, NotificationGate(context)) { LectioData.createForTest(context, root) }
    }

    @Test
    fun `the translator is the real engine, and one for the whole app`() {
        assertTrue(graph.translator is LectioTranslator)
        assertNotSame(UnavailableTranslator, graph.translator)
        assertSame(graph.translator, graph.translator)
    }

    @Test
    fun `the translator is only built when something asks for it`() {
        assertFalse(graph.isAiCreated)
        assertNotNull(graph.coach)
        assertFalse("the coach alone builds neither the model nor the translator", graph.isAiCreated)
    }

    @Test
    fun `what is stored is found, counted and cleared in the document's own directory`() =
        runBlocking {
            val text = "Titre\n\nUn premier paragraphe assez long pour être gardé par l'importateur, avec quelques mots de plus.\n\nUn second paragraphe, tout aussi court."
            val last = withTimeout(60_000) { graph.importer.importText("Notes", text).first { it is ImportProgress.Done || it is ImportProgress.Failed } }
            val id = (last as ImportProgress.Done).document.id
            val translations = File(root, "documents/$id/translations")
            assertEquals(0L, graph.translator.storedBytes())

            File(translations, "fr_to_en/cloud").mkdirs()
            File(translations, "fr_to_en/cloud/0.json").writeText("{}")
            assertEquals(2L, graph.translator.storedBytes())

            graph.translator.clear(null)
            assertEquals(0L, graph.translator.storedBytes())

            File(translations, "fr_to_en/cloud").mkdirs()
            File(translations, "fr_to_en/cloud/0.json").writeText("{}")
            graph.documents.delete(id)
            assertFalse("deleting the document deletes its translations", translations.exists())
        }

    private fun assertNotNull(value: Any?) = org.junit.Assert.assertNotNull(value)
}
