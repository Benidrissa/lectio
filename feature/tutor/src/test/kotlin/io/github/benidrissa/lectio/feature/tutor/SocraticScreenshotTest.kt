package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.tutor.SocraticUnit
import io.github.benidrissa.lectio.tutor.TutorMessage
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every state of the Socratic tutor, in both themes, on a phone: written to `build/screenshots` to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SocraticScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val numbers = SocraticUnit(key = "0-40", title = "Les nombres décimaux", firstBlock = 0, lastBlock = 40, wordCount = 2_400)
    private val fractions = SocraticUnit(key = "41-90", title = "2.1 Partager en parts égales", parent = "Les fractions", firstBlock = 41, lastBlock = 90, wordCount = 3_100)
    private val operations = SocraticUnit(key = "91-150", title = "", parent = "Les fractions", from = "2.2 Comparer", to = "2.4 Additionner", firstBlock = 91, lastBlock = 150, wordCount = 4_200)
    private val angles = SocraticUnit(key = "151-230", title = "Les angles", part = 1, parts = 2, firstBlock = 151, lastBlock = 230, wordCount = 3_000)

    private val chapters =
        listOf(
            ChapterUi(numbers, ChapterStatus.DONE, idea = 5, ideas = 5),
            ChapterUi(fractions, ChapterStatus.STARTED, idea = 2, ideas = 4),
            ChapterUi(operations),
            ChapterUi(angles),
        )

    private val talk =
        listOf(
            TutorMessage(true, "Ce chapitre parle du partage. On coupe une tarte en quatre parts égales et l'on en mange une. Comment diriez-vous, avec des nombres, ce que vous avez mangé ?"),
            TutorMessage(false, "Un sur quatre"),
            TutorMessage(true, "C'est l'idée. Le livre l'écrit un quart : le nombre du bas dit en combien de parts égales on a coupé. Dans trois cinquièmes, que dit le cinq ?"),
            TutorMessage(false, "Qu'on a coupé en cinq parts"),
        )

    private fun list() = SocraticUi(phase = SocraticPhase.READY, title = "Mathématiques, sixième", chapters = chapters, spentUsd = 0.84)

    private fun open(chapter: OpenChapter) = list().copy(open = chapter)

    private fun shoot(name: String, ui: SocraticUi, draft: String = "", before: () -> Unit = {}) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent { LectioTheme(mode) { SocraticContent(ui = ui, draft = draft, actions = SocraticActions()) } }
        compose.waitForIdle()
        before()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_dark")
    }

    @Test
    fun chapters() = shoot("socratic_chapters", list())

    @Test
    fun allDone() = shoot("socratic_all_done", list().copy(chapters = chapters.map { it.copy(status = ChapterStatus.DONE) }))

    @Test
    fun start() = shoot("socratic_start", open(OpenChapter(operations)))

    @Test
    fun startWithPages() = shoot("socratic_start_pages", open(OpenChapter(fractions, pages = PagesOffer(first = 41, last = 55, bytes = 6_400_000, chosen = true))))

    @Test
    fun startWithPagesBottom() =
        shoot("socratic_start_pages_bottom", open(OpenChapter(fractions, pages = PagesOffer(first = 41, last = 55, bytes = 6_400_000, chosen = true)))) {
            compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(SocraticPagesNoticeTag))
        }

    @Test
    fun startWithoutPages() = shoot("socratic_start_pages_off", open(OpenChapter(fractions, pages = PagesOffer(first = 7, last = 7, bytes = 0, chosen = false))))

    @Test
    fun depositing() = shoot("socratic_depositing", open(OpenChapter(fractions, ChapterStatus.STARTED, waiting = true, depositing = true)))

    @Test
    fun pagesNotCut() =
        shoot(
            "socratic_pages_not_cut",
            open(OpenChapter(fractions, error = TutorError(null, needsSettings = false, kept = false, pages = PagesTrouble.NOT_CUT), pages = PagesOffer(41, 55, 6_400_000, chosen = false))),
        ) {
            compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(TutorErrorTag))
        }

    /** A drawn answer in a file, as the store keeps them. */
    private fun sheet(): String {
        val bitmap = renderDrawing(
            listOf(
                listOf(androidx.compose.ui.geometry.Offset(60f, 60f), androidx.compose.ui.geometry.Offset(120f, 60f)),
                listOf(androidx.compose.ui.geometry.Offset(90f, 30f), androidx.compose.ui.geometry.Offset(90f, 90f)),
                listOf(androidx.compose.ui.geometry.Offset(180f, 50f), androidx.compose.ui.geometry.Offset(240f, 50f)),
                listOf(androidx.compose.ui.geometry.Offset(180f, 70f), androidx.compose.ui.geometry.Offset(240f, 70f)),
                listOf(androidx.compose.ui.geometry.Offset(300f, 30f), androidx.compose.ui.geometry.Offset(300f, 90f)),
            ),
            width = 360,
            height = 120,
            ink = 6f,
        )
        val file = java.io.File(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "sheet-shot.jpg")
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        return file.path
    }

    @Test
    fun answerWithPicture() {
        val path = sheet()
        val messages = talk.take(1) + TutorMessage(false, "Voici mon calcul", picture = path) + TutorMessage(true, "Je lis : un plus un égale un trait. Est-ce bien ce que vous vouliez écrire ?")
        shoot("socratic_answer_picture", open(OpenChapter(fractions, ChapterStatus.STARTED, messages, idea = 2, ideas = 4, picturesLeft = 7, draftPicture = path))) {
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(socraticPictureTag(1))).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test
    fun attachMenu() =
        shoot("socratic_attach_menu", open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4, picturesLeft = 7))) {
            compose.onNodeWithTag(SocraticAttachTag).performClick()
        }

    @Test
    fun drawing() =
        shoot("socratic_drawing", open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4, picturesLeft = 7))) {
            compose.onNodeWithTag(SocraticAttachTag).performClick()
            compose.onNodeWithTag(SocraticAttachDrawTag).performClick()
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Feuille de dessin").performTouchInput {
                down(androidx.compose.ui.geometry.Offset(80f, 120f))
                moveTo(androidx.compose.ui.geometry.Offset(260f, 120f))
                moveTo(androidx.compose.ui.geometry.Offset(260f, 300f))
                up()
            }
        }

    @Test
    fun busyElsewhere() = shoot("socratic_busy_elsewhere", open(OpenChapter(operations)).copy(pending = fractions.key))

    @Test
    fun preparing() = shoot("socratic_preparing", open(OpenChapter(operations, ChapterStatus.STARTED, waiting = true)))

    @Test
    fun conversation() =
        shoot("socratic_conversation", open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4)), draft = "Qu'on a coupé en cinq parts")

    private val voice = VoiceUi(available = true, dictationAvailable = true)

    @Test
    fun voiceReading() =
        shoot("socratic_voice_reading", open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4)).copy(voice = voice.copy(readAloud = true, speaking = 2)))

    @Test
    fun voiceListening() =
        shoot(
            "socratic_voice_listening",
            open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4)).copy(voice = voice.copy(listening = true, partial = "Qu'on a coupé en cinq")),
        )

    @Test
    fun voiceProblems() =
        shoot(
            "socratic_voice_problems",
            open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4))
                .copy(voice = voice.copy(speechProblem = SpeechProblem.NO_VOICE, dictationProblem = DictationProblem.NOTHING_HEARD)),
        )

    @Test
    fun waiting() = shoot("socratic_waiting", open(OpenChapter(fractions, ChapterStatus.STARTED, talk, idea = 2, ideas = 4, waiting = true)))

    @Test
    fun menu() =
        shoot(
            "socratic_menu",
            open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4)),
            before = { compose.onNodeWithTag(SocraticMenuTag).performClick() },
        )

    @Test
    fun failure() =
        shoot(
            "socratic_error",
            open(OpenChapter(fractions, ChapterStatus.STARTED, talk.take(3), idea = 2, ideas = 4, error = TutorError("La clé d'API a été refusée par le service.", needsSettings = true))),
            draft = "Qu'on a coupé en cinq parts",
        )

    @Test
    fun done() =
        shoot(
            "socratic_done",
            open(
                OpenChapter(
                    numbers,
                    ChapterStatus.DONE,
                    listOf(TutorMessage(false, "La virgule sépare les unités des dixièmes."), TutorMessage(true, "Vous tenez la place de la virgule et la lecture des dixièmes. La comparaison de deux décimaux reste fragile.")),
                    idea = 5,
                    ideas = 5,
                    next = fractions.key,
                ),
            ),
        )

    @Test
    fun needsCloud() = shoot("socratic_needs_cloud", SocraticUi(phase = SocraticPhase.NEEDS_CLOUD, title = "Mathématiques, sixième", chapters = chapters))

    @Test
    fun phoneOnly() = shoot("socratic_phone_only", SocraticUi(phase = SocraticPhase.PHONE_ONLY, title = "Mathématiques, sixième", chapters = chapters))
}
