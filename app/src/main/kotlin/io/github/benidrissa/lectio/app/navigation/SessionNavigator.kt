package io.github.benidrissa.lectio.app.navigation

import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import io.github.benidrissa.lectio.feature.reader.ReaderExit
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.SessionStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Opens a tab: the stack goes back to the first tab, so that a tab is always one touch from the others, and each keeps its own state. */
internal fun NavController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Leaves whatever is open and shows a tab (an import handed over by another app, a touch on the reminder). */
internal fun NavController.bringTabToFront(route: String) {
    val start = graph.findStartDestination()
    popBackStack(start.id, inclusive = false)
    if (route != start.route) navigateToTab(route)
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
    /** The screen's lifecycle: nothing navigates once the activity is being stopped or destroyed. */
    private val lifecycle: Lifecycle,
) {
    /** True while a step is being looked up for a touch on « Commencer » or « J'ai terminé »: a second touch must not navigate twice. */
    private var moving = false

    /**
     * One place for every navigation of a session. It does nothing unless the screen is on show (a navigation started just as the
     * activity is destroyed leaves a back stack entry that was never created, and the navigation component then crashes in
     * `onDestroy`), and an exception thrown by the navigation component never escapes into a coroutine.
     */
    private fun go(block: NavController.() -> Unit) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        try {
            navController.block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            Log.w(TAG, "Navigation failed", error)
        }
    }

    /*
     * The coroutines below look a session up in the database and then navigate. They run on the main dispatcher explicitly: the
     * navigation component must be called on the main thread, and a scope whose dispatcher is not confined to it (as in on-device
     * tests) would otherwise resume on the database's thread — which left a half-added entry in the back stack and crashed the app
     * when the activity was destroyed.
     */

    /** « Commencer » on the document sheet: go to the first step of the session that was just started or resumed. */
    fun start(documentId: String, sessionId: Long) {
        if (moving) return
        moving = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val step = SessionFlow.firstStep(planOf(sessionId))
                open(Routes.step(step, documentId, sessionId))
            } finally {
                moving = false
            }
        }
    }

    /** The person answered the pre-questions (or skipped): go and read, or back to the reader they came from. */
    fun preQuestionsDone(documentId: String, sessionId: Long?) {
        if (readerIsOpen(documentId)) {
            go { popBackStack(Routes.READER, inclusive = false) }
        } else {
            go {
                navigate(Routes.reader(documentId, sessionId)) {
                    popUpTo(Routes.PREQUESTIONS) { inclusive = true }
                    launchSingleTop = true
                }
            }
        }
    }

    /** An action of the reader's own: « J'ai terminé », « Rappel » or « Questions ». */
    fun readerExit(documentId: String, sessionId: Long?, exit: ReaderExit) {
        when (exit) {
            ReaderExit.RECALL -> open(Routes.recall(documentId, sessionId))
            ReaderExit.QUESTIONS -> open(Routes.prequestions(documentId, sessionId))
            ReaderExit.DONE ->
                if (sessionId == null) {
                    // A document opened to read, outside a session: there is no next step, only the screen before.
                    go { popBackStack() }
                } else if (!moving) {
                    moving = true
                    scope.launch(Dispatchers.Main.immediate) {
                        try {
                            // The recall if the plan has one, else the wrap-up. A plan that cannot be found still ends properly.
                            val next = SessionFlow.next(planOf(sessionId), SessionStep.READING) ?: SessionStep.WRAP_UP
                            open(Routes.step(next, documentId, sessionId))
                        } finally {
                            moving = false
                        }
                    }
                }
        }
    }

    /** The recall is over: the wrap-up replaces it, so that going back from there leads to the text. */
    fun recallDone(documentId: String, sessionId: Long?) {
        go {
            navigate(Routes.wrapUp(documentId, sessionId)) {
                popUpTo(Routes.RECALL) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    /**
     * « Terminer »: back to where the session was started from, and the screens of the session leave the stack. That is the library
     * when it is on the stack, else the first tab (Flux, when the session was opened from there), else the library tab.
     */
    fun finished() {
        go {
            val toLibrary = popBackStack(Routes.LIBRARY, inclusive = false)
            if (!toLibrary && !popBackStack(graph.findStartDestination().id, inclusive = false)) navigateToTab(Routes.LIBRARY)
        }
    }

    /** « Voir le passage » (recall, wrap-up, reviews): the reader at that block, outside any session. */
    fun openPassage(documentId: String, block: Int) {
        open(Routes.reader(documentId, sessionId = null, block = block))
    }

    private fun open(route: String) {
        go { navigate(route) { launchSingleTop = true } }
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

private const val TAG = "LectioNav"
