package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The explanation shown when the voice cannot read the document: it names the language, and asks for it when the import could not tell. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class NoVoiceSheetTest {
    @get:Rule val compose = createComposeRule()

    private val englishWithFrenchVoice = VoiceReadiness(AudioAvailability.NEEDS_DOWNLOAD, "en", listOf("fr"))
    private val unknownWithTwoVoices = VoiceReadiness(AudioAvailability.NEEDS_LANGUAGE, "", listOf("fr", "en"))
    private val unknownWithoutVoice = VoiceReadiness(AudioAvailability.NEEDS_DOWNLOAD, "", emptyList())
    private val chosenVoiceMissing = VoiceReadiness(AudioAvailability.NEEDS_DOWNLOAD, "fr", emptyList(), chosenVoiceMissing = true)
    private val englishToAcceptWithFrenchVoice = VoiceReadiness(AudioAvailability.NEEDS_VALIDATION, "en", listOf("fr"))
    private val unknownWithVoicesToAccept = VoiceReadiness(AudioAvailability.NEEDS_VALIDATION, "", emptyList())

    private val chosen = ArrayList<String>()

    private fun show(readiness: VoiceReadiness, theme: ThemeMode = ThemeMode.DARK) {
        val graph = FakeGraph()
        compose.setContent {
            Themed(graph, theme) {
                NoVoiceSheet(readiness, onChooseVoice = {}, onDocumentLanguage = { chosen.add(it) }, onDismiss = {})
            }
        }
        compose.waitForIdle()
    }

    private fun hasSubstring(text: String) = hasText(text, substring = true)

    private fun shoot(name: String, readiness: VoiceReadiness, theme: ThemeMode) {
        show(readiness, theme)
        compose.onRoot().saveScreenshot("reader_novoice_language_${name}_${theme.name.lowercase()}")
    }

    @Test
    fun anEnglishDocumentWithOnlyAFrenchVoiceSaysSo() {
        show(englishWithFrenchVoice)
        compose.onNodeWithText("Aucune voix n'est prête pour lire en anglais").assertIsDisplayed()
        compose.onNode(hasSubstring("Vous avez choisi une voix pour lire en français, pas en anglais")).assertIsDisplayed()
        // A language the import recognised is not corrected from here: the list is only for a language that is not known.
        assertFalse(compose.exists("reader_novoice_language"))
    }

    @Test
    fun anUnknownLanguageWithTwoVoicesAsksWhichOne() {
        show(unknownWithTwoVoices)
        compose.onNodeWithText("La langue de ce document n'a pas été reconnue").assertIsDisplayed()
        compose.onNode(hasSubstring("Indiquez-la ci-dessous")).assertIsDisplayed()
        compose.onNodeWithContentDescription("Langue du document", substring = true).assertIsDisplayed()
    }

    @Test
    fun anUnknownLanguageWithoutVoiceAsksForAVoiceAndOffersNoLanguage() {
        show(unknownWithoutVoice)
        compose.onNodeWithText("La langue de ce document n'a pas été reconnue").assertIsDisplayed()
        compose.onNode(hasSubstring("Choisissez une voix")).assertIsDisplayed()
        assertFalse(compose.exists("reader_novoice_language"))
    }

    @Test
    fun aChosenVoiceThatCannotSpeakNowIsSaidWithoutClaimingItHasLeft() {
        // The voice may have left the phone, or its engine may not have answered: the sentence holds in both cases.
        show(chosenVoiceMissing)
        compose.onNodeWithText("Aucune voix n'est prête pour lire en français").assertIsDisplayed()
        compose.onNode(hasSubstring("La voix que vous aviez choisie pour cette langue n'est pas disponible pour le moment")).assertIsDisplayed()
        assertFalse(compose.exists("reader_novoice_language"))
    }

    @Test
    fun voicesThatWaitToBeAcceptedAreNamedByTheirLanguageNextToAVoiceChosenForAnotherOne() {
        // "You chose a voice for French" followed by "none was accepted yet" would contradict itself without the language.
        show(englishToAcceptWithFrenchVoice)
        compose.onNode(hasSubstring("Vous avez choisi une voix pour lire en français, pas en anglais")).assertIsDisplayed()
        compose.onNode(hasSubstring("Des voix sont présentes sur le téléphone pour lire en anglais")).assertIsDisplayed()
    }

    @Test
    fun voicesThatWaitToBeAcceptedForAnUnknownLanguageKeepTheGeneralSentence() {
        show(unknownWithVoicesToAccept)
        compose.onNodeWithText("La langue de ce document n'a pas été reconnue").assertIsDisplayed()
        compose.onNode(hasSubstring("Des voix sont présentes sur le téléphone, mais")).assertIsDisplayed()
        assertFalse(compose.exists("reader_novoice_language"))
    }

    @Test
    fun choosingFrenchInTheDropdownSaysTheLanguageOfADocumentWhoseLanguageIsUnknown() {
        show(unknownWithTwoVoices)
        compose.onNodeWithContentDescription("Langue du document", substring = true).performClick()
        compose.onNodeWithText("Français").performClick()
        assertEquals(listOf("fr"), chosen)
    }

    @Test fun screenshotEnglishWithFrenchVoiceDark() = shoot("english_french_voice", englishWithFrenchVoice, ThemeMode.DARK)

    @Test fun screenshotEnglishWithFrenchVoiceLight() = shoot("english_french_voice", englishWithFrenchVoice, ThemeMode.LIGHT)

    @Test fun screenshotUnknownWithTwoVoicesDark() = shoot("unknown_two_voices", unknownWithTwoVoices, ThemeMode.DARK)

    @Test fun screenshotUnknownWithTwoVoicesLight() = shoot("unknown_two_voices", unknownWithTwoVoices, ThemeMode.LIGHT)
}
