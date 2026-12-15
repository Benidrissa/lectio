package io.github.benidrissa.lectio.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.benidrissa.lectio.feature.document.DocumentScreen
import io.github.benidrissa.lectio.feature.feed.FluxReminders
import io.github.benidrissa.lectio.feature.feed.FluxScreen
import io.github.benidrissa.lectio.feature.feed.FluxTutorInvite
import io.github.benidrissa.lectio.feature.feed.FluxUnavailable
import io.github.benidrissa.lectio.feature.library.ImportRequest
import io.github.benidrissa.lectio.feature.library.LibraryScreen
import io.github.benidrissa.lectio.feature.player.AudioMiniBar
import io.github.benidrissa.lectio.feature.player.AudioPlayerSheet
import io.github.benidrissa.lectio.feature.practice.PreQuestionsScreen
import io.github.benidrissa.lectio.feature.practice.RecallScreen
import io.github.benidrissa.lectio.feature.practice.WrapUpScreen
import io.github.benidrissa.lectio.feature.progress.ProgressScreen
import io.github.benidrissa.lectio.feature.reader.ReaderExit
import io.github.benidrissa.lectio.feature.reader.ReaderScreen
import io.github.benidrissa.lectio.feature.reviews.ReviewsScreen
import io.github.benidrissa.lectio.feature.settings.SettingsHost
import io.github.benidrissa.lectio.feature.settings.SettingsPage
import io.github.benidrissa.lectio.feature.tutor.SocraticScreen
import io.github.benidrissa.lectio.feature.tutor.TutorScreen

/**
 * The screens that the feature modules provide, as the navigation sees them. [RealScreens] is the app; the navigation tests bring
 * stand-ins, so that the way the session moves from step to step is tested without drawing the screens.
 */
