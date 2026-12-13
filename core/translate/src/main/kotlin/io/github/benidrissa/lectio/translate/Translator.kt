package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.CloudModels
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.DocumentTranslation
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.TranslationAvailability
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationException
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSession
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.WordMeaning
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/** The numbers that shape how the translator behaves. Tests shrink the delays; the app keeps the defaults. */
internal data class Tuning(
    /** Requests in flight at once on the cloud, once the first one has begun to answer (the cache is not readable before). */
    val inFlightCloud: Int = 3,
    /** Words translated ahead of the screen while the person reads: three or four pages, and never more. */
    val aheadWords: Int = 1_200,
    /** The reading ahead starts again only when fewer than this many words of it are left. */
    val refillWords: Int = 600,
    /** And it looks at no more than this many blocks after the screen, whatever their length: a document of empty blocks costs nothing to scan. */
    val maxAheadBlocks: Int = 400,
    /** The same window must stay this long before anything is asked for. */
    val settleMs: Long = 500,
    /** The window the reader reports is cut at this many words: a screen never shows more, and a bug must not cost a book. */
    val maxScreenWords: Int = 1_000,
    /** The table of contents is translated this many titles at a time at most: what it shows and a little after, one request. */
    val maxTitles: Int = 40,
    /**
     * And a title has this many words at most: a paragraph that the import took for a heading is not translated through the table (a
     * table of forty of them would be pages of text nobody is reading). It is translated where it is read, in the text.
     */
    val maxTitleWords: Int = 40,
    // The SDK has already retried twice (0.5 to 8 seconds) when an error reaches this module: these waits are for what lasts longer.
    // Each outer retry is up to three attempts of the SDK, so they are few.
    val networkBackoffMs: List<Long> = listOf(5_000),
    val rateBackoffMs: List<Long> = listOf(10_000, 30_000, 60_000),
    val busyBackoffMs: List<Long> = listOf(15_000, 60_000),
    /** After the backoff is used up, wait this long, then try again, up to [maxCooldowns] times. */
    val cooldownMs: Long = 60_000,
    val maxCooldowns: Int = 3,
    /** Batches in a row that mostly fail the checks before the work stops, to avoid paying for nothing. */
    val qualityBreaker: Int = 2,
    /** Time the cloud keeps the stable prompt in its cache: a little less than five minutes. */
    val cacheWarmMs: Long = 4 * 60_000L,
    /** What stored translations may take on the phone, all documents together. Whole documents are removed beyond it, oldest first. */
    val maxStoreBytes: Long = 100L * 1024 * 1024,
)

/**
 * Translation between French and English with a language model: the cloud model first (the person's own key and agreement), the model
 * on the phone only when the person chose it. See [Translator]. Pure Kotlin: the app gives it the repositories, the model client, the
 * directory of each document's translations, and a scope that lives as long as the app.
 *
 * What is sent, and when: only the text on screen and, when the person allows it, a few pages after it, once the screen has stopped
 * moving; never a whole document. Everything translated is kept on the phone and never paid for twice.
 */
