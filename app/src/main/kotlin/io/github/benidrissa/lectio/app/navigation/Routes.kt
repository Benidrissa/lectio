package io.github.benidrissa.lectio.app.navigation

import android.net.Uri
import io.github.benidrissa.lectio.feature.settings.SettingsPage
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionStep
import io.github.benidrissa.lectio.model.steps

/** The routes of the app. The five tabs are the destinations of the bottom bar; everything else is opened on top of them. */
internal object Routes {
    const val FEED = "feed"
    const val LIBRARY = "library"
    const val REVIEWS = "reviews"
    const val PROGRESS = "progress"
    const val SETTINGS = "settings"

    /** In the order of the bottom bar. */
    val TABS: List<String> = listOf(FEED, LIBRARY, REVIEWS, PROGRESS, SETTINGS)

    const val ARG_ID = "id"
    const val ARG_SESSION = "session"
    const val ARG_BLOCK = "block"
    const val ARG_PAGE = "page"

    const val DOCUMENT = "document/{$ARG_ID}"
    const val PREQUESTIONS = "prequestions/{$ARG_ID}?$ARG_SESSION={$ARG_SESSION}"
    const val READER = "reader/{$ARG_ID}?$ARG_SESSION={$ARG_SESSION}&$ARG_BLOCK={$ARG_BLOCK}"
    const val RECALL = "recall/{$ARG_ID}?$ARG_SESSION={$ARG_SESSION}"
    const val WRAPUP = "wrapup/{$ARG_ID}?$ARG_SESSION={$ARG_SESSION}"
    const val SETTINGS_PAGE = "settings/{$ARG_PAGE}"

    /** Default of the optional arguments: no session (a document simply opened to read), no block (the saved position). */
    const val NO_SESSION = -1L
    const val NO_BLOCK = -1

    fun document(documentId: String) = "document/${Uri.encode(documentId)}"

    fun prequestions(documentId: String, sessionId: Long?) = "prequestions/${Uri.encode(documentId)}${query(sessionId)}"

    fun reader(documentId: String, sessionId: Long?, block: Int? = null) =
        "reader/${Uri.encode(documentId)}${query(sessionId, block)}"

    fun recall(documentId: String, sessionId: Long?) = "recall/${Uri.encode(documentId)}${query(sessionId)}"

    fun wrapUp(documentId: String, sessionId: Long?) = "wrapup/${Uri.encode(documentId)}${query(sessionId)}"

    fun settingsPage(page: SettingsPage) = "settings/${page.name}"

    /** The route of a step of a session. */
    fun step(step: SessionStep, documentId: String, sessionId: Long?): String =
        when (step) {
            SessionStep.PREQUESTIONS -> prequestions(documentId, sessionId)
            SessionStep.READING -> reader(documentId, sessionId)
            SessionStep.RECALL -> recall(documentId, sessionId)
            SessionStep.WRAP_UP -> wrapUp(documentId, sessionId)
        }

    private fun query(sessionId: Long?, block: Int? = null): String {
        val parts = listOfNotNull(sessionId?.let { "$ARG_SESSION=$it" }, block?.let { "$ARG_BLOCK=$it" })
        return if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
    }
}

/**
 * How a session moves from one step to the next, from the plan of the session (`ReadingPlan.steps()`): pre-questions if the plan
 * has them, then the reading, then the recall if the plan has one, and always the wrap-up.
 */
internal object SessionFlow {
    /** Where a session starts: the pre-questions if the plan has them, else the reading. Without a plan (it is gone), the reading. */
    fun firstStep(plan: ReadingPlan?): SessionStep = plan?.steps()?.firstOrNull() ?: SessionStep.READING

    /** The step after [step], or null when [step] is the last one or the plan is unknown. */
    fun next(plan: ReadingPlan?, step: SessionStep): SessionStep? {
        val steps = plan?.steps() ?: return null
        val index = steps.indexOf(step)
        return if (index < 0) null else steps.getOrNull(index + 1)
    }
}
