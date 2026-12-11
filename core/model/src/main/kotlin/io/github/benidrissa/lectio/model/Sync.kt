package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The Google account whose Drive holds the library. */
data class SyncAccount(val email: String, val name: String? = null)

/**
 * The person is linking their Google account: Google's own page ([url]) is open in the phone's browser, where they choose the
 * account and agree. The app waits for the browser to bring Google's answer back.
 */
data class SyncLinking(
    val url: String,
    /** True once the browser has brought Google's answer back: what is left, the app does alone. */
    val answered: Boolean = false,
)

/** What a synchronisation is doing, for the line under the spinner. */
enum class SyncStep { PREPARING, SETTINGS, DOCUMENTS, RECEIVING, SENDING }

/** [done] of [total] books for the two steps that move books ([title] is the book in hand); 0 of 0 otherwise. */
data class SyncProgress(val step: SyncStep, val done: Int = 0, val total: Int = 0, val title: String? = null)

/** What the last synchronisation that ran to its end did. */
data class SyncReport(
    /** When it ended, in milliseconds since 1970. */
    val at: Long,
    /** Books in the library once it was over. */
    val documents: Int = 0,
    /** Books sent to the Drive folder. */
    val sent: Int = 0,
    /** Books that came from the Drive folder. */
    val received: Int = 0,
    /** Books removed here because they were deleted on another device. */
    val removed: Int = 0,
    /** Books that are waiting for an unmetered network to be sent or received. */
    val waitingForWifi: Int = 0,
    /** Books that could not be sent or received (a damaged file, a book that vanished meanwhile). They are tried again next time. */
    val failed: Int = 0,
    /** True when the folder holds something written by a newer version of the app, which this one left alone. */
    val newerVersionSeen: Boolean = false,
)

/** Why linking or synchronising stopped. */
enum class SyncProblem {
    /** No Google client identifiers are known: the person has to give them. */
    NOT_CONFIGURED,

    /** Google does not know these client identifiers, or they are of the wrong kind. */
    BAD_CLIENT,

    /** The person said no on Google's page. */
    DENIED,

    /** No answer came back from Google's page in time. */
    TIMED_OUT,

    /** Google no longer accepts the saved authorisation (withdrawn, expired): the person has to link the account again. */
    SIGNED_OUT,

    /** No network, or Google could not be reached. */
    OFFLINE,

    /** The Google Drive of the account is full. */
    DRIVE_FULL,

    /** This phone has no room left. */
    STORAGE_FULL,

    /** Anything else. */
    FAILED,
}

/** [message] is a sentence in French that the screen shows as it is. */
data class SyncFailure(val problem: SyncProblem, val message: String)

data class SyncState(
    /** False until what is saved on the phone (the account, the choices) has been read. */
    val loaded: Boolean = false,
    /** True when this build of the app carries its own Google client identifiers: the person is not asked for any. */
    val builtInClient: Boolean = false,
    /** True when client identifiers are known, built in or given earlier by the person. */
    val hasClient: Boolean = false,
    /** The linked account, or null. */
    val account: SyncAccount? = null,
    /** True from the touch on "connect" until Google's page is ready to be opened. */
    val starting: Boolean = false,
    /** Google's page is waiting for the person's answer. */
    val linking: SyncLinking? = null,
    /** A synchronisation is running. */
    val progress: SyncProgress? = null,
    val lastReport: SyncReport? = null,
    /** The last thing that went wrong, until something works again. */
    val failure: SyncFailure? = null,
    /** Synchronise by itself when the app is opened and when it is left. */
    val auto: Boolean = true,
    /** Books (the big files) only move on an unmetered network. Reading positions and settings always do. */
    val wifiOnly: Boolean = true,
)

/**
 * Keeps the library the same on every device of the person, through one folder that the app creates in their own Google Drive:
 * the books, where the reading stopped, the settings. The app can only see that folder. Implemented in `:core:sync`.
 */
interface SyncService {
    val state: StateFlow<SyncState>

    /**
     * Starts linking a Google account. [email] is the address the person typed, if any: Google's page opens on that account.
     * [clientId] and [clientSecret] are the identifiers the person typed, when the app has none of its own; null uses the ones
     * already known. Returns at once: [SyncState.linking] then carries the page to open in the phone's browser.
     */
    fun connect(email: String? = null, clientId: String? = null, clientSecret: String? = null)

    /** Gives up a linking that is waiting for the person's answer. */
    fun cancelConnect()

    /** Starts a synchronisation now, if an account is linked and none is running. */
    fun syncNow()

    /**
     * Forgets the account on this device. The library stays on the device, the folder stays in the Drive, and the person's other
     * devices stay linked. Once asked, it goes to its end even if the caller is cancelled.
     */
    suspend fun disconnect()

    suspend fun setAuto(on: Boolean)

    suspend fun setWifiOnly(on: Boolean)
}

/** Stands in where nothing can synchronise (previews, a graph that was not given the real service). */
object NoSync : SyncService {
    override val state: StateFlow<SyncState> = MutableStateFlow(SyncState(loaded = true))

    override fun connect(email: String?, clientId: String?, clientSecret: String?) = Unit

    override fun cancelConnect() = Unit

    override fun syncNow() = Unit

    override suspend fun disconnect() = Unit

    override suspend fun setAuto(on: Boolean) = Unit

    override suspend fun setWifiOnly(on: Boolean) = Unit
}
