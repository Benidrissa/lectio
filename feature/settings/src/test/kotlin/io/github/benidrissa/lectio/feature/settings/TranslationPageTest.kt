package io.github.benidrissa.lectio.feature.settings

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.EnglishVariant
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
class TranslationPageTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private val translation get() = graph.settings.state.value.translation
    private var shown = false

    private fun open(page: SettingsPage = SettingsPage.TRANSLATION) {
        compose.show(graph) { SettingsHost(start = page) }
        shown = true
    }

    private fun status(change: (AiStatus) -> AiStatus) {
        graph.ai.set(change(graph.ai.status.value))
        if (shown) compose.settle()
    }

    private fun choose(dropdown: String, option: String) {
        compose.onNode(hasContentDescription(dropdown, substring = true)).performScrollTo().performClick()
        compose.settle()
        compose.onNodeWithText(option).performClick()
        compose.settle()
    }

    @Test
    fun `the main page has its own entry with the engine in one line, and it opens the page`() {
        open(SettingsPage.MAIN)
        compose.onNodeWithTag(mainRowTag(SettingsPage.TRANSLATION)).assertExists()
        compose.onNodeWithText("Claude, avec votre clé").assertExists()
        graph.settings.state.value = graph.settings.state.value.copy(translation = translation.copy(phoneOnly = true))
        compose.settle()
        compose.onNodeWithText("Modèle du téléphone seulement").assertExists()
        compose.tap(mainRowTag(SettingsPage.TRANSLATION))
        compose.onNodeWithTag(pageTag(SettingsPage.TRANSLATION)).assertExists()
    }

    @Test
    fun `the page opens with the honest note and the cost line`() {
        open()
        compose.onNodeWithText("Traduction automatique${NB}: elle peut contenir des erreurs. En cas de doute, le texte original fait foi.").assertExists()
        compose.onNodeWithText("La traduction est facturée par Anthropic sur votre clé${NB}: comptez quelques centimes de dollar par page.").assertExists()
    }

    @Test
    fun `there is no way to translate a whole document`() {
        open()
        compose.onNodeWithText("document entier", substring = true).assertExists()
        compose.onNodeWithText("Tout traduire", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun `the engine is chosen from a drop-down and saved`() {
        open()
        compose.onNode(hasContentDescription("Moteur: Claude, avec votre clé", substring = true)).assertExists()
        choose("Moteur", "Modèle du téléphone seulement")
        assertTrue(translation.phoneOnly)
        choose("Moteur", "Claude, avec votre clé")
        assertFalse(translation.phoneOnly)
    }

    @Test
    fun `the page says what is missing for the cloud and leads to the AI page`() {
        open()
        compose.onNodeWithText("Il manque votre clé Anthropic.").assertExists()
        status { it.copy(cloudKeySet = true) }
        compose.onNodeWithText("Il manque votre accord pour envoyer des passages à Anthropic.").assertExists()
        status { it.copy(cloudConsent = true) }
        compose.onNodeWithText("Prêt${NB}: votre clé et votre accord sont enregistrés.").assertExists()
        compose.onNodeWithTag(TranslationOpenAiTag).assertDoesNotExist()

        status { it.copy(cloudKeySet = false) }
        compose.tap(TranslationOpenAiTag)
        compose.onNodeWithTag(pageTag(SettingsPage.AI)).assertExists()
    }

    @Test
    fun `without a key the page says the phone translates meanwhile when a model is installed, and that nothing can otherwise`() {
        open()
        compose.onNodeWithTag(TranslationEngineMeanwhileTag).assertExists()
        compose.onNodeWithText("Rien ne peut traduire pour l'instant. Ajoutez votre clé et votre accord, ou installez un modèle sur le téléphone.").assertExists()
        compose.onNodeWithTag(TranslationOpenAiTag).assertExists()
        status { it.copy(installedModel = graph.ai.catalog.first()) }
        compose.onNodeWithText("Le modèle du téléphone traduit en attendant${NB}: la qualité est nettement inférieure à celle de Claude.").assertExists()
        compose.onNodeWithTag(TranslationOpenAiTag).assertExists()
        status { it.copy(cloudKeySet = true, cloudConsent = true) }
        compose.onNodeWithTag(TranslationEngineMeanwhileTag).assertDoesNotExist()
        compose.onNodeWithTag(TranslationOpenAiTag).assertDoesNotExist()
    }

    @Test
    fun `the cloud option says in one line that the phone translates without a key`() {
        open()
        compose.onNodeWithText("La meilleure qualité. Les passages que vous lisez sont envoyés à Anthropic. Sans clé, le modèle du téléphone traduit, s'il est installé.").assertExists()
    }

    @Test
    fun `with the phone only, the page asks for an installed model`() {
        open()
        choose("Moteur", "Modèle du téléphone seulement")
        compose.onNodeWithText("Aucun modèle n'est installé sur le téléphone.").assertExists()
        compose.onNodeWithTag(TranslationOpenAiTag).assertExists()
        status { it.copy(installedModel = graph.ai.catalog.first()) }
        compose.onNodeWithText("Prêt${NB}: un modèle est installé sur le téléphone.").assertExists()
        compose.onNodeWithTag(TranslationOpenAiTag).assertDoesNotExist()
    }

    @Test
    fun `reading ahead is a switch that is on by default`() {
        open()
        compose.onNodeWithText("Environ trois ou quatre pages d'avance. Un passage que vous n'ouvrez pas n'est pas traduit.").assertExists()
        assertTrue(translation.readAhead)
        compose.tap(TranslationAheadTag)
        assertFalse(translation.readAhead)
        compose.tap(TranslationAheadTag)
        assertTrue(translation.readAhead)
    }

    @Test
    fun `the English is British or American`() {
        open()
        assertEquals(EnglishVariant.BRITISH, translation.english)
        choose("Anglais", "Américain")
        assertEquals(EnglishVariant.AMERICAN, translation.english)
        choose("Anglais", "Britannique")
        assertEquals(EnglishVariant.BRITISH, translation.english)
    }

    @Test
    fun `the spending pause offers 1, 2, 5 and 20 dollars and keeps the other choices`() {
        open()
        assertEquals(2, translation.spendingStepUsd)
        compose.onNodeWithText("Pour chaque document, la traduction s'arrête et vous demande chaque fois qu'il a coûté ce montant de plus.").assertExists()
        for (step in listOf(5, 20, 1, 2)) {
            choose("Pause de dépense", "$step${NB}$")
            assertEquals(step, translation.spendingStepUsd)
        }
        assertTrue(translation.readAhead)
        assertFalse(translation.phoneOnly)
    }

    @Test
    fun `the stored translations are measured and erased after a confirmation`() {
        graph.translator.stored = 3L * 1024 * 1024
        open()
        compose.onNodeWithText("Espace utilisé${NB}: 3${NB}Mo").assertExists()
        compose.onNodeWithText("Les traductions enregistrées sont supprimées avec leur document. Avec la synchronisation, elles suivent vos autres appareils.").assertExists()

        // Cancelling erases nothing.
        compose.tap(TranslationClearTag)
        compose.onNodeWithText("Effacer les traductions${NB}?").assertExists()
        compose.onNodeWithText("Annuler").performClick()
        compose.settle()
        assertFalse(graph.translator.calls.any { it.startsWith("clear") })
        compose.onNodeWithText("Espace utilisé${NB}: 3${NB}Mo").assertExists()

        compose.tap(TranslationClearTag)
        compose.onNodeWithTag(TranslationClearConfirmTag).performClick()
        compose.settle()
        assertEquals(listOf("clear null"), graph.translator.calls.filter { it.startsWith("clear") })
        compose.onNodeWithText("Aucune traduction enregistrée.").assertExists()
        compose.onNodeWithTag(TranslationClearTag).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `the erase button is available when something is stored`() {
        graph.translator.stored = 10L * 1024 * 1024
        open()
        compose.onNodeWithTag(TranslationClearTag).performScrollTo().assertIsEnabled()
    }
}
