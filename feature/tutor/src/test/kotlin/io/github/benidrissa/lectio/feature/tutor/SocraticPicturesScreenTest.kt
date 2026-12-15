package io.github.benidrissa.lectio.feature.tutor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.tutor.SocraticUnit
import io.github.benidrissa.lectio.tutor.TutorMessage
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The picture joined to an answer, on the screen: the button that joins one, the picture that waits, the bubble that shows it, the sheet to draw on. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SocraticPicturesScreenTest {
    @get:Rule val compose = createComposeRule()

    private val unit = SocraticUnit(key = "41-90", title = "2.1 Partager en parts égales", parent = "Les fractions", firstBlock = 41, lastBlock = 90, wordCount = 3_100)
    private val attached = ArrayList<Pair<String, File?>>()
    private var detached = 0
    private var sent = 0

    /** A small picture in a file, as the store keeps them. */
    private fun picture(name: String): String {
        val bitmap = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        for (x in 20 until 100) bitmap.setPixel(x, 45, Color.BLACK)
        val file = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file.path
    }

    private val talk = listOf(TutorMessage(true, "Combien font trois quarts plus un quart ?"))

    private fun show(first: OpenChapter, draft: String = ""): (OpenChapter) -> Unit {
        var open by mutableStateOf(first)
        val actions = SocraticActions(onAttach = { source, file -> attached.add(source to file) }, onDetach = { detached++ }, onSend = { sent++ })
        compose.setContent {
            LectioTheme { SocraticContent(ui = SocraticUi(phase = SocraticPhase.READY, title = "Mathématiques, sixième", chapters = listOf(ChapterUi(unit, ChapterStatus.STARTED)), open = open), draft = draft, actions = actions) }
        }
        compose.waitForIdle()
        return { next -> open = next }
    }

    @Test
    fun `the button offers a photo, a picture of the phone or a drawing, and is off when the chapter allows no more`() {
        val update = show(OpenChapter(unit, ChapterStatus.STARTED, talk, picturesLeft = 3))
        compose.onNodeWithTag(SocraticAttachTag).assertIsEnabled()
        compose.onNodeWithContentDescription("Joindre une image à la réponse").performClick()
        compose.onNodeWithText("Prendre une photo").assertExists()
        compose.onNodeWithText("Choisir une image").assertExists()
        compose.onNodeWithText("Dessiner").assertExists()

        update(OpenChapter(unit, ChapterStatus.STARTED, talk, picturesLeft = 0))
        compose.waitForIdle()
        compose.onNodeWithTag(SocraticAttachTag).assertIsNotEnabled()
        // Nor while the tutor is writing.
        update(OpenChapter(unit, ChapterStatus.STARTED, talk, picturesLeft = 3, waiting = true))
        compose.waitForIdle()
        compose.onNodeWithTag(SocraticAttachTag).assertIsNotEnabled()
    }

    @Test
    fun `a picture that waits is shown beside the field, can be taken back, and is enough to send`() {
        val update = show(OpenChapter(unit, ChapterStatus.STARTED, talk, picturesLeft = 3))
        compose.onNodeWithTag(SocraticDraftPictureTag).assertDoesNotExist()
        compose.onNodeWithTag(TutorSendTag).assertIsNotEnabled()

        update(OpenChapter(unit, ChapterStatus.STARTED, talk, picturesLeft = 3, draftPicture = picture("waiting.jpg")))
        compose.waitForIdle()
        compose.onNodeWithTag(SocraticDraftPictureTag).assertExists()
        compose.onNodeWithText("Cette image partira avec votre message.").assertExists()
        // Nothing typed: the picture alone can go.
        compose.onNodeWithTag(TutorSendTag).assertIsEnabled().performClick()
        assertEquals(1, sent)
        compose.onNodeWithContentDescription("Retirer l'image").performClick()
        assertEquals(1, detached)
    }

    @Test
    fun `a message shows its picture, which a touch opens large, and says when the picture is not on this device`() {
        val messages = talk + TutorMessage(false, "Voici mon calcul", picture = picture("sheet.jpg")) + TutorMessage(true, "Je lis quatre quarts.") + TutorMessage(false, "", pictureMissing = true)
        show(OpenChapter(unit, ChapterStatus.STARTED, messages, picturesLeft = 2))
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag(socraticPictureTag(1))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Voici mon calcul").assertExists()
        compose.onNodeWithText("Image jointe, qui n'est pas sur cet appareil.").assertExists()
        compose.onNodeWithTag(SocraticViewerTag).assertDoesNotExist()
        compose.onNodeWithTag(socraticPictureTag(1)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SocraticViewerTag).assertExists()
    }

    @Test
    fun `a picture that could not be read is said so`() {
        show(OpenChapter(unit, ChapterStatus.STARTED, talk, picturesLeft = 3, pictureProblem = true))
        compose.onNodeWithTag(SocraticPictureNoticeTag).assertExists()
        compose.onNodeWithText("Cette image n'a pas pu être lue ou gardée. Essayez-en une autre.").assertExists()
    }

    @Test
    fun `while a picture is on its way the screen says so`() {
        show(OpenChapter(unit, ChapterStatus.STARTED, talk + TutorMessage(false, "Voici"), waiting = true, sendingPicture = true))
        compose.onNodeWithText("Envoi de l'image…").assertExists()
    }

    @Test
    fun `a drawing is made with the finger, a stroke can be taken back, and the sheet joined is the drawing`() {
        show(OpenChapter(unit, ChapterStatus.STARTED, talk, picturesLeft = 3))
        compose.onNodeWithTag(SocraticAttachTag).performClick()
        compose.onNodeWithTag(SocraticAttachDrawTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SocraticDrawingTag).assertExists()
        // An empty sheet is not an answer.
        compose.onNodeWithTag(SocraticDrawingDoneTag).assertIsNotEnabled()
        compose.onNodeWithTag(SocraticDrawingUndoTag).assertIsNotEnabled()

        val sheet = compose.onNodeWithContentDescription("Feuille de dessin")
        sheet.performTouchInput {
            down(Offset(60f, 80f))
            moveTo(Offset(200f, 80f))
            moveTo(Offset(300f, 160f))
            up()
        }
        sheet.performTouchInput {
            down(Offset(100f, 300f))
            moveTo(Offset(100f, 420f))
            up()
        }
        compose.onNodeWithTag(SocraticDrawingDoneTag).assertIsEnabled()
        // The second stroke is taken back; the first stays.
        compose.onNodeWithTag(SocraticDrawingUndoTag).performClick()
        compose.onNodeWithTag(SocraticDrawingDoneTag).assertIsEnabled().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(SocraticDrawingTag).assertDoesNotExist()
        val (source, file) = attached.single()
        assertNotNull(file)
        assertTrue(source.startsWith("file://"))
        val drawn = android.graphics.BitmapFactory.decodeFile(file!!.path)
        assertNotNull(drawn)
        // Black ink where the finger went, white paper elsewhere, and nothing of the stroke that was taken back.
        assertEquals(Color.BLACK, drawn.getPixel(130, 80))
        assertEquals(Color.WHITE, drawn.getPixel(130, 200))
        assertEquals(Color.WHITE, drawn.getPixel(100, 360))
    }

    @Test
    fun `the drawing is black ink on white paper, a single touch is a dot`() {
        val bitmap = renderDrawing(listOf(listOf(Offset(10f, 10f), Offset(90f, 10f)), listOf(Offset(50f, 60f)), emptyList()), width = 100, height = 80, ink = 6f)
        assertEquals(100 to 80, bitmap.width to bitmap.height)
        assertEquals(Color.BLACK, bitmap.getPixel(50, 10))
        assertEquals(Color.BLACK, bitmap.getPixel(50, 60))
        assertEquals(Color.WHITE, bitmap.getPixel(50, 35))
        assertEquals(Color.WHITE, bitmap.getPixel(5, 75))
        // A sheet that has no size yet still gives a picture, not a crash.
        assertEquals(1, renderDrawing(emptyList(), 0, 0, 6f).width)
    }
}
