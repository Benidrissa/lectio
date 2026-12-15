package io.github.benidrissa.lectio.app

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import io.github.benidrissa.lectio.app.navigation.Screens
import io.github.benidrissa.lectio.feature.feed.FluxReminders
import io.github.benidrissa.lectio.feature.feed.FluxTutorInvite
import io.github.benidrissa.lectio.feature.library.ImportRequest
import io.github.benidrissa.lectio.feature.reader.ReaderExit
import io.github.benidrissa.lectio.feature.settings.SettingsPage
import java.io.File

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** What a stand-in screen shows: its name (tag `screen:<name>`), what it was given, and a button for each way out (tag `action:<label>`). */
@Composable
private fun Stub(name: String, details: String, actions: List<Pair<String, () -> Unit>>, modifier: Modifier) {
    Column(modifier.testTag("screen:$name")) {
        Text("$name $details", modifier = Modifier.testTag("details:$name"))
        for ((label, run) in actions) {
            Button(onClick = run, modifier = Modifier.testTag("action:$label")) { Text(label) }
        }
    }
}

/**
 * Stand-ins for the screens of the feature modules, so that the navigation and the session flow are tested alone: each one only
 * says where it is and offers the buttons that the real screen has as ways out.
 */
internal class StubScreens(
    /** The id that « Commencer » on the document sheet reports. */
    var sessionToStart: Long = 1L,
) : Screens {
    var consumedImports = 0

    /** False for a Flux that never finishes its first load: it then never reports a good start. */
    var fluxLoads = true

    /** What Flux hands over when « En parler avec le tuteur » is touched; null answer: « Je ne sais pas ». */
    var resistingIdea = FluxTutorInvite("doc-article", 4, "Que garde la mémoire de travail ?", "Tout, pour toujours")

    @Composable
    override fun FeedTab(
        available: Boolean,
        onOpenLibrary: () -> Unit,
        onOpenDocument: (documentId: String) -> Unit,
        onOpenSettings: () -> Unit,
        onFirstFrame: () -> Unit,
        reminders: FluxReminders?,
        onOpenTutor: (FluxTutorInvite) -> Unit,
        modifier: Modifier,
    ) {
        LaunchedEffect(Unit) { if (fluxLoads) onFirstFrame() }
        Stub(
            "feed",
            "available=$available",
            listOf(
                "open-library" to onOpenLibrary,
                "open-document" to { onOpenDocument("doc-article") },
                "open-settings" to onOpenSettings,
                "open-tutor" to { onOpenTutor(resistingIdea) },
            ),
            modifier,
        )
    }

    @Composable
    override fun LibraryTab(
        onOpenDocument: (documentId: String) -> Unit,
        pendingImport: ImportRequest?,
        onImportConsumed: () -> Unit,
        modifier: Modifier,
    ) = Stub(
        "library",
        "pending=$pendingImport",
        listOf(
            "open-article" to { onOpenDocument("doc-article") },
            "consume-import" to {
                consumedImports++
                onImportConsumed()
            },
        ),
        modifier,
    )

    @Composable
    override fun ReviewsTab(
        onOpenPassage: (documentId: String, block: Int) -> Unit,
        onOpenSources: () -> Unit,
        onOpenVoices: () -> Unit,
        modifier: Modifier,
    ) = Stub(
        "reviews",
        "",
        listOf("passage" to { onOpenPassage("doc-article", 3) }, "sources" to onOpenSources, "voices" to onOpenVoices),
        modifier,
    )

    @Composable
    override fun ProgressTab(onOpenReviews: () -> Unit, onOpenSources: () -> Unit, modifier: Modifier) =
        Stub("progress", "", listOf("reviews" to onOpenReviews, "sources" to onOpenSources), modifier)

    @Composable
    override fun SettingsTab(modifier: Modifier) = Stub("settings", "", emptyList(), modifier)

    @Composable
    override fun SettingsAt(page: SettingsPage, onExit: () -> Unit, modifier: Modifier) =
        Stub("settings-page", "page=$page", listOf("exit" to onExit), modifier)

    @Composable
    override fun DocumentSheet(
        documentId: String,
        onStart: (sessionId: Long) -> Unit,
        onOpenSources: () -> Unit,
        onOpenSocratic: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = Stub(
        "document",
        "doc=$documentId",
        listOf("start" to { onStart(sessionToStart) }, "sources" to onOpenSources, "socratic" to onOpenSocratic, "back" to onBack),
        modifier,
    )

    @Composable
    override fun Socratic(
        documentId: String,
        onOpenAiSettings: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenVoices: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = Stub(
        "socratic",
        "doc=$documentId",
        listOf("ai-settings" to onOpenAiSettings, "passage" to { onOpenPassage(12) }, "voices" to onOpenVoices, "back" to onBack),
        modifier,
    )

    @Composable
    override fun PreQuestions(
        documentId: String,
        sessionId: Long?,
        onDone: () -> Unit,
        onOpenSources: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = Stub("prequestions", "doc=$documentId session=$sessionId", listOf("done" to onDone, "back" to onBack), modifier)

    @Composable
    override fun Reader(
        documentId: String,
        sessionId: Long?,
        startBlock: Int?,
        onExit: (ReaderExit) -> Unit,
        onOpenVoices: () -> Unit,
        onOpenSources: () -> Unit,
        onOpenTutor: (firstBlock: Int, lastBlock: Int) -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = Stub(
        "reader",
        "doc=$documentId session=$sessionId block=$startBlock",
        listOf(
            "exit-done" to { onExit(ReaderExit.DONE) },
            "exit-recall" to { onExit(ReaderExit.RECALL) },
            "exit-questions" to { onExit(ReaderExit.QUESTIONS) },
            "voices" to onOpenVoices,
            "tutor" to { onOpenTutor(3, 5) },
            "back" to onBack,
        ),
        modifier,
    )

    @Composable
    override fun Tutor(
        documentId: String,
        firstBlock: Int,
        lastBlock: Int,
        question: String?,
        given: String?,
        onOpenAiSettings: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = Stub(
        "tutor",
        "doc=$documentId first=$firstBlock last=$lastBlock question=$question given=$given",
        listOf("ai-settings" to onOpenAiSettings, "back" to onBack),
        modifier,
    )

    @Composable
    override fun Recall(
        documentId: String,
        sessionId: Long?,
        onDone: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenSources: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = Stub(
        "recall",
        "doc=$documentId session=$sessionId",
        listOf("done" to onDone, "passage" to { onOpenPassage(7) }, "back" to onBack),
        modifier,
    )

    @Composable
    override fun WrapUp(
        documentId: String,
        sessionId: Long?,
        onFinished: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenSources: () -> Unit,
        modifier: Modifier,
    ) = Stub("wrapup", "doc=$documentId session=$sessionId", listOf("finished" to onFinished, "passage" to { onOpenPassage(7) }), modifier)
}
