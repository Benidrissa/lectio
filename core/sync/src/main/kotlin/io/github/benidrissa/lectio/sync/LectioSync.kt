package io.github.benidrissa.lectio.sync

import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.LibraryWork
import io.github.benidrissa.lectio.model.SecretsPort
import io.github.benidrissa.lectio.model.SyncFailure
import io.github.benidrissa.lectio.model.SyncLinking
import io.github.benidrissa.lectio.model.SyncProblem
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncService
import io.github.benidrissa.lectio.model.SyncState
import io.github.benidrissa.lectio.model.SyncStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The sentences, in French, that the screen shows when something stops the synchronisation. */
internal class SyncTexts(
    private val of: (SyncProblem) -> String,
    val apiDisabled: String,
    val secretStorage: String,
    /** A linking that did not go to its end, and one that could not reach Google: nothing is "tried again later" there. */
    val linkFailed: String,
    val linkOffline: String,
    /** The pages shown to the browser when it comes back from Google. */
    val pages: ReturnPages,
) {
    operator fun invoke(problem: SyncProblem): String = of(problem)

    companion object {
        fun from(context: Context): SyncTexts =
            SyncTexts(
                of = { problem ->
                    context.getString(
                        when (problem) {
                            SyncProblem.NOT_CONFIGURED -> R.string.sync_problem_not_configured
                            SyncProblem.BAD_CLIENT -> R.string.sync_problem_bad_client
                            SyncProblem.DENIED -> R.string.sync_problem_denied
                            SyncProblem.TIMED_OUT -> R.string.sync_problem_timed_out
                            SyncProblem.SIGNED_OUT -> R.string.sync_problem_signed_out
                            SyncProblem.OFFLINE -> R.string.sync_problem_offline
                            SyncProblem.DRIVE_FULL -> R.string.sync_problem_drive_full
                            SyncProblem.STORAGE_FULL -> R.string.sync_problem_storage_full
                            SyncProblem.FAILED -> R.string.sync_problem_failed
                        },
                    )
                },
                apiDisabled = context.getString(R.string.sync_problem_api_disabled),
                secretStorage = context.getString(R.string.sync_problem_secret_storage),
                linkFailed = context.getString(R.string.sync_link_failed),
                linkOffline = context.getString(R.string.sync_link_offline),
                pages =
                    ReturnPages(
                        doneTitle = context.getString(R.string.sync_return_done_title),
                        doneText = context.getString(R.string.sync_return_done_text),
                        refusedTitle = context.getString(R.string.sync_return_refused_title),
                        refusedText = context.getString(R.string.sync_return_refused_text),
                        strayTitle = context.getString(R.string.sync_return_stray_title),
                        strayText = context.getString(R.string.sync_return_stray_text),
                        back = context.getString(R.string.sync_return_back),
                    ),
            )
    }
}

/**
 * The synchronisation of the library through a folder of the person's own Google Drive: linking the account, running the passes
 * ([SyncEngine]) and telling the screen where things stand.
 *
 * Nothing leaves the phone until the person has linked an account, and what leaves goes to their own Drive and nowhere else.
 * Build it once for the process with [create]; it reads what it saved in the background, and opens the library only when a pass
 * runs.
 */
