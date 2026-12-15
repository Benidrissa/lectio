package io.github.benidrissa.lectio.app.navigation

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import io.github.benidrissa.lectio.feature.feed.FluxReminders
import io.github.benidrissa.lectio.feature.library.ImportRequest
import io.github.benidrissa.lectio.feature.settings.SettingsPage
import io.github.benidrissa.lectio.ui.LocalGraph

private const val FADE_IN_MS = 180
private const val FADE_OUT_MS = 120

/** All the destinations of the app and how they lead to one another. */
@Composable
internal fun LectioNavHost(
    navController: NavHostController,
    screens: Screens,
    pendingImport: ImportRequest?,
    onImportConsumed: () -> Unit,
    modifier: Modifier = Modifier,
    startDestination: String = Routes.LIBRARY,
    feedAvailable: Boolean = false,
    onFluxFirstFrame: () -> Unit = {},
    fluxReminders: FluxReminders? = null,
) {
    val sessions = LocalGraph.current.sessions
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val flow = remember(navController, sessions, scope, lifecycle) { SessionNavigator(navController, sessions, scope, lifecycle) }
    val fill = Modifier.fillMaxSize()
    val openSources = { navController.navigate(Routes.settingsPage(SettingsPage.SOURCES)) { launchSingleTop = true } }
    val openVoices = { navController.navigate(Routes.settingsPage(SettingsPage.VOICES)) { launchSingleTop = true } }
    val openAiSettings = { navController.navigate(Routes.settingsPage(SettingsPage.AI)) { launchSingleTop = true } }
    val openDocument = { id: String -> navController.navigate(Routes.document(id)) { launchSingleTop = true } }
    val goBack: () -> Unit = { navController.popBackStack() }

    val idArgument = navArgument(Routes.ARG_ID) { type = NavType.StringType }
    val sessionArgument =
        navArgument(Routes.ARG_SESSION) {
            type = NavType.LongType
            defaultValue = Routes.NO_SESSION
        }
    val blockArgument =
        navArgument(Routes.ARG_BLOCK) {
            type = NavType.IntType
            defaultValue = Routes.NO_BLOCK
        }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        // Short fades: a slow transition between two tabs feels like waiting, and the screens draw their own background.
        enterTransition = { fadeIn(tween(FADE_IN_MS)) },
        exitTransition = { fadeOut(tween(FADE_OUT_MS)) },
        popEnterTransition = { fadeIn(tween(FADE_IN_MS)) },
        popExitTransition = { fadeOut(tween(FADE_OUT_MS)) },
    ) {
        composable(Routes.FEED) {
            screens.FeedTab(
                available = feedAvailable,
                onOpenLibrary = { navController.navigateToTab(Routes.LIBRARY) },
                onOpenDocument = openDocument,
                onOpenSettings = { navController.navigate(Routes.settingsPage(SettingsPage.REMINDERS)) { launchSingleTop = true } },
                onFirstFrame = onFluxFirstFrame,
                reminders = fluxReminders,
                // The tutor opens on the block that holds the idea, with the question that was missed and the answer given.
                onOpenTutor = { invite ->
                    navController.navigate(Routes.tutor(invite.documentId, invite.block, invite.block, invite.question, invite.given)) { launchSingleTop = true }
                },
                modifier = fill,
            )
        }
        composable(Routes.LIBRARY) {
            screens.LibraryTab(
                onOpenDocument = openDocument,
                pendingImport = pendingImport,
                onImportConsumed = onImportConsumed,
                modifier = fill,
            )
        }
        composable(Routes.REVIEWS) {
            screens.ReviewsTab(
                onOpenPassage = { documentId, block -> flow.openPassage(documentId, block) },
                onOpenSources = openSources,
                onOpenVoices = openVoices,
                modifier = fill,
            )
        }
        composable(Routes.PROGRESS) {
            screens.ProgressTab(
                onOpenReviews = { navController.navigateToTab(Routes.REVIEWS) },
                onOpenSources = openSources,
                modifier = fill,
            )
        }
        composable(Routes.SETTINGS) { screens.SettingsTab(fill) }

        composable(Routes.SETTINGS_PAGE, arguments = listOf(navArgument(Routes.ARG_PAGE) { type = NavType.StringType })) { entry ->
            val page =
                runCatching { SettingsPage.valueOf(entry.arguments?.getString(Routes.ARG_PAGE).orEmpty()) }.getOrDefault(SettingsPage.MAIN)
            screens.SettingsAt(page, onExit = goBack, modifier = fill)
        }

        composable(Routes.DOCUMENT, arguments = listOf(idArgument)) { entry ->
            val documentId = entry.documentId
            screens.DocumentSheet(
                documentId = documentId,
                onStart = { sessionId -> flow.start(documentId, sessionId) },
                onOpenSources = openSources,
                onOpenSocratic = { navController.navigate(Routes.socratic(documentId)) { launchSingleTop = true } },
                onBack = goBack,
                modifier = fill,
            )
        }

        composable(Routes.SOCRATIC, arguments = listOf(idArgument)) { entry ->
            val documentId = entry.documentId
            screens.Socratic(
                documentId = documentId,
                onOpenAiSettings = openAiSettings,
                // The chapter itself stays one touch away: the book opens at its first block.
                onOpenPassage = { block -> flow.openPassage(documentId, block) },
                onOpenVoices = openVoices,
                onBack = goBack,
                modifier = fill,
            )
        }

        composable(Routes.PREQUESTIONS, arguments = listOf(idArgument, sessionArgument)) { entry ->
            val documentId = entry.documentId
            val sessionId = entry.sessionId
            screens.PreQuestions(
                documentId = documentId,
                sessionId = sessionId,
                onDone = { flow.preQuestionsDone(documentId, sessionId) },
                onOpenSources = openSources,
                onBack = goBack,
                modifier = fill,
            )
        }

        composable(Routes.READER, arguments = listOf(idArgument, sessionArgument, blockArgument)) { entry ->
            val documentId = entry.documentId
            val sessionId = entry.sessionId
            screens.Reader(
                documentId = documentId,
                sessionId = sessionId,
                startBlock = entry.startBlock,
                onExit = { exit -> flow.readerExit(documentId, sessionId, exit) },
                onOpenVoices = openVoices,
                onOpenSources = openSources,
                onOpenTutor = { first, last -> navController.navigate(Routes.tutor(documentId, first, last)) { launchSingleTop = true } },
                onBack = goBack,
                modifier = fill,
            )
        }

        composable(
            Routes.TUTOR,
            arguments =
                listOf(
                    idArgument,
                    navArgument(Routes.ARG_FIRST) {
                        type = NavType.IntType
                        defaultValue = 0
                    },
                    navArgument(Routes.ARG_LAST) {
                        type = NavType.IntType
                        defaultValue = 0
                    },
                    navArgument(Routes.ARG_QUESTION) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    navArgument(Routes.ARG_GIVEN) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
        ) { entry ->
            screens.Tutor(
                documentId = entry.documentId,
                firstBlock = entry.arguments?.getInt(Routes.ARG_FIRST) ?: 0,
                lastBlock = entry.arguments?.getInt(Routes.ARG_LAST) ?: 0,
                question = entry.arguments?.getString(Routes.ARG_QUESTION),
                given = entry.arguments?.getString(Routes.ARG_GIVEN),
                onOpenAiSettings = openAiSettings,
                onBack = goBack,
                modifier = fill,
            )
        }

        composable(Routes.RECALL, arguments = listOf(idArgument, sessionArgument)) { entry ->
            val documentId = entry.documentId
            val sessionId = entry.sessionId
            screens.Recall(
                documentId = documentId,
                sessionId = sessionId,
                onDone = { flow.recallDone(documentId, sessionId) },
                onOpenPassage = { block -> flow.openPassage(documentId, block) },
                onOpenSources = openSources,
                onBack = goBack,
                modifier = fill,
            )
        }

        composable(Routes.WRAPUP, arguments = listOf(idArgument, sessionArgument)) { entry ->
            val documentId = entry.documentId
            screens.WrapUp(
                documentId = documentId,
                sessionId = entry.sessionId,
                onFinished = flow::finished,
                onOpenPassage = { block -> flow.openPassage(documentId, block) },
                onOpenSources = openSources,
                modifier = fill,
            )
        }
    }
}
