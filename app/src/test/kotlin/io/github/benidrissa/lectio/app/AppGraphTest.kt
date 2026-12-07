package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ReadingPlan
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The real graph over a temporary directory: the modules fit together, and nothing heavy is built before it is needed. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AppGraphTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var graph: AppGraph

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        graph = AppGraph(context, NotificationGate(context)) { LectioData.createForTest(context, folder.newFolder("lectio")) }
    }

    @Test
    fun `the graph builds, and the model is not touched until it is needed`() {
        assertFalse(graph.isAiCreated)
        // Told to free memory before anything ran: nothing is built just for that.
        graph.trimMemory()
        assertFalse(graph.isAiCreated)
        assertNotNull(graph.coach)
        assertNotNull(graph.importer)
        assertNotNull(graph.sessions)
    }

    @Test
    fun `the library starts empty and the settings have their defaults`() =
        runBlocking {
            assertEquals(emptyList<Any>(), graph.documents.observeAll().first())
            assertEquals(AppSettings(), graph.settings.current())
            assertEquals(0, graph.reviews.dueCount(System.currentTimeMillis()))
        }

    @Test
    fun `the questions and the recall are wired over the same library and model`() {
        assertNotNull(graph.questions)
        assertNotNull(graph.recall)
        assertTrue(graph.isAiCreated)
        runBlocking { assertEquals(AiEngineKind.RULES, graph.questions.engine()) }
    }

    @Test
    fun `the voice, the player and the dictation come from the speech module`() {
        assertEquals(AudioStatus.IDLE, graph.audio.state.value.status)
        assertNotNull(graph.voices.voices.value)
        assertNotNull(graph.dictation)
    }

    @Test
    fun `a text imported through the real graph reaches the library with its content, and a session can be started on it`() =
        runBlocking {
            val text =
                """
                La lecture active

                Lire un texte pour le comprendre demande autre chose que de passer les yeux sur les lignes. Les études sur la mémoire montrent que se poser des questions avant de lire, puis se rappeler ce que l'on a retenu, aide davantage que relire.

                Se poser des questions

                Avant de lire un chapitre, on peut se demander ce qu'il va nous apprendre. Même une réponse fausse prépare l'attention aux passages qui comptent. Cet effet est plus fort pour ce sur quoi portent les questions.

                Se rappeler

                Après la lecture, fermer le texte et écrire ce dont on se souvient oblige le cerveau à rechercher l'information. C'est un effort, et c'est cet effort qui fixe les idées. Les révisions espacées prolongent l'effet dans le temps.
                """.trimIndent()
            val last = withTimeout(60_000) { graph.importer.importText("Notes sur la lecture", text).first { it is ImportProgress.Done || it is ImportProgress.Failed } }
            assertTrue("The import ended with $last", last is ImportProgress.Done)
            val document = (last as ImportProgress.Done).document

            assertEquals(document.id, graph.documents.observeAll().first().single().id)
            val content = graph.documents.content(document.id)
            assertTrue(content.blocks.size >= 3)
            assertTrue(content.blocks.any { it.text.contains("mémoire") })

            val session = graph.sessions.start(document.id, document.docType, Goal.RETAIN, 15, ReadingPlan(prequestions = true), null)
            assertEquals(session.id, graph.sessions.unfinished(document.id)?.id)
        }
}