class LectioSync internal constructor(
    private val data: () -> LectioData,
    private val secrets: SyncSecrets,
    private val auth: GoogleAuth,
    private val session: GoogleSession,
    private val remote: RemoteStore,
    private val ledgers: LedgerStore,
    private val workDirectory: File,
    private val texts: SyncTexts,
    /** The Google client this build of the app carries, or null: the person then gives one. */
    private val builtIn: GoogleClient?,
    private val unmetered: () -> Boolean,
    private val clock: () -> Long,
    private val deviceName: String,
    private val scope: CoroutineScope,
    /** Opens the address on the phone that Google's page sends the browser back to. */
    private val door: () -> LoopbackDoor = { LoopbackDoor(texts.pages, returnUrl = null) },
    /** How long the person is given to answer on Google's page. */
    private val answerTimeoutMs: Long = ANSWER_TIMEOUT_MS,
    /** What other parts of the app keep that an AI wrote and the person paid for (the library's own is added to it). Asked for when a pass runs. */
    private val works: () -> List<DocumentWork> = { emptyList() },
    /** Who keeps the person's secrets (the key of the cloud AI), or null. Asked for when a pass runs. */
    private val secretsPort: () -> SecretsPort? = { null },
    /** The logs other parts of the app keep for the person as a whole (the game's). Asked for when a pass runs. */
    private val journals: () -> List<LibraryWork> = { emptyList() },
) : SyncService {
    private val _state = MutableStateFlow(SyncState(builtInClient = builtIn != null, hasClient = builtIn != null))
    override val state: StateFlow<SyncState> = _state

    private val jobs = Any()
    private var linkJob: Job? = null
    private var passJob: Job? = null

    /** The pass that is running, whoever started it (the screen, the app coming to the front, the background job). */
    @Volatile private var activePass: Job? = null

    // One pass at a time: two would send the same books twice.
    private val passLock = Mutex()

    // One linking at a time, and the next one only once the one before has put everything back, given up or not. A lock, and
    // not "wait for the job before": a linking given up before it had even started waits for nobody, and whoever came after it
    // would then start while the one before both was still tidying up, and have its page wiped from the screen.
    private val linkLock = Mutex()

    @Volatile private var lastAutoAt = 0L

    /** True from the moment the person asks to disconnect until it is done: nothing new starts meanwhile. */
    @Volatile private var leaving = false

    private val ready: Job =
        scope.launch {
            // When the key storage cannot be read just now, what is sealed is still there: the account stays shown as linked, and
            // the first pass that can read it tells whether it really is.
            var unreadable = false
            val saved =
                try {
                    secrets.load()
                } catch (_: SecretStorageException) {
                    unreadable = true
                    null
                }
            val account = secrets.account?.takeIf { unreadable || saved?.refreshToken != null }
            _state.update {
                it.copy(
                    loaded = true,
                    hasClient = builtIn != null || unreadable || saved?.client != null,
                    account = account,
                    lastReport = if (account != null) secrets.report else null,
                    auto = secrets.auto,
                    wifiOnly = secrets.wifiOnly,
                )
            }
        }

    override fun connect(email: String?, clientId: String?, clientSecret: String?) {
        synchronized(jobs) {
            if (linkJob?.isActive == true) return
            linkJob =
                scope.launch {
                    // A linking that was just given up holds the lock until it has put things back: this one touches nothing before.
                    linkLock.withLock { link(email?.trim().orEmpty(), clientId?.trim().orEmpty(), clientSecret?.trim().orEmpty()) }
                }
        }
    }

    private suspend fun link(email: String, typedId: String, typedSecret: String) {
        ready.join()
        // Already linked, or being unlinked: there is nothing to link. (The screen does not offer it; a second touch could.)
        if (_state.value.account != null || leaving) return
        _state.update { it.copy(starting = true, linking = null, failure = null) }
        var linked = false
        try {
            val client =
                when {
                    builtIn != null -> builtIn
                    typedId.isNotEmpty() && typedSecret.isNotEmpty() -> GoogleClient(typedId, typedSecret)
                    else -> secrets.load()?.client
                }
            if (client == null) {
                failed(SyncProblem.NOT_CONFIGURED)
                return
            }
            val granted = signIn(client, email) ?: return
            val refreshToken = granted.refreshToken
            if (refreshToken == null) {
                failed(SyncProblem.FAILED, texts.linkFailed)
                return
            }
            // Google took these identifiers: they are kept, so that the person does not type them again if what follows fails.
            if (builtIn != null || secrets.saveClient(client)) _state.update { it.copy(hasClient = true) }
            // Whose Drive it is, asked with the access Google just gave: nothing is saved before the account is known, so that a
            // failure here leaves no authorisation behind for an account the screen does not show.
            session.adopt(granted)
            val account = remote.account()
            // Given up while Google was answering: nothing is kept of it.
            currentCoroutineContext().ensureActive()
            if (!secrets.saveAuthorisation(client, refreshToken)) {
                // A key storage that refuses everything may have lost the identifiers too: the screen then asks for them again.
                // It is told so with the failure, not after it: the screen never shows the one without the other.
                val kept = try { secrets.load()?.client != null } catch (_: SecretStorageException) { true }
                failed(SyncProblem.FAILED, texts.secretStorage) { it.copy(hasClient = builtIn != null || kept) }
                return
            }
            secrets.account = account
            linked = true
            _state.update { it.copy(starting = false, linking = null, account = account, failure = null) }
            // The first pass at once: it is what the person linked the account for.
            syncNow()
        } catch (e: CancellationException) {
            _state.update { it.copy(starting = false, linking = null) }
            throw e
        } catch (e: AuthException) {
            failed(e.problem, whileLinking(e.problem))
        } catch (e: RemoteException) {
            val problem = problemOf(e)
            failed(problem, if (e.failure == RemoteFailure.NOT_ENABLED) texts.apiDisabled else whileLinking(problem))
        } catch (_: SecretStorageException) {
            failed(SyncProblem.FAILED, texts.secretStorage)
        } catch (_: Exception) {
            failed(SyncProblem.FAILED, texts.linkFailed)
        } finally {
            if (!linked) {
                // The access taken for the question above is not kept when linking did not go to its end; and whatever ended it,
                // the screen is not left waiting for an answer that will never come.
                withContext(NonCancellable) { session.forget() }
                _state.update { if (it.starting || it.linking != null) it.copy(starting = false, linking = null) else it }
            }
        }
    }

    /**
     * The sentence for a linking that stopped: the ones of a synchronisation promise another try, which a linking never makes by
     * itself. Null where the ordinary sentence says it right.
     */
    private fun whileLinking(problem: SyncProblem): String? =
        when (problem) {
            // Also what Drive may answer when asked whose account it is: there is no "saved authorisation" yet to speak of, and
            // no book was being sent.
            SyncProblem.FAILED, SyncProblem.SIGNED_OUT, SyncProblem.DRIVE_FULL -> texts.linkFailed
            SyncProblem.OFFLINE -> texts.linkOffline
            else -> null
        }

    /**
     * Sends the person to Google's page, in the phone's browser, and waits for the browser to bring their answer back to this
     * phone. Null when linking is over without an access; the screen has then been told why.
     *
     * Nothing tells the app that the page was closed, or that Google showed an error instead of the question (identifiers of the
     * wrong kind): the wait ends when the person gives up, or by itself after [answerTimeoutMs].
     */
    private suspend fun signIn(client: GoogleClient, email: String): Granted? {
        return door().use { door ->
            val request = auth.request(client, door.redirectUri, email.ifEmpty { null })
            _state.update { it.copy(starting = false, linking = SyncLinking(request.url)) }
            when (val answer = withTimeoutOrNull(answerTimeoutMs) { door.await(request.state) }) {
                null -> {
                    failed(SyncProblem.TIMED_OUT)
                    null
                }
                is BrowserAnswer.Refused -> {
                    if (answer.error == "access_denied") failed(SyncProblem.DENIED) else failed(SyncProblem.FAILED, texts.linkFailed)
                    null
                }
                is BrowserAnswer.Agreed -> {
                    _state.update { current -> current.linking?.let { current.copy(linking = it.copy(answered = true)) } ?: current }
                    auth.exchange(client, request, answer.code)
                }
            }
        }
    }

    override fun cancelConnect() {
        // The next linking waits for this one to have put things back (see linkLock).
        synchronized(jobs) { linkJob?.cancel() }
        _state.update { it.copy(starting = false, linking = null) }
    }

    override fun syncNow() {
        synchronized(jobs) {
            if (passJob?.isActive == true) return
            passJob =
                scope.launch {
                    try {
                        syncOnce()
                    } catch (_: CancellationException) {
                        // Stopped by a disconnection: there is nothing more to do.
                    }
                }
        }
    }

    /**
     * One synchronisation, from start to end; it waits for one that is already running. True when it went to its end. For the
     * background job: the screen uses [syncNow].
     */
    suspend fun syncOnce(): Boolean {
        ready.join()
        return passLock.withLock {
            coroutineScope {
                activePass = coroutineContext.job
                try {
                    pass()
                } finally {
                    activePass = null
                }
            }
        }
    }

    private suspend fun pass(): Boolean {
        // A pass that was waiting for its turn when the person disconnected must not run for the account they just left.
        if (leaving || _state.value.account == null) return false
        _state.update { it.copy(progress = SyncProgress(SyncStep.PREPARING), failure = null) }
        try {
            val storage = data()
            val engine = SyncEngine(storage.sync, storage.pronunciation, remote, ledgers, workDirectory, clock, unmetered, deviceName, storage.works + works(), secretsPort(), storage.history, journals())
            val report = engine.run(_state.value.wifiOnly) { progress -> _state.update { it.copy(progress = progress) } }
            secrets.report = report
            _state.update { it.copy(progress = null, lastReport = report, failure = null) }
            return true
        } catch (e: CancellationException) {
            _state.update { it.copy(progress = null) }
            throw e
        } catch (e: RemoteException) {
            val unlinked = e.failure == RemoteFailure.AUTH
            if (unlinked) {
                // The authorisation is gone: the account is no longer linked, and the library stays as it is.
                secrets.forgetAuthorisation()
                session.forget()
            }
            failed(problemOf(e), if (e.failure == RemoteFailure.NOT_ENABLED) texts.apiDisabled else null) {
                if (unlinked) it.copy(account = null, lastReport = null) else it
            }
        } catch (_: LocalStorageException) {
            failed(SyncProblem.STORAGE_FULL)
        } catch (_: SQLiteFullException) {
            failed(SyncProblem.STORAGE_FULL)
        } catch (e: IOException) {
            failed(if (isNoSpace(e)) SyncProblem.STORAGE_FULL else SyncProblem.FAILED)
        } catch (_: Exception) {
            failed(SyncProblem.FAILED)
        } finally {
            // Whatever ended the pass, the screen is not left saying that one is running.
            _state.update { if (it.progress != null) it.copy(progress = null) else it }
        }
        return false
    }

    private fun problemOf(e: RemoteException): SyncProblem =
        when (e.failure) {
            RemoteFailure.OFFLINE -> SyncProblem.OFFLINE
            RemoteFailure.AUTH -> SyncProblem.SIGNED_OUT
            RemoteFailure.QUOTA -> SyncProblem.DRIVE_FULL
            RemoteFailure.NOT_ENABLED -> SyncProblem.BAD_CLIENT
            RemoteFailure.NOT_FOUND, RemoteFailure.FAILED -> SyncProblem.FAILED
        }

    /** Publishes the failure, and with it, in one go, whatever else of the state [also] changes. */
    private fun failed(problem: SyncProblem, message: String? = null, also: (SyncState) -> SyncState = { it }) {
        _state.update { also(it).copy(starting = false, linking = null, progress = null, failure = SyncFailure(problem, message ?: texts(problem))) }
    }

    /**
     * It runs in the service's own scope: started, it goes to its end even when the screen that asked for it is left.
     *
     * Google is not asked to revoke anything: for Google the authorisation is one per person and per application, whatever the
     * device, so revoking it here would unlink every other device of the person too. This device forgets its copy; to withdraw
     * the access everywhere, the person removes the application from their Google account.
     */
    override suspend fun disconnect() {
        scope.launch { disconnectNow() }.join()
    }

    private suspend fun disconnectNow() {
        ready.join()
        leaving = true
        try {
            unlink()
        } finally {
            leaving = false
        }
    }

    private suspend fun unlink() {
        val running =
            synchronized(jobs) {
                listOfNotNull(linkJob, passJob).also {
                    linkJob = null
                    passJob = null
                }
            }
        running.forEach { it.cancelAndJoin() }
        // A linking given up a moment before may still be putting things back: it is waited for too.
        linkLock.withLock { }
        // A pass started by the background job is stopped too: it would go on sending to an account the person just left.
        activePass?.cancel()
        passLock.withLock {
            // What was known of the folder is forgotten with the account, and first: stopped here, the device is still linked
            // and knows nothing, which is safe; the other way round it would be unlinked and still hold marks that, once linked
            // again, let the folder delete a document on this device.
            ledgers.clear()
            secrets.forgetAuthorisation()
            session.forget()
            _state.update { it.copy(account = null, starting = false, linking = null, progress = null, lastReport = null, failure = null) }
        }
    }

    override suspend fun setAuto(on: Boolean) {
        ready.join()
        secrets.auto = on
        _state.update { it.copy(auto = on) }
    }

    override suspend fun setWifiOnly(on: Boolean) {
        ready.join()
        secrets.wifiOnly = on
        _state.update { it.copy(wifiOnly = on) }
    }

    /**
     * The app came to the front: a pass starts if an account is linked and the person left the automatic synchronisation on, and
     * if the last automatic pass is not a few minutes old only.
     */
    fun appStarted() {
        scope.launch {
            ready.join()
            val now = clock()
            val current = _state.value
            if (current.account != null && current.auto && now - lastAutoAt >= AUTO_GAP_MS) {
                lastAutoAt = now
                syncNow()
            }
        }
    }

    /** True when a pass should run after the app has left the screen: an account is linked and the automatic synchronisation is on. */
    suspend fun wantsBackgroundPass(): Boolean {
        ready.join()
        return !leaving && _state.value.let { it.account != null && it.auto }
    }

    companion object {
        private const val AUTO_GAP_MS = 2 * 60 * 1000L

        /** Time enough to type a password and fetch a second proof, and not so much that the door stays open for nothing. */
        private const val ANSWER_TIMEOUT_MS = 10 * 60 * 1000L

        /**
         * The real service. [clientId] and [clientSecret] are the Google client this build carries, or blank: the person then types
         * one in the settings. [returnUrl] is an address that opens this app: the browser is sent to it once the person has
         * answered on Google's page, which brings the app back to the front. [data] is only called when a pass runs, and so are
         * [works] (what other parts of the app keep that an AI wrote and the person paid for), [secrets] (who keeps the key of
         * the cloud AI) and [journals] (the logs kept for the person as a whole): all follow the person to their other devices.
         */
        fun create(
            context: Context,
            data: () -> LectioData,
            clientId: String?,
            clientSecret: String?,
            returnUrl: String? = null,
            works: () -> List<DocumentWork> = { emptyList() },
            secrets: () -> SecretsPort? = { null },
            journals: () -> List<LibraryWork> = { emptyList() },
        ): LectioSync {
            val app = context.applicationContext
            // The HTTP client is built at the first request, off the main thread: this may be called while a screen is being drawn.
            val http by lazy {
                OkHttpClient.Builder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .writeTimeout(60, TimeUnit.SECONDS)
                    .build()
            }
            // The same client for the bytes of a book, which does not send a request again by itself (see DriveStore).
            val uploader by lazy { http.newBuilder().retryOnConnectionFailure(false).build() }
            val calls = Call.Factory { request -> http.newCall(request) }
            val saved = SyncSecrets.open(app)
            val auth = GoogleAuth(calls)
            val texts = SyncTexts.from(app)
            val clock = System::currentTimeMillis
            val session = GoogleSession(auth, saved, clock)
            val builtIn = if (clientId.isNullOrBlank() || clientSecret.isNullOrBlank()) null else GoogleClient(clientId.trim(), clientSecret.trim())
            // Nothing the synchronisation does may ever stop the app: what a coroutine did not expect ends that coroutine, no more.
            val quiet = CoroutineExceptionHandler { _, _ -> }
            return LectioSync(
                data = data,
                secrets = saved,
                auth = auth,
                session = session,
                remote = DriveStore(calls, session, uploader = { request -> uploader.newCall(request) }),
                ledgers = LedgerStore(File(app.filesDir, "sync/ledger.json")),
                workDirectory = File(app.cacheDir, "sync"),
                texts = texts,
                builtIn = builtIn,
                unmetered = { isUnmetered(app) },
                clock = clock,
                deviceName = Build.MODEL.orEmpty(),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("lectio-sync") + quiet),
                door = { LoopbackDoor(texts.pages, returnUrl) },
                works = works,
                secretsPort = secrets,
                journals = journals,
            )
        }

        private fun isUnmetered(context: Context): Boolean =
            try {
                val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val capabilities = manager?.getNetworkCapabilities(manager.activeNetwork)
                capabilities != null &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            } catch (_: SecurityException) {
                false
            }
    }
}
