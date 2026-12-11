package io.github.benidrissa.lectio.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SettingsHostTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val graph = FakeGraph()
    private var exits = 0

    private fun host(
        start: SettingsPage = SettingsPage.MAIN,
        showBackOnStart: Boolean = true,
        fake: FakeGraph = graph,
    ) {
        compose.show(fake) { SettingsHost(start = start, onExit = { exits++ }, showBackOnStart = showBackOnStart) }
    }

    private fun systemBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.settle()
    }

    private fun assertOn(page: SettingsPage) {
        compose.onNodeWithTag(pageTag(page)).assertExists()
        SettingsPage.entries.filter { it != page }.forEach { compose.onNodeWithTag(pageTag(it)).assertDoesNotExist() }
    }

    @Test
    fun `the main page leads to every page with an icon and one line of state`() {
        host()
        assertOn(SettingsPage.MAIN)
        compose.onNodeWithText("Réglages").assertIsDisplayed()
        val pages = SettingsPage.entries.filter { it != SettingsPage.MAIN }
        assertEquals(11, pages.size)
        pages.forEach { compose.onNodeWithTag(mainRowTag(it)).assertExists() }
        // The state lines of the fake app: no voice chosen, rules without AI, the default theme and reminders.
        compose.onNodeWithText("Aucune voix choisie$NB: l'audio reste désactivé").assertExists()
        compose.onNodeWithText("IA$NB: règles automatiques, sans IA").assertExists()
        compose.onNodeWithText("Système · texte à 100$NB%").assertExists()
        compose.onNodeWithText("Chaque jour à 18${NB}h, si des fiches sont à revoir").assertExists()
        compose.onNodeWithText("Aucune entrée").assertExists()
        compose.onNodeWithText("Google Drive$NB: non connecté").assertExists()
        compose.onNodeWithText("Un fichier chiffré, sans serveur").assertExists()
        compose.onNodeWithText("Niveaux de preuve et références").assertExists()
    }

    @Test
    fun `the state lines follow what changes in the app`() {
        host()
        graph.settings.state.value = graph.settings.state.value.copy(remindersEnabled = false, theme = ThemeMode.SEPIA, wifiOnlyDownloads = false)
        compose.settle()
        compose.onNodeWithText("Désactivés").assertExists()
        compose.onNodeWithText("Sépia · texte à 100$NB%").assertExists()
        compose.onNodeWithText("Vos documents restent sur ce téléphone · téléchargements aussi en données mobiles").assertExists()
    }

    @Test
    fun `the main page names the chosen voice`() {
        host()
        kotlinx.coroutines.runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        compose.settle()
        compose.onNodeWithText("Français$NB: Voix du téléphone (français)").assertExists()
    }

    @Test
    fun `the main page names one voice per language, French first`() {
        host()
        kotlinx.coroutines.runBlocking {
            graph.voices.download("embedded:kokoro-en", allowMetered = true)
            graph.voices.select("embedded:kokoro-en")
            graph.voices.select("system:fr-fr-x-vlf-local")
        }
        compose.settle()
        compose.onNodeWithText("Français$NB: Voix du téléphone (français) · Anglais$NB: Kokoro (anglais)").assertExists()
    }

    @Test
    fun `the main page keeps its line when no voice is chosen`() {
        host()
        compose.onNodeWithText("Aucune voix choisie$NB: l'audio reste désactivé").assertExists()
    }

    @Test
    fun `a page opens from the list and the arrow of the bar goes back`() {
        host()
        compose.tap(mainRowTag(SettingsPage.VOICES))
        assertOn(SettingsPage.VOICES)
        compose.onNodeWithContentDescription("Retour").performClick()
        compose.settle()
        assertOn(SettingsPage.MAIN)
        assertEquals(0, exits)
    }

    @Test
    fun `the system back button goes back one page, then calls onExit`() {
        host()
        compose.tap(mainRowTag(SettingsPage.PRIVACY))
        assertOn(SettingsPage.PRIVACY)
        systemBack()
        assertOn(SettingsPage.MAIN)
        assertEquals(0, exits)
        systemBack()
        assertEquals(1, exits)
    }

    @Test
    fun `every page can be opened from the list and left again`() {
        host()
        SettingsPage.entries.filter { it != SettingsPage.MAIN }.forEach { page ->
            compose.tap(mainRowTag(page))
            assertOn(page)
            systemBack()
            assertOn(SettingsPage.MAIN)
        }
        assertEquals(0, exits)
    }

    @Test
    fun `the app can open directly on the voices`() {
        host(start = SettingsPage.VOICES)
        assertOn(SettingsPage.VOICES)
        compose.onNodeWithTag(voiceGroupTag("fr")).assertExists()
        // Going back from the first page leaves the settings.
        compose.onNodeWithContentDescription("Retour").performClick()
        compose.settle()
        assertEquals(1, exits)
    }

    @Test
    fun `the app can open directly on the sources`() {
        host(start = SettingsPage.SOURCES)
        assertOn(SettingsPage.SOURCES)
        compose.onNodeWithText("Sur quoi s'appuie Lectio$NB?").assertExists()
        systemBack()
        assertEquals(1, exits)
    }

    @Test
    fun `as a main tab the first page has no back arrow, and the system button is left to the app`() {
        host(showBackOnStart = false)
        compose.onNodeWithContentDescription("Retour").assertDoesNotExist()
        assertFalse(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())

        compose.tap(mainRowTag(SettingsPage.AI))
        compose.onNodeWithContentDescription("Retour").assertExists()
        assertTrue(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        systemBack()
        assertOn(SettingsPage.MAIN)
        compose.onNodeWithContentDescription("Retour").assertDoesNotExist()
        assertEquals(0, exits)
    }

    @Test
    fun `with a back arrow on the first page the system button is taken`() {
        host()
        assertTrue(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        compose.onNode(hasContentDescription("Retour")).assertExists()
    }

    @Test
    fun `what was typed for a backup does not outlive the page`() {
        host(start = SettingsPage.MAIN)
        compose.tap(mainRowTag(SettingsPage.BACKUP))
        compose.onNodeWithTag(ExportPasswordTag).performTextInput("secret-12345")
        compose.settle()
        compose.onNodeWithTag(ExportPasswordTag).assert(!isEmptyField)
        systemBack()
        compose.tap(mainRowTag(SettingsPage.BACKUP))
        compose.onNodeWithTag(ExportPasswordTag).assert(isEmptyField)
    }
}
