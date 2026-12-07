package io.github.benidrissa.lectio.feature.settings

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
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
class PrivacyDisplayTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private val settings get() = graph.settings.state.value

    private fun open(page: SettingsPage) {
        compose.show(graph) { SettingsHost(start = page) }
    }

    private fun choose(dropdown: String, option: String) {
        compose.onNode(hasContentDescription(dropdown, substring = true)).performScrollTo().performClick()
        compose.settle()
        compose.onNodeWithText(option).performClick()
        compose.settle()
    }

    private fun slide(label: String, value: Float) {
        compose.onNode(hasContentDescription(label)).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        compose.settle()
    }

    // ---- privacy ------------------------------------------------------------------------------------------------------------------

    @Test
    fun `the privacy page says in plain words what stays, what leaves and what is never done`() {
        open(SettingsPage.PRIVACY)
        compose.onNodeWithText("Vos documents sont traités sur ce téléphone.").assertExists()
        compose.onNodeWithText("Pas de compte, pas de statistiques d'usage, pas de publicité.").assertExists()
        compose.onNodeWithText("importer un lien ou un DOI", substring = true).assertExists()
        compose.onNodeWithText("télécharger une voix ou un modèle", substring = true).assertExists()
        compose.onNodeWithText("utiliser l'IA cloud si vous l'avez activée", substring = true).assertExists()
        compose.onNodeWithText("sélecteur du système, fichier par fichier", substring = true).assertExists()
        compose.onNodeWithText("aucun accès au reste de votre Drive", substring = true).assertExists()
        compose.onNodeWithText("verrou numérique (DRM)", substring = true).assertExists()
        compose.onNodeWithText("n'essaie jamais de le contourner", substring = true).assertExists()
        compose.onNodeWithText("désinstallez l'application", substring = true).assertExists()
    }

    @Test
    fun `the Wi-Fi only switch is on by default and persists the choice`() {
        open(SettingsPage.PRIVACY)
        compose.onNodeWithText("Télécharger uniquement en Wi-Fi").assertExists()
        assertTrue(settings.wifiOnlyDownloads)
        compose.tap(WifiOnlyTag)
        assertFalse(settings.wifiOnlyDownloads)
        compose.tap(WifiOnlyTag)
        assertTrue(settings.wifiOnlyDownloads)
    }

    // ---- display ------------------------------------------------------------------------------------------------------------------

    @Test
    fun `the theme is chosen from a drop-down and persists`() {
        open(SettingsPage.DISPLAY)
        compose.onNode(hasContentDescription("Thème: Système")).assertExists()
        choose("Thème", "Sombre")
        assertEquals(ThemeMode.DARK, settings.theme)
        compose.onNode(hasContentDescription("Thème: Sombre")).assertExists()
        choose("Thème", "Sépia")
        assertEquals(ThemeMode.SEPIA, settings.theme)
        choose("Thème", "Clair")
        assertEquals(ThemeMode.LIGHT, settings.theme)
        choose("Thème", "Système")
        assertEquals(ThemeMode.SYSTEM, settings.theme)
    }

    @Test
    fun `a theme saved earlier is the one shown when the page opens`() {
        graph.settings.state.value = AppSettings(theme = ThemeMode.SEPIA)
        open(SettingsPage.DISPLAY)
        compose.onNode(hasContentDescription("Thème: Sépia")).assertExists()
    }

    @Test
    fun `the text size and the line spacing are saved when the slider is released`() {
        open(SettingsPage.DISPLAY)
        slide("Taille du texte", 1.5f)
        assertEquals(1.5f, settings.reader.fontScale, 0.001f)
        slide("Interligne", 1.8f)
        assertEquals(1.8f, settings.reader.lineSpacing, 0.001f)
        // The other reader settings are untouched.
        assertEquals(ReaderSettings().font, settings.reader.font)
        assertEquals(ReaderSettings().keepScreenOn, settings.reader.keepScreenOn)
    }

    @Test
    fun `the sliders keep to the limits of the reader`() {
        open(SettingsPage.DISPLAY)
        slide("Taille du texte", 99f)
        assertEquals(2.0f, settings.reader.fontScale, 0.001f)
        slide("Taille du texte", -5f)
        assertEquals(0.8f, settings.reader.fontScale, 0.001f)
        slide("Interligne", 0f)
        assertEquals(1.2f, settings.reader.lineSpacing, 0.001f)
    }

    @Test
    fun `font, page mode, justification and screen on are saved`() {
        open(SettingsPage.DISPLAY)
        assertEquals(ReaderFont.SERIF, settings.reader.font)
        choose("Police", "Police sans empattements")
        assertEquals(ReaderFont.SANS, settings.reader.font)

        assertFalse(settings.reader.paged)
        choose("Défilement ou pages", "Pages")
        assertTrue(settings.reader.paged)
        choose("Défilement ou pages", "Défilement")
        assertFalse(settings.reader.paged)

        assertFalse(settings.reader.justify)
        compose.tap(JustifyTag)
        assertTrue(settings.reader.justify)

        assertTrue(settings.reader.keepScreenOn)
        compose.tap(KeepScreenOnTag)
        assertFalse(settings.reader.keepScreenOn)
    }

    @Test
    fun `the sample paragraph is on the page`() {
        open(SettingsPage.DISPLAY)
        compose.onNodeWithTag(SampleTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Aperçu").assertExists()
    }

    @Test
    fun `the reading speed is for estimates only, labelled indicative, and never a score`() {
        open(SettingsPage.DISPLAY)
        compose.onNodeWithText("Vitesse de lecture pour les estimations (indicatif)").assertExists()
        compose.onNodeWithText("230 mots/min").assertExists()
        compose.onNodeWithText("Ce n'est ni un score ni un objectif", substring = true).assertExists()
        compose.onNodeWithText("sert uniquement à estimer la durée d'un document", substring = true).assertExists()
        slide("Vitesse de lecture pour les estimations (indicatif)", 300f)
        assertEquals(300, settings.wordsPerMinute)
        compose.onNodeWithText("300 mots/min").assertExists()
        // It stays within a sensible range.
        slide("Vitesse de lecture pour les estimations (indicatif)", 1000f)
        assertEquals(350, settings.wordsPerMinute)
        slide("Vitesse de lecture pour les estimations (indicatif)", 10f)
        assertEquals(150, settings.wordsPerMinute)
    }

    @Test
    fun `a stored speed outside the slider is shown at its edge and left alone until the person moves it`() {
        graph.settings.state.value = AppSettings(wordsPerMinute = 600)
        open(SettingsPage.DISPLAY)
        compose.onNodeWithText("350 mots/min").assertExists()
        assertEquals(600, settings.wordsPerMinute)
    }
}