class LectioTranslator internal constructor(
    private val documents: DocumentRepository,
    private val llm: LlmClient,
    private val status: () -> AiStatus?,
    private val settings: SettingsRepository,
    directoryFor: (String) -> File,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val tuning: Tuning,
    private val newId: () -> String,
    private val io: CoroutineDispatcher,
) : Translator {
    /**
     * @param documents the library: the content of a document, its title and kind, and the list of documents.
     * @param ai the model manager: it answers the requests ([LlmClient]) and says what is installed ([AiManager.status]).
     * @param settings the person's choices ([io.github.benidrissa.lectio.model.AppSettings.translation]), read each time they matter.
     * @param directoryFor the directory of a document's translations: the document's own directory plus `translations`, so that
     * deleting a document deletes its translations. It need not exist yet.
     * @param scope lives as long as the app; the sessions work in it.
     */
    constructor(
        documents: DocumentRepository,
        ai: AiManager,
        settings: SettingsRepository,
        directoryFor: (String) -> File,
        scope: CoroutineScope,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(documents, ai, { ai.status.value }, settings, directoryFor, scope, clock, Tuning(), ::randomId, Dispatchers.IO)

    private val store = TranslationStore(directoryFor, clock, io)
    private val states = DocumentStates(directoryFor, io, clock)
    private val env = Env(documents, llm, settings, store, states, scope, clock, tuning, newId)
    private var trimmed = false

    // ---- who translates ---------------------------------------------------------------------------------------------------

    /** The engine for a word lookup: the phone's when the person chose it, else the cloud when it is ready, else the phone's model if installed, else nobody. */
    private suspend fun chooseEngine(): AiEngineKind? {
        val phoneOnly = settings.current().translation.phoneOnly
        if (!phoneOnly && llm.ready(LlmRoute.CLOUD) != null) return AiEngineKind.CLOUD
        return if (llm.ready(LlmRoute.LOCAL) != null) AiEngineKind.LOCAL_MODEL else null
    }

    override suspend fun availability(): TranslationAvailability {
        val phoneOnly = settings.current().translation.phoneOnly
        val cloud = !phoneOnly && llm.ready(LlmRoute.CLOUD) != null
        val local = llm.ready(LlmRoute.LOCAL) != null
        val now = status()
        val hint =
            when {
                cloud -> TranslationHint.NONE
                phoneOnly -> if (local) TranslationHint.NONE else TranslationHint.INSTALL_LOCAL_MODEL
                // Nothing provided for the cloud: the phone translates meanwhile if it can, and the hint says what would do better.
                now != null && !now.cloudKeySet -> if (local) TranslationHint.ADD_CLOUD_KEY else TranslationHint.INSTALL_LOCAL_MODEL
                now != null && !now.cloudConsent -> if (local) TranslationHint.GIVE_CONSENT else TranslationHint.INSTALL_LOCAL_MODEL
                local -> TranslationHint.ADD_CLOUD_KEY
                else -> TranslationHint.INSTALL_LOCAL_MODEL
            }
        val engine = if (cloud) AiEngineKind.CLOUD else if (local) AiEngineKind.LOCAL_MODEL else null
        return TranslationAvailability(engine, cloud, local, hint)
    }

    // ---- what is remembered about a document ----------------------------------------------------------------------------------

    override fun document(documentId: String): Flow<DocumentTranslation> =
        flow { emitAll(states.state(documentId).map { it.toPublic() }.distinctUntilChanged()) }

    override suspend fun setDisplay(documentId: String, display: TranslationDisplay) {
        if (documents.get(documentId) == null) return
        states.update(documentId) { it.copy(display = display) }
    }

    override suspend fun setSourceLanguage(documentId: String, language: String?) {
        if (language != null && language != "fr" && language != "en") return
        if (documents.get(documentId) == null) return
        states.update(documentId) { it.copy(sourceLanguage = language) }
    }

    // ---- a session ----------------------------------------------------------------------------------------------------------------

    override fun open(documentId: String, direction: TranslationDirection): TranslationSession {
        if (!trimmed) {
            trimmed = true
            // Once per run, and in the background: the stored translations stay under their bound.
            scope.launch {
                try {
                    store.trim(documents.observeAll().first().map { it.id }, tuning.maxStoreBytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Housekeeping only: a failure here must never reach the person.
                }
            }
        }
        return Session(env, documentId, direction)
    }

    // ---- one word -----------------------------------------------------------------------------------------------------------------

    /** What a lookup is about: the same long press (direction, selection, sentence) is the same question. */
    private data class LookupKey(val direction: TranslationDirection, val selection: String, val sentence: String)

    /** The meanings answered so far, for the life of the process (a small least-recently-used memory), and the lookups on their way. */
    private val meanings =
        object : LinkedHashMap<LookupKey, WordMeaning>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LookupKey, WordMeaning>?): Boolean = size > MAX_MEANINGS
        }
    private val lookupsOnTheirWay = HashMap<LookupKey, CompletableDeferred<Result<WordMeaning>>>()
    private val lookupLock = Any()

    /**
     * The meaning of a word in its sentence. Answered from memory, at no cost, when the same selection of the same sentence has been
     * looked up already (even when the document's spending stands at a pause). A lookup is sent in the translator's own scope: when the
     * caller leaves, it finishes, its answer is kept and its cost is counted, and the caller who comes back finds it. When the
     * document's spending has reached a step that the person has not accepted, a new lookup is not sent and fails with
     * [TranslationProblem.SPENDING_PAUSE].
     */
    override suspend fun lookup(request: LookupRequest): Result<WordMeaning> {
        val key = LookupKey(request.direction, request.selection.trim(), request.sentence.trim())
        remembered(key)?.let { return it }
        val engine = chooseEngine() ?: return Result.failure(TranslationException(TranslationProblem.NO_ENGINE))
        if (engine == AiEngineKind.CLOUD && spendingPaused(request.documentId)) return Result.failure(TranslationException(TranslationProblem.SPENDING_PAUSE))
        val answer: CompletableDeferred<Result<WordMeaning>>
        val mine: Boolean
        synchronized(lookupLock) {
            val known = meanings[key]
            if (known != null) return Result.success(known)
            val onTheirWay = lookupsOnTheirWay[key]
            if (onTheirWay != null) {
                answer = onTheirWay
                mine = false
            } else {
                answer = CompletableDeferred()
                lookupsOnTheirWay[key] = answer
                mine = true
            }
        }
        if (mine) {
            scope.launch {
                val result =
                    try {
                        send(request, engine)
                    } catch (e: CancellationException) {
                        answer.cancel(e)
                        synchronized(lookupLock) { lookupsOnTheirWay.remove(key) }
                        throw e
                    } catch (e: Exception) {
                        Result.failure(TranslationException(TranslationProblem.SERVICE_BUSY, e.message, e))
                    }
                synchronized(lookupLock) {
                    result.getOrNull()?.let { meanings[key] = it }
                    lookupsOnTheirWay.remove(key)
                }
                answer.complete(result)
            }
        }
        return answer.await()
    }

    private fun remembered(key: LookupKey): Result<WordMeaning>? = synchronized(lookupLock) { meanings[key] }?.let { Result.success(it) }

    /** True when the spending of [documentId] stands at a step that the person has not accepted: see [Spending]. */
    private suspend fun spendingPaused(documentId: String?): Boolean {
        if (documentId == null) return false
        val state = states.state(documentId).value
        return Spending.mustPause(state.spentUsd, state.acceptedUsd, settings.current().translation.spendingStepUsd)
    }

    private suspend fun send(request: LookupRequest, engine: AiEngineKind): Result<WordMeaning> {
        val llmRequest = Requests.lookup(request, engine, newId())
        val reply =
            try {
                llm.complete(llmRequest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LlmException) {
                // The service may have billed an answer it could not use (a refusal, an answer cut short).
                e.usage?.let { addSpending(request.documentId, Pricing.usd(it, CloudModels.MAIN)) }
                return Result.failure(TranslationException(problemOf(e), e.message, e))
            }
        addSpending(request.documentId, Pricing.cost(llmRequest, reply))
        val meaning = WordHelp.parse(reply, request.direction) ?: return Result.failure(TranslationException(TranslationProblem.QUALITY, "unreadable answer"))
        return Result.success(meaning)
    }

    /**
     * What a lookup costs is counted in the document's spending, so that the figure shown is the bill (a lookup is stopped by the
     * spending step like the translation is: see [lookup]). Nothing is counted without a document, or for a document that is gone.
     */
    private suspend fun addSpending(documentId: String?, usd: Double) {
        if (documentId == null || usd <= 0 || documents.get(documentId) == null) return
        states.update(documentId) { it.copy(spentUsd = it.spentUsd + usd) }
    }

    private fun problemOf(e: LlmException): TranslationProblem =
        when {
            e.detail == LlmDetail.BILLING -> TranslationProblem.BILLING
            e.failure == LlmFailure.UNAUTHORIZED -> TranslationProblem.KEY_REFUSED
            e.failure == LlmFailure.RATE_LIMITED -> TranslationProblem.RATE_LIMITED
            e.failure == LlmFailure.NETWORK -> TranslationProblem.OFFLINE
            e.failure == LlmFailure.OUT_OF_MEMORY -> TranslationProblem.OUT_OF_MEMORY
            e.failure == LlmFailure.NOT_READY -> TranslationProblem.NO_ENGINE
            else -> TranslationProblem.SERVICE_BUSY
        }

    // ---- storage ----------------------------------------------------------------------------------------------------------------

    override suspend fun storedBytes(): Long = store.sizeBytes(documents.observeAll().first().map { it.id })

    override suspend fun clear(documentId: String?) {
        synchronized(lookupLock) { meanings.clear() }
        val ids = if (documentId != null) listOf(documentId) else documents.observeAll().first().map { it.id }
        for (id in ids) {
            if (store.sizeBytes(listOf(id)) == 0L) continue
            // Erasing is the person's wish, and it is dated: the synchronisation then carries it to their other devices, instead of
            // bringing back from them what was just erased here. Dated first, erased second: a synchronisation that comes in
            // between already knows, and takes nothing back.
            states.update(id) { it.copy(erasedAt = maxOf(clock(), it.erasedAt + 1)) }
            store.clear(id)
        }
    }

    // ---- what follows the person to their other devices ------------------------------------------------------------------------

    /**
     * The translations as the synchronisation carries them from device to device (see [DocumentWork]): everything kept for a
     * document, of both engines, with its glossary, what it has cost and the language the person corrected. How the document is
     * shown is taken from another device only by one that remembers nothing of its own: it is a way of reading, chosen on each.
     *
     * The spending is the larger of the two devices' figures: what was spent on both at the very same time, between two
     * synchronisations, is counted once. It stays an estimate, as it always was.
     */
    val work: DocumentWork =
        object : DocumentWork {
            override val name: String = "translations"

            override suspend fun stamp(documentId: String): String {
                val files = store.stamp(documentId)
                val state = states.state(documentId).value
                val about = if (state.travels()) "${state.erasedAt}:${state.spentUsd}:${state.acceptedUsd}:${state.sourceLanguage.orEmpty()}" else ""
                if (files.isEmpty() && about.isEmpty()) return ""
                val digest = MessageDigest.getInstance("SHA-256").digest("$files#$about".toByteArray(Charsets.UTF_8))
                return digest.take(12).joinToString("") { "%02x".format(it) }
            }

            override suspend fun export(documentId: String, directory: File) {
                store.exportTo(documentId, directory)
                val state = states.state(documentId).value
                if (state.travels() || state.display != TranslationDisplay.ORIGINAL) states.export(state, File(directory, TranslationStore.STATE_FILE))
            }

            override suspend fun merge(documentId: String, directory: File): WorkMerge {
                if (documents.get(documentId) == null) return WorkMerge()
                val theirs = states.foreign(File(directory, TranslationStore.STATE_FILE)) ?: StoredState()
                val fresh = !states.exists(documentId)
                val mine = states.state(documentId).value
                val files =
                    store.mergeFrom(
                        documentId,
                        directory.takeIf { it.isDirectory },
                        erasedAt = maxOf(mine.erasedAt, theirs.erasedAt),
                        // Erased on the other device since: the terms settled by what is erased go with it.
                        forgetGlossary = theirs.erasedAt > mine.erasedAt,
                        // Erased here since: the other side's terms are those of what was erased.
                        ignoreTheirGlossary = mine.erasedAt > theirs.erasedAt,
                    )
                var took = files.took
                var ahead = files.ahead
                states.update(documentId) { now ->
                    val spent = maxOf(now.spentUsd, theirs.spentUsd)
                    val next =
                        now.copy(
                            display = if (fresh) theirs.display else now.display,
                            sourceLanguage = now.sourceLanguage ?: theirs.sourceLanguage,
                            spentUsd = spent,
                            acceptedUsd = maxOf(now.acceptedUsd, theirs.acceptedUsd).coerceAtMost(spent),
                            erasedAt = maxOf(now.erasedAt, theirs.erasedAt),
                        )
                    if (next != now) took = true
                    if (next.erasedAt > theirs.erasedAt || next.spentUsd > theirs.spentUsd || next.acceptedUsd > theirs.acceptedUsd || (next.sourceLanguage != null && theirs.sourceLanguage == null)) ahead = true
                    next
                }
                return WorkMerge(took, ahead)
            }
        }

    /** True when the state says something worth carrying to another device. */
    private fun StoredState.travels(): Boolean = erasedAt != 0L || spentUsd != 0.0 || acceptedUsd != 0.0 || sourceLanguage != null
}

private const val MAX_MEANINGS = 300

private val random = SecureRandom()

/** Five letters and digits: enough that a document cannot guess the closing tag of a request it has never seen. */
internal fun randomId(): String {
    val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
    return buildString { repeat(5) { append(alphabet[random.nextInt(alphabet.length)]) } }
}
