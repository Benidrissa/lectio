package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.model.ImportProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The real screens over the real graph, on the JVM: import a small text, open it, « Commencer », then destroy the activity while the
 * session is opening. The navigation component must not crash in `onDestroy` (a CI device run once did).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class RealScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val text =
        """
        La lecture active

        Lire pour comprendre demande autre chose que de passer les yeux sur les lignes. Les études sur la mémoire montrent que se poser des questions avant de lire aide à retenir.

        Se rappeler

        Après la lecture, fermer le texte et écrire ce dont on se souvient oblige le cerveau à rechercher l'information. Les révisions espacées prolongent l'effet dans le temps.
        """.trimIndent()

    private fun clickable(label: String) = hasText(label) and hasClickAction()

    @Test
    fun `destroying the activity right after Commencer leaves no half-created entry`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = AppGraph(context, NotificationGate(context)) { LectioData.createForTest(context, folder.newFolder("lectio")) }
        val last = runBlocking { withTimeout(60_000) { graph.importer.importText("Notes sur la lecture", text).first { it is ImportProgress.Done || it is ImportProgress.Failed } } }
        assertTrue("Import: $last", last is ImportProgress.Done)

        compose.setContent { LectioApp(graph = graph, gate = NotificationGate(context)) }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Notes sur la lecture", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText("Notes sur la lecture", substring = true) and hasClickAction())[0].performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(clickable("Commencer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(clickable("Commencer"))[0].performClick()
        // No waiting: the activity goes away while the session is being opened.
        compose.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
    }
}
