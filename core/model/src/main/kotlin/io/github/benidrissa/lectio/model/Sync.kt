package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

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
enum class SyncStep {
    PREPARING,
    SETTINGS,
    DOCUMENTS,
    RECEIVING,

    /** What an AI wrote for the documents (translations, sentences put forward) is being brought up to date. */
    AI_WORK,

    /** What the person did with the documents (answers, review cards, sessions) is being brought up to date. */
    HISTORY,
    SENDING,
}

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
    /** Documents whose AI work (translations, sentences put forward) this device sent to the folder. */
    val aiSent: Int = 0,
    /** Documents for which this device took AI work that another device had paid for. */
    val aiReceived: Int = 0,
    /** Documents whose learning history (answers, review cards, sessions) this device sent to the folder. */
    val historySent: Int = 0,
    /** Documents for which this device took learning history from another device. */
    val historyReceived: Int = 0,
    /** Parts of the game's log (a month of answers, or its small state) this device sent to the folder. */
    val gameSent: Int = 0,
    /** Parts of the game's log this device took something from. */
    val gameReceived: Int = 0,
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

/** What merging another device's work into this one's did. */
data class WorkMerge(
    /** Something was added or replaced on this device. */
    val took: Boolean = false,
    /** This device holds something the other side lacks: what it holds is worth sending. */
    val ahead: Boolean = false,
)

/**
 * Something a part of the app keeps for each document and that cost the person money to obtain: an AI wrote it, with their key
 * (the translations, the sentences put forward in skim mode). The synchronisation carries it to the person's other devices and
 * keeps it up to date there, so that nothing is ever paid for twice.
 *
 * The rule every implementation follows: merging only ever adds. What one device has and the other lacks is taken; where both
 * have the same thing in two versions, both pick the same one, whichever of them merges. Nothing is removed, except when the
 * person erased the work on purpose: that wish follows to the other devices like the deletion of a book does.
 */
interface DocumentWork {
    /**
     * Names this work in the folder: lower-case letters only, and never changed once a version was published with it.
     *
     * Rule for later versions: an older version of the app, on another device, sends back as it came what it finds under a
     * name it does not know, and only what it understands under a name it knows. Something new to carry therefore gets a name
     * of its own; it is never added as a new kind of file under an existing name.
     */
    val name: String

    /**
     * A short text that changes whenever what is kept for [documentId] changes, and is empty when nothing is kept. Cheap: it is
     * asked for every document at every synchronisation, and decides whether anything else is done.
     */
    suspend fun stamp(documentId: String): String

    /** Writes what is kept for [documentId] into [directory], which exists and is empty. Nothing is written when nothing is kept. */
    suspend fun export(documentId: String, directory: File)

    /**
     * Takes from [directory], written by [export] on another device (or missing: that device kept nothing), what this device
     * lacks. What comes from elsewhere is never trusted blindly: anything that does not make sense is left out.
     */
    suspend fun merge(documentId: String, directory: File): WorkMerge
}

/**
 * Like [DocumentWork], for something the app keeps for the person as a whole and not for one document: a log too long to be
 * sent whole each time, kept in parts (its months, and a part for what is not dated). Each part is carried as the work of a
 * document is: [stamp], [export] and [merge] are given the name of a part where a [DocumentWork] is given a document.
 */
interface LibraryWork : DocumentWork {
    /** The parts this device keeps something for. A name is lower-case letters, digits and dashes, twenty of them at most. */
    suspend fun parts(): List<String>
}

/**
 * A secret the person typed once and that follows them to their other devices. [value] null with [at] above zero: the person
 * removed it on purpose, at that moment. [value] null with [at] zero: nothing is known (never given, or lost with the phone's key
 * storage), which is not a wish and removes nothing anywhere.
 */
class PortableSecret(val value: String?, /** When the person gave or removed it, in milliseconds since 1970; 0 when unknown. */ val at: Long) {
    // Never printed: a secret must not end in a log through a careless string template.
    override fun toString(): String = "PortableSecret(${if (value == null) "none" else "set"}, at=$at)"
}

/**
 * The secrets that follow the person from device to device: today, the key of the cloud AI. Implemented in `:core:ai`, which is
 * the only part of the app that keeps the key; the synchronisation is the only other part that ever reads it, to seal it into
 * the person's folder.
 */
interface SecretsPort {
    /** The key of the cloud AI as this device holds it. */
    suspend fun cloudKey(): PortableSecret

    /**
     * Takes what another device said about the key: a key to use from now on, or its removal. False when this device could not
     * keep it (its key storage refused): it is offered again at the next synchronisation.
     */
    suspend fun adoptCloudKey(secret: PortableSecret): Boolean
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
