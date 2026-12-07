package io.github.benidrissa.lectio.app.navigation

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import io.github.benidrissa.lectio.feature.reader.ReaderExit
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.SessionStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Opens a tab: the stack goes back to the library, so that a tab is always one touch from the others, and each keeps its own state. */
internal fun NavController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Leaves whatever is open and shows a tab (an import handed over by another app, a touch on the reminder). */
internal fun NavController.bringTabToFront(route: String) {
    popBackStack(Routes.LIBRARY, inclusive = false)
    if (route != Routes.LIBRARY) navigateToTab(route)
}

internal val NavBackStackEntry.documentId: String get() = arguments?.getString(Routes.ARG_ID).orEmpty()

internal val NavBackStackEntry.sessionId: Long?
    get() = arguments?.getLong(Routes.ARG_SESSION, Routes.NO_SESSION)?.takeIf { it != Routes.NO_SESSION }

internal val NavBackStackEntry.startBlock: Int?
    get() = arguments?.getInt(Routes.ARG_BLOCK, Routes.NO_BLOCK)?.takeIf { it != Routes.NO_BLOCK }

/**
 * Moves the person through the steps of a session. The steps come from the plan stored with the session
 * (`ReadingPlan.steps()`): pre-questions, reading, recall, wrap-up. Going back is the system's: it returns to the screen before, and
 * what was typed or read is already saved by the screens.
 */
internal class SessionNavigator(
    private val navController: NavController,
    private val sessions: SessionRepository,
    private val scope: CoroutineScope,
) {
    /** « Commencer » on the document sheet: go to the first step of the session that was just started or resumed. */
    fun start(documentId: String, sessionId: Long) {
        scope.launch {
            val step = SessionFlow.firstStep(planOf(sessionId))
            navigate(Routes.step(step, documentId, sessionId))
        }
    }

    /** The person answered the pre-questions (or skipped): go and read, or back to the reader they came from. */
    fun preQuestionsDone(documentId: String, sessionId: Long?) {
        if (readerIsOpen(documentId)) {
            navController.popBackStack(Routes.READER, inclusive = false)
        } else {
            navController.navigate(Routes.reader(documentId, sessionId)) {
                popUpTo(Routes.PREQUESTIONS) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    /** An action of the reader's own: « J'ai terminé », « Rappel » or « Questions ». */
    fun readerExit(documentId: String, sessionId: Long?, exit: ReaderExit) {
        when (exit) {
            ReaderExit.RECALL -> navigate(Routes.recall(documentId, sessionId))
            ReaderExit.QUESTIONS -> navigate(Routes.prequestions(documentId, sessionId))
            ReaderExit.DONE ->
                if (sessionId == null) {
                    // A document opened to read, outside a session: there is no next step, only the screen before.
                    navController.popBackStack()
                } else {
                    scope.launch {
                        // The recall if the plan has one, else the wrap-up. A plan that cannot be found still ends properly.
                        val next = SessionFlow.next(planOf(sessionId), SessionStep.READING) ?: SessionStep.WRAP_UP
                        navigate(Routes.step(next, documentId, sessionId))
                    }
                }
        }
    }

    /** The recall is over: the wrap-up replaces it, so that going back from there leads to the text. */
    fun recallDone(documentId: String, sessionId: Long?) {
        navController.navigate(Routes.wrapUp(documentId, sessionId)) {
            popUpTo(Routes.RECALL) { inclusive = true }
            launchSingleTop = true
        }
    }

    /** « Terminer »: back to the library; the screens of the session leave the stack. */
    fun finished() {
        if (!navController.popBackStack(Routes.LIBRARY, inclusive = false)) navController.navigateToTab(Routes.LIBRARY)
    }

    /** « Voir le passage » (recall, wrap-up, reviews): the reader at that block, outside any session. */
    fun openPassage(documentId: String, block: Int) {
        navigate(Routes.reader(documentId, sessionId = null, block = block))
    }

    private fun navigate(route: String) {
        navController.navigate(route) { launchSingleTop = true }
    }

    private fun readerIsOpen(documentId: String): Boolean =
        navController.currentBackStack.value.any { it.destination.route == Routes.READER && it.documentId == documentId }

    private suspend fun planOf(sessionId: Long): ReadingPlan? =
        try {
            sessions.get(sessionId)?.plan
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
}
