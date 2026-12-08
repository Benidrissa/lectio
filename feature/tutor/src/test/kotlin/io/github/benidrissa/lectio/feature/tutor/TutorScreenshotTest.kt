package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.tutor.TutorMessage
import io.github.benidrissa.lectio.tutor.TutorPassages
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every state of the tutor, in both themes, on a phone: written to `build/screenshots` to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class TutorScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val passage = TutorPassages.of(Samples.article().title, Samples.articleContent(), 1, 2)

    private val talk =
        listOf(
            TutorMessage(false, "Je ne comprends pas ce passage."),
            TutorMessage(true, "Commençons par ce que vous en retenez. Que dit la première phrase, avec vos mots ?"),
            TutorMessage(false, "Que survoler un texte aide à le comprendre ensuite."),
            TutorMessage(true, "C'est bien l'idée. D'après le passage, qu'est-ce que le survol apporte que la lecture ligne à ligne ne donne pas tout de suite ?"),
        )

    private fun ready(messages: List<TutorMessage> = emptyList()) =
        TutorUi(phase = TutorPhase.READY, passage = passage, messages = messages, limit = 8, remaining = 8 - messages.count { !it.fromTutor })

    private fun shoot(name: String, before: () -> Unit = {}, draft: String = "", ui: TutorUi) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { LectioTheme(mode) { Content(ui, draft) } }
        compose.waitForIdle()
        before()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_dark")
    }

    @Composable
    private fun Content(ui: TutorUi, draft: String) =
        TutorContent(ui = ui, draft = draft, onDraft = {}, onSend = {}, onStart = {}, onRestart = {}, onDismissError = {}, onOpenAiSettings = {}, onBack = {})

    @Test
    fun start() = shoot("tutor_start", ui = ready())

    @Test
    fun opening() =
        shoot("tutor_opening", ui = ready().copy(opening = TutorOpening("Qu'améliore le survol, d'après les trois expériences ?", "La mémoire des détails")))

    @Test
    fun conversation() = shoot("tutor_conversation", draft = "Une vue d'ensemble", ui = ready(talk))

    @Test
    fun waiting() = shoot("tutor_waiting", ui = ready(talk.take(3)).copy(waiting = true))

    @Test
    fun passageOpen() = shoot("tutor_passage_open", before = { compose.onNodeWithTag(TutorPassageTag).performClick() }, ui = ready(talk.take(2)))

    @Test
    fun failure() =
        shoot(
            "tutor_error",
            draft = "Une vue d'ensemble",
            ui = ready(talk.take(2)).copy(error = TutorError("La clé d'API a été refusée par le service.", needsSettings = true)),
        )

    @Test
    fun over() = shoot("tutor_over", ui = ready(talk).copy(remaining = 0))

    @Test
    fun needsAi() = shoot("tutor_needs_ai", ui = TutorUi(phase = TutorPhase.NEEDS_AI, passage = passage, limit = 8, remaining = 8))
}