internal interface Screens {
    /**
     * Flux, the first tab; [available] is false when the layer could not be built, and a line leads to the library instead.
     * [onOpenTutor] opens the tutor on an idea that resists, with the question that was missed and the answer given.
     */
    @Composable
    fun FeedTab(
        available: Boolean,
        onOpenLibrary: () -> Unit,
        onOpenDocument: (documentId: String) -> Unit,
        onOpenSettings: () -> Unit,
        onFirstFrame: () -> Unit,
        reminders: FluxReminders?,
        onOpenTutor: (FluxTutorInvite) -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun LibraryTab(
        onOpenDocument: (documentId: String) -> Unit,
        pendingImport: ImportRequest?,
        onImportConsumed: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun ReviewsTab(
        onOpenPassage: (documentId: String, block: Int) -> Unit,
        onOpenSources: () -> Unit,
        onOpenVoices: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun ProgressTab(onOpenReviews: () -> Unit, onOpenSources: () -> Unit, modifier: Modifier)

    @Composable
    fun SettingsTab(modifier: Modifier)

    /** A settings page opened from elsewhere (the voices from the reader, the sources from a badge), with a back arrow. */
    @Composable
    fun SettingsAt(page: SettingsPage, onExit: () -> Unit, modifier: Modifier)

    @Composable
    fun DocumentSheet(
        documentId: String,
        onStart: (sessionId: Long) -> Unit,
        onOpenSources: () -> Unit,
        onOpenSocratic: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    )

    /** The Socratic tutor on a document: a way to master it chapter by chapter, in dialogue, without reading it. */
    @Composable
    fun Socratic(
        documentId: String,
        onOpenAiSettings: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenVoices: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun PreQuestions(
        documentId: String,
        sessionId: Long?,
        onDone: () -> Unit,
        onOpenSources: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun Reader(
        documentId: String,
        sessionId: Long?,
        startBlock: Int?,
        onExit: (ReaderExit) -> Unit,
        onOpenVoices: () -> Unit,
        onOpenSources: () -> Unit,
        onOpenTutor: (firstBlock: Int, lastBlock: Int) -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    )

    /**
     * The tutor, on the passage that was on screen in the reader; with [question] (and [given], what was answered), on a question
     * that was missed in Flux.
     */
    @Composable
    fun Tutor(
        documentId: String,
        firstBlock: Int,
        lastBlock: Int,
        question: String?,
        given: String?,
        onOpenAiSettings: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun Recall(
        documentId: String,
        sessionId: Long?,
        onDone: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenSources: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    )

    @Composable
    fun WrapUp(
        documentId: String,
        sessionId: Long?,
        onFinished: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenSources: () -> Unit,
        modifier: Modifier,
    )
}

/** The real screens of the feature modules. The audio controls of `:feature:player` are slotted into the reader. */
internal object RealScreens : Screens {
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
        if (available) {
            FluxScreen(onOpenLibrary, onOpenDocument, onOpenSettings, modifier, onFirstFrame, reminders, onOpenTutor)
        } else {
            FluxUnavailable(onOpenLibrary, modifier)
        }
    }

    @Composable
    override fun LibraryTab(
        onOpenDocument: (documentId: String) -> Unit,
        pendingImport: ImportRequest?,
        onImportConsumed: () -> Unit,
        modifier: Modifier,
    ) = LibraryScreen(onOpenDocument, pendingImport, onImportConsumed, modifier)

    @Composable
    override fun ReviewsTab(
        onOpenPassage: (documentId: String, block: Int) -> Unit,
        onOpenSources: () -> Unit,
        onOpenVoices: () -> Unit,
        modifier: Modifier,
    ) = ReviewsScreen(onOpenPassage, onOpenSources, onOpenVoices, modifier)

    @Composable
    override fun ProgressTab(onOpenReviews: () -> Unit, onOpenSources: () -> Unit, modifier: Modifier) =
        ProgressScreen(onOpenReviews, onOpenSources, modifier)

    @Composable
    override fun SettingsTab(modifier: Modifier) = SettingsHost(showBackOnStart = false, modifier = modifier)

    @Composable
    override fun SettingsAt(page: SettingsPage, onExit: () -> Unit, modifier: Modifier) =
        SettingsHost(start = page, onExit = onExit, modifier = modifier)

    @Composable
    override fun DocumentSheet(
        documentId: String,
        onStart: (sessionId: Long) -> Unit,
        onOpenSources: () -> Unit,
        onOpenSocratic: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = DocumentScreen(documentId, onStart, onOpenSources, onBack, modifier, onOpenSocratic = onOpenSocratic)

    @Composable
    override fun Socratic(
        documentId: String,
        onOpenAiSettings: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenVoices: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = SocraticScreen(documentId, onOpenAiSettings, onOpenPassage, onBack, modifier, onOpenVoices = onOpenVoices)

    @Composable
    override fun PreQuestions(
        documentId: String,
        sessionId: Long?,
        onDone: () -> Unit,
        onOpenSources: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = PreQuestionsScreen(documentId, sessionId, onDone, onOpenSources, onBack, modifier)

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
    ) = ReaderScreen(
        documentId = documentId,
        sessionId = sessionId,
        onExit = onExit,
        onOpenVoices = onOpenVoices,
        onOpenSources = onOpenSources,
        onBack = onBack,
        modifier = modifier,
        startBlock = startBlock,
        audioBar = { open -> AudioMiniBar(onOpenPlayer = open) },
        audioPlayer = { dismiss ->
            AudioPlayerSheet(onDismiss = dismiss, onOpenVoices = onOpenVoices, onOpenSources = onOpenSources)
        },
        onOpenTutor = onOpenTutor,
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
    ) = TutorScreen(documentId, firstBlock, lastBlock, onOpenAiSettings, onBack, modifier, question = question, given = given)

    @Composable
    override fun Recall(
        documentId: String,
        sessionId: Long?,
        onDone: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenSources: () -> Unit,
        onBack: () -> Unit,
        modifier: Modifier,
    ) = RecallScreen(documentId, sessionId, onDone, onOpenPassage, onOpenSources, onBack, modifier)

    @Composable
    override fun WrapUp(
        documentId: String,
        sessionId: Long?,
        onFinished: () -> Unit,
        onOpenPassage: (block: Int) -> Unit,
        onOpenSources: () -> Unit,
        modifier: Modifier,
    ) = WrapUpScreen(documentId, sessionId, onFinished, onOpenPassage, onOpenSources, modifier)
}
