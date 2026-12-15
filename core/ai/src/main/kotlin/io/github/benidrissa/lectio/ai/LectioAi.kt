package io.github.benidrissa.lectio.ai

import android.content.Context
import android.net.Uri
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiModelInfo
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.PortableSecret
import io.github.benidrissa.lectio.model.SecretsPort
import io.github.benidrissa.lectio.model.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * The language models of Lectio (design section 2.7): an open model running on the phone through LiteRT-LM, an optional cloud model
 * (Claude, with the person's own key and only with their agreement), and the choice between them. When none answers, the callers
 * fall back to the built-in rules, which are not this module's business.
 *
 * Build one with [create] and keep it for the life of the app.
 */
class LectioAi private constructor(private val parts: Parts) : AiManager, SecretsPort {
    /** Everything this class works with. The app gets the real ones from [create]; tests bring their own. */
    internal class Parts(
        val settings: SettingsRepository,
        val texts: AiTexts,
        /** The models offered for download. */
        val entries: List<CatalogEntry>,
        val resolverSource: () -> android.content.ContentResolver,
        val device: DeviceProfile,
        val network: NetworkState,
        val store: ModelStore,
        val preferences: AiPreferences,
        val keys: CloudKeyStore,
        val cloud: ClaudeCloud,
        val runner: LocalRunner,
        val downloader: ModelDownloader,
        val scope: CoroutineScope,
        val io: CoroutineDispatcher,
        /** Dates the giving and the removal of the cloud key. */
        val clock: () -> Long = System::currentTimeMillis,
    )

    private val texts = parts.texts
    private val store = parts.store
    private val scope = parts.scope
    private val io = parts.io
    private val entries: List<CatalogEntry> = parts.entries
    private val importer = ModelImporter(store)

    override val catalog: List<AiModelInfo> = entries.map { it.info }

    private val state =
        MutableStateFlow(
            AiStatus(
                localSupported = parts.device.localSupported,
                cloudModel = CLOUD_MODEL,
            ),
        )
    override val status: StateFlow<AiStatus> = state.asStateFlow()

    private val busyCalls = AtomicInteger(0)
    private val keyLock = Mutex()
    private val transferLock = Any()
    private var transferJob: Job? = null

    /** The key once decrypted, so that the Keystore is asked only once. Never exposed. */
    @Volatile
    private var cachedKey: String? = null

    /** Cloud calls on their way, so that taking back the agreement (or the key) can stop them. */
    private val cloudCalls = ConcurrentHashMap.newKeySet<Deferred<*>>()

    @Volatile
    private var cloudStopReason: Int = R.string.ai_error_cloud_withdrawn

    /** The saved choices are read in the background; everything that depends on them waits for this. */
    private val loaded: Job =
        scope.launch(io) {
            try {
                store.discardStalePartial(STALE_DOWNLOAD_MILLIS)
                val (installed, all) = readInstalled()
                val hasKey = parts.keys.hasKey()
                state.update {
                    it.copy(
                        installedModel = installed,
                        installedModels = all,
                        cloudKeySet = hasKey,
                        cloudConsent = parts.preferences.cloudConsent(),
                        preference = parts.preferences.preference(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Unreadable storage: the module starts as on a fresh install (cloud off, nothing installed) rather than failing.
            }
        }

    // ---- choosing who answers -------------------------------------------------------------------------------------------

    override suspend fun ready(): AiEngineKind? = ready(LlmRoute.PREFERENCE)

    override suspend fun ready(route: LlmRoute): AiEngineKind? {
        loaded.join()
        return choose(state.value, route)
    }

    private fun choose(status: AiStatus, route: LlmRoute): AiEngineKind? {
        val local = status.localSupported && status.installedModel != null && !parts.runner.engineMissing
        val cloud = status.cloudKeySet && status.cloudConsent
        // A request that names its model gets that one or none. The general preference (RULES_ONLY included: it is about who writes
        // questions) does not apply to it; the person's agreement and key (cloud) or the installed model (phone) are still required.
        when (route) {
            LlmRoute.CLOUD -> return if (cloud) AiEngineKind.CLOUD else null
            LlmRoute.LOCAL -> return if (local) AiEngineKind.LOCAL_MODEL else null
            LlmRoute.PREFERENCE -> Unit
        }
        return when (status.preference) {
            AiPreference.RULES_ONLY -> null
            AiPreference.LOCAL_ONLY -> if (local) AiEngineKind.LOCAL_MODEL else null
            AiPreference.CLOUD -> if (cloud) AiEngineKind.CLOUD else null
            AiPreference.AUTO ->
                when {
                    local -> AiEngineKind.LOCAL_MODEL
                    cloud -> AiEngineKind.CLOUD
                    else -> null
                }
        }
    }

    override suspend fun complete(request: LlmRequest): LlmReply {
        loaded.join()
        busyCalls.incrementAndGet().also { publishBusy() }
        try {
            val reply =
                when (choose(state.value, request.route)) {
                    // Files and pictures are kept at the cloud service: the model on the phone cannot see them, and must not answer as if it had.
                    AiEngineKind.LOCAL_MODEL -> if (carriesNothing(request)) completeLocal(request) else throw LlmException(LlmFailure.NOT_READY, texts.get(R.string.ai_error_not_ready))
                    AiEngineKind.CLOUD -> completeCloud(request)
                    else -> throw LlmException(LlmFailure.NOT_READY, texts.get(R.string.ai_error_not_ready))
                }
            if (request.route == LlmRoute.PREFERENCE) state.update { it.copy(lastError = null) }
            return reply
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            // lastError is the state of question writing, which the AI page shows: a request that names its route (translation) reports
            // its problems itself and must neither set nor clear it.
            if (request.route == LlmRoute.PREFERENCE) state.update { it.copy(lastError = e.message ?: texts.get(R.string.ai_error_not_ready)) }
            throw e
        } catch (e: Exception) {
            // Every known failure is already an LlmException; this is for the one nobody foresaw.
            val unexpected = LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_unexpected), e)
            if (request.route == LlmRoute.PREFERENCE) state.update { it.copy(lastError = unexpected.message) }
            throw unexpected
        } finally {
            busyCalls.decrementAndGet()
            publishBusy()
        }
    }

    /** True when [request] is words only: no file, no picture, in the message or before it. */
    private fun carriesNothing(request: LlmRequest): Boolean =
        request.documents.isEmpty() && request.images.isEmpty() && request.history.none { it.images.isNotEmpty() }

    private suspend fun completeLocal(request: LlmRequest): LlmReply {
        // Read once from the store: the file, the id and the working memory of the model that answers always go together, even
        // while the person is choosing another model or deleting this one.
        val installed = withContext(io) { store.installed() } ?: throw LlmException(LlmFailure.NOT_READY, texts.get(R.string.ai_error_not_ready))
        val contextTokens = entries.firstOrNull { it.info.id == installed.id }?.contextTokens
        try {
            val text = parts.runner.complete(store.modelFile(installed.id), contextTokens, foldHistory(request))
            val model = if (installed.id == ModelCatalog.IMPORTED_ID) "${installed.id}:${installed.name}" else installed.id
            return LlmReply(text = text, engine = AiEngineKind.LOCAL_MODEL, model = model)
        } catch (e: LlmException) {
            // The native library does not load on this phone: say so, and never offer the model again.
            if (parts.runner.engineMissing) state.update { it.copy(localSupported = false) }
            throw e
        }
    }

    private suspend fun completeCloud(request: LlmRequest): LlmReply = cloudCall(request.route) { key -> parts.cloud.complete(key, request) }

    // ---- files kept at the cloud service --------------------------------------------------------------------------------

    override suspend fun deposit(file: File, name: String, keepDays: Int, type: String): String =
        fileCall { key -> parts.cloud.deposit(key, file, name, keepDays.coerceIn(1, MAX_KEEP_DAYS) * SECONDS_A_DAY, type) }

    override suspend fun holds(fileId: String): Boolean = fileCall { key -> parts.cloud.holds(key, fileId) }

    /**
     * A call about a file, under the same watch as a request: the person's key and agreement, and stopped the moment either is
     * taken back. A person who chose the phone alone sends no file either.
     */
    private suspend fun <T> fileCall(block: suspend (String) -> T): T {
        loaded.join()
        if (state.value.preference == AiPreference.LOCAL_ONLY) throw LlmException(LlmFailure.NOT_READY, texts.get(R.string.ai_error_cloud_no_consent))
        try {
            return cloudCall(LlmRoute.CLOUD, block)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            throw e
        } catch (e: Exception) {
            throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_unexpected), e)
        }
    }

    private suspend fun <T> cloudCall(route: LlmRoute, block: suspend (String) -> T): T =
        supervisorScope {
            val call = async(start = CoroutineStart.LAZY) { block(currentKeyOrFail()) }
            // Registered before the check, so that an agreement taken back at any moment either fails the check or stops this call.
            cloudCalls.add(call)
            try {
                requireCloudAllowed(route)
                call.start()
                call.await()
            } catch (e: CancellationException) {
                // Only the call was cancelled, not this coroutine: someone took back the agreement or removed the key.
                if (currentCoroutineContext().isActive) throw LlmException(LlmFailure.NOT_READY, texts.get(cloudStopReason), e)
                throw e
            } finally {
                // A call that never started would otherwise keep the scope waiting.
                call.cancel()
                cloudCalls.remove(call)
            }
        }

    /** The last look before any network use: the person's agreement, the key and the preference must all still be there. */
    private fun requireCloudAllowed(route: LlmRoute) {
        val now = state.value
        val allowedByPreference = route == LlmRoute.CLOUD || now.preference == AiPreference.AUTO || now.preference == AiPreference.CLOUD
        if (!now.cloudConsent || !allowedByPreference) {
            throw LlmException(LlmFailure.NOT_READY, texts.get(R.string.ai_error_cloud_no_consent))
        }
        if (!now.cloudKeySet) throw LlmException(LlmFailure.UNAUTHORIZED, texts.get(R.string.ai_error_cloud_no_key))
    }

    private suspend fun currentKeyOrFail(): String {
        cachedKey?.let { return it }
        val key =
            keyLock.withLock {
                cachedKey ?: withContext(io) { parts.keys.load() }?.also { cachedKey = it }
            }
        if (key == null) {
            // The stored key could not be read (restored backup, lost Keystore key): it has been erased, and the person starts again.
            state.update { it.copy(cloudKeySet = false) }
            throw LlmException(LlmFailure.UNAUTHORIZED, texts.get(R.string.ai_error_cloud_no_key))
        }
        return key
    }

    override suspend fun selfTest(): Result<LlmReply> =
        try {
            Result.success(
                complete(
                    LlmRequest(
                        system = SELF_TEST_SYSTEM,
                        prompt = SELF_TEST_PROMPT,
                        maxOutputTokens = SELF_TEST_TOKENS,
                        temperature = 0.2f,
                    ),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            Result.failure(e)
        }

    // ---- the model on the phone -----------------------------------------------------------------------------------------

    override fun downloadModel(id: String, allowMetered: Boolean) {
        val entry = entries.firstOrNull { it.info.id == id }
        synchronized(transferLock) {
            when {
                entry == null -> fail(R.string.ai_error_download_unknown)
                transferJob?.isActive == true -> fail(R.string.ai_error_download_busy)
                !parts.device.localSupported -> fail(R.string.ai_error_local_unsupported)
                else -> {
                    // Marked at once, so that a second call before the job starts is refused rather than racing it.
                    state.update { it.copy(downloadingModelId = entry.info.id, downloadProgress = 0f, lastError = null) }
                    transferJob = scope.launch(io) { runDownload(entry, allowMetered) }
                }
            }
        }
    }

    private suspend fun runDownload(entry: CatalogEntry, allowMetered: Boolean) {
        try {
            loaded.join()
            if (!parts.network.isOnline()) return fail(R.string.ai_error_download_offline)
            // Mobile data only when the person said so, in the call or in the settings ("Wi-Fi only" switched off).
            val meteredAllowed = allowMetered || !parts.settings.current().wifiOnlyDownloads
            if (parts.network.isMetered() && !meteredAllowed) return fail(R.string.ai_error_download_metered)

            val progress = ProgressReporter()
            when (val outcome = parts.downloader.download(entry) { done, total -> progress.report(done, total, entry.info.id) }) {
                is TransferOutcome.Done -> installed(outcome)
                is TransferOutcome.Failed -> failTransfer(outcome.problem, isImport = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fail(R.string.ai_error_download_interrupted)
        } finally {
            state.update { it.copy(downloadProgress = null, downloadingModelId = null) }
        }
    }

    override fun cancelDownload() {
        val job = synchronized(transferLock) { transferJob } ?: return
        if (!job.isActive) return
        job.cancel()
        scope.launch(io) {
            job.join()
            // Someone who cancels does not want 2 GB left on the phone. (A download cut by the network is kept, to be resumed.)
            synchronized(transferLock) { if (transferJob === job) store.discardPartial() }
        }
    }

    override fun importModel(uri: String) {
        synchronized(transferLock) {
            when {
                transferJob?.isActive == true -> fail(R.string.ai_error_download_busy)
                !parts.device.localSupported -> fail(R.string.ai_error_local_unsupported)
                else -> {
                    // No model id: the file is not in the catalogue. The progress is the copy's.
                    state.update { it.copy(downloadProgress = 0f, downloadingModelId = null, lastError = null) }
                    transferJob = scope.launch(io) { runImport(uri) }
                }
            }
        }
    }

    private suspend fun runImport(uri: String) {
        try {
            loaded.join()
            // The engine may be reading the old file: it lets go before a new one takes its place.
            parts.runner.unload()
            val source =
                try {
                    ModelSource.of(parts.resolverSource(), Uri.parse(uri))
                } catch (_: RuntimeException) {
                    return failTransfer(TransferProblem.Unreadable, isImport = true)
                }
            val progress = ProgressReporter()
            when (val outcome = importer.import(source) { done, total -> progress.report(done, total, null) }) {
                is TransferOutcome.Done -> installed(outcome)
                is TransferOutcome.Failed -> failTransfer(outcome.problem, isImport = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fail(R.string.ai_error_import_unreadable)
        } finally {
            state.update { it.copy(downloadProgress = null, downloadingModelId = null) }
        }
    }

    private suspend fun installed(outcome: TransferOutcome.Done) {
        // The model just installed is the one that answers from now on: the one in memory lets go, the next answer loads it.
        parts.runner.unload()
        val (active, all) = readInstalled()
        state.update { it.copy(installedModel = active ?: store.info(outcome.meta, entries, texts), installedModels = all, lastError = null) }
    }

    /** The model that answers and every model on the phone, in the order of the catalogue, a file picked by the person last. */
    private fun readInstalled(): Pair<AiModelInfo?, List<AiModelInfo>> {
        val order = entries.map { it.info.id }
        val all =
            store.installedAll()
                .map { store.info(it, entries, texts) }
                .sortedBy { info -> order.indexOf(info.id).let { if (it < 0) order.size else it } }
        val active = store.installed()?.let { store.info(it, entries, texts) }
        return active to all
    }

    override suspend fun selectModel(id: String) {
        loaded.join()
        if (state.value.installedModel?.id == id) return
        val chosen = withContext(io) { store.select(id) }
        if (!chosen) return
        // An answer being written is left to finish with the model that started it; the next one loads the model chosen.
        parts.runner.unload()
        val (active, all) = withContext(io) { readInstalled() }
        state.update { it.copy(installedModel = active, installedModels = all, lastError = null) }
    }

    override suspend fun deleteModel(id: String?) {
        loaded.join()
        val target = id ?: state.value.installedModel?.id ?: return
        // Only the model that answers can be in memory: it lets go, and what it was writing stops.
        if (target == state.value.installedModel?.id) parts.runner.unload(cancelRunning = true)
        val removed = withContext(io) { store.delete(target) }
        val (active, all) = withContext(io) { readInstalled() }
        state.update {
            it.copy(
                installedModel = active,
                installedModels = all,
                lastError = if (removed) null else texts.get(R.string.ai_error_delete),
            )
        }
    }

    override fun trimMemory() {
        scope.launch(io) { parts.runner.unloadIfIdle() }
    }

    // ---- the cloud model ------------------------------------------------------------------------------------------------

    override suspend fun setCloudKey(key: String?) {
        loaded.join()
        keyLock.withLock {
            val clean = key?.trim().orEmpty()
            when {
                clean.isEmpty() -> removeKey(parts.clock())
                // A key goes into an HTTP header: printable characters only, and no space. Anything else cannot be a real key,
                // and neither can something many times longer than any key.
                clean.length > MAX_KEY_LENGTH || !clean.all { it in '!'..'~' } -> fail(R.string.ai_error_key_format)
                else -> if (!keepKey(clean, parts.clock())) fail(R.string.ai_error_key_storage)
            }
        }
    }

    /** Called with [keyLock] held. The removal is dated: it is the person's wish, and it follows them to their other devices. */
    private suspend fun removeKey(at: Long) {
        cachedKey = null
        stopCloudCalls(R.string.ai_error_cloud_key_removed)
        withContext(io) {
            parts.keys.erase()
            parts.preferences.setCloudKeyMark(at, removed = true)
        }
        parts.cloud.reset()
        state.update { it.copy(cloudKeySet = false) }
    }

    /** Called with [keyLock] held. False when the phone's key storage refused the key: nothing has changed then. */
    private suspend fun keepKey(clean: String, at: Long): Boolean {
        val saved =
            withContext(io) {
                parts.keys.save(clean).also { if (it) parts.preferences.setCloudKeyMark(at, removed = false) }
            }
        if (!saved) return false
        cachedKey = clean
        parts.cloud.reset()
        state.update { it.copy(cloudKeySet = true, lastError = null) }
        return true
    }

    // ---- the key, as it follows the person to their other devices ----------------------------------------------------------

    /**
     * The key as the synchronisation carries it: the only door by which it leaves this module, and it leads to the person's own
     * Drive folder, sealed. The agreement to send text to the cloud is not part of it: it is given on each device.
     */
    override suspend fun cloudKey(): PortableSecret {
        loaded.join()
        return keyLock.withLock {
            val key = cachedKey ?: withContext(io) { parts.keys.load() }?.also { cachedKey = it }
            val at = withContext(io) { parts.preferences.cloudKeyAt() }
            when {
                key != null -> PortableSecret(key, at)
                // No key and the mark of a removal: the person removed it, then. Without the mark it was never given, or was lost
                // with the phone's key storage, which is nobody's wish: nothing is removed anywhere for that.
                withContext(io) { parts.preferences.cloudKeyRemoved() } -> PortableSecret(null, at)
                else -> {
                    if (state.value.cloudKeySet) state.update { it.copy(cloudKeySet = false) }
                    PortableSecret(null, 0L)
                }
            }
        }
    }

    override suspend fun adoptCloudKey(secret: PortableSecret): Boolean {
        loaded.join()
        return keyLock.withLock {
            // What the person said on this device after the moment the folder speaks of is what counts (they may have typed a key
            // while the synchronisation was looking): it is not undone here, and the next synchronisation carries it.
            val said = withContext(io) { parts.keys.hasKey() || parts.preferences.cloudKeyRemoved() }
            if (said && withContext(io) { parts.preferences.cloudKeyAt() } > secret.at) return@withLock false
            val clean = secret.value?.trim().orEmpty()
            when {
                secret.value == null -> {
                    removeKey(secret.at)
                    true
                }
                // What comes from the folder is held to the same rule as what is typed: anything else is not a key, and is not kept.
                clean.isEmpty() || clean.length > MAX_KEY_LENGTH || !clean.all { it in '!'..'~' } -> false
                else -> keepKey(clean, secret.at)
            }
        }
    }

    override suspend fun setCloudConsent(consent: Boolean) {
        loaded.join()
        // The flag changes first, in memory: any call that looks from now on sees it, before the disk is even touched.
        state.update { it.copy(cloudConsent = consent) }
        if (!consent) {
            stopCloudCalls(R.string.ai_error_cloud_withdrawn)
            parts.cloud.reset()
        }
        withContext(io) { parts.preferences.setCloudConsent(consent) }
    }

    private fun stopCloudCalls(reason: Int) {
        cloudStopReason = reason
        cloudCalls.toList().forEach { it.cancel() }
    }

    override suspend fun setPreference(preference: AiPreference) {
        loaded.join()
        state.update { it.copy(preference = preference) }
        withContext(io) { parts.preferences.setPreference(preference) }
    }

    // ---- helpers --------------------------------------------------------------------------------------------------------

    private fun publishBusy() {
        val busy = busyCalls.get() > 0
        state.update { if (it.busy == busy) it else it.copy(busy = busy) }
    }

    private fun fail(message: Int, vararg args: Any) {
        state.update { it.copy(lastError = texts.get(message, *args)) }
    }

    private fun failTransfer(problem: TransferProblem, isImport: Boolean) {
        when (problem) {
            is TransferProblem.NotEnoughSpace -> {
                val missing = (problem.neededBytes - problem.freeBytes).coerceAtLeast(1L)
                fail(R.string.ai_error_download_space, texts.size(missing))
            }
            TransferProblem.Interrupted ->
                fail(if (parts.network.isOnline()) R.string.ai_error_download_interrupted else R.string.ai_error_download_offline)
            is TransferProblem.Http -> fail(R.string.ai_error_download_http, problem.code)
            TransferProblem.NotAModel -> fail(if (isImport) R.string.ai_error_import_invalid else R.string.ai_error_download_invalid)
            TransferProblem.WrongSize -> fail(R.string.ai_error_download_size)
            TransferProblem.Unreadable -> fail(R.string.ai_error_import_unreadable)
        }
    }

    /** Publishes progress without flooding the flow: a download reports for every few hundred kilobytes. */
    private inner class ProgressReporter {
        private var last = -1f

        fun report(done: Long, total: Long, modelId: String?) {
            val fraction = if (total > 0) (done.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
            if (last >= 0f && abs(fraction - last) < PROGRESS_STEP && fraction < 1f) return
            last = fraction
            state.update { it.copy(downloadProgress = fraction, downloadingModelId = modelId) }
        }
    }

    companion object {
        private const val SELF_TEST_SYSTEM = "Tu es un assistant qui répond toujours en français, en une seule phrase courte."
        private const val SELF_TEST_PROMPT = "Quelle est la capitale de la France ?"
        private const val SELF_TEST_TOKENS = 96
        private const val PROGRESS_STEP = 0.005f
        private const val STALE_DOWNLOAD_MILLIS = 30L * 24 * 60 * 60 * 1000

        /** The longest the service keeps a deposit, in days. */
        private const val MAX_KEEP_DAYS = 90
        private const val SECONDS_A_DAY = 86_400L

        /**
         * The app's one [LectioAi]. [settings] gives `wifiOnlyDownloads`. Everything else (the model, the choices, the encrypted key)
         * is kept in this module's own private storage. Cheap to call: files and preferences are read in the background.
         */
        fun create(context: Context, settings: SettingsRepository): LectioAi {
            val app = context.applicationContext ?: context
            val texts = AiTexts(app)
            // A single thread of its own: the engine is not thread-safe, and loading it must not block anything else.
            val worker =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(null, runnable, "lectio-ai-engine", WORKER_STACK_BYTES).apply { isDaemon = true }
                }.asCoroutineDispatcher()
            val store = ModelStore(File(app.noBackupFilesDir, "ai"))
            val http =
                OkHttpClient.Builder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .writeTimeout(20, TimeUnit.SECONDS)
                    // A model takes many minutes to arrive: no limit on the whole call.
                    .callTimeout(0, TimeUnit.MILLISECONDS)
                    .build()
            return LectioAi(
                Parts(
                    settings = settings,
                    texts = texts,
                    entries = ModelCatalog.build(texts),
                    resolverSource = { app.contentResolver },
                    device = DeviceProfile.read(app),
                    network = SystemNetworkState(app),
                    store = store,
                    preferences = AiPreferences.open(app),
                    keys = CloudKeyStore.open(app),
                    cloud = ClaudeCloud(texts),
                    // The LiteRT-LM classes are only named here, inside the lambda: nothing of them loads on an unsupported phone.
                    runner = LocalRunner(factory = { LiteRtLmEngineFactory }, worker = worker, texts = texts),
                    downloader = ModelDownloader(http, store),
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
                    io = Dispatchers.IO,
                ),
            )
        }

        internal fun create(parts: Parts): LectioAi = LectioAi(parts)

        private const val WORKER_STACK_BYTES = 8L * 1024 * 1024

        /** Far above the length of any real key. */
        private const val MAX_KEY_LENGTH = 512
    }
}
