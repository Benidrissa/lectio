package io.github.benidrissa.lectio.app.feed

import android.content.Context
import android.content.SharedPreferences
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.engagement.LectioEngagement
import io.github.benidrissa.lectio.feed.service.FeedServiceImpl
import io.github.benidrissa.lectio.feed.service.FeedSourcesImpl
import io.github.benidrissa.lectio.feed.service.FeedSupplySource
import io.github.benidrissa.lectio.feed.service.PaceAdvisor
import io.github.benidrissa.lectio.feed.service.PaceSource
import io.github.benidrissa.lectio.feed.service.QuestBoardReader
import io.github.benidrissa.lectio.feed.service.QuestSource
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What the app shell needs of Flux: the service and the supply count for the screen, and what decides where the app opens.
 * [service] is null when the layer could not be built; the app then opens on the library and Flux shows a line saying so.
 */
internal class FeedModule(
    val service: FeedService?,
    val supply: FeedSupplySource?,
    private val switch: FluxSwitch,
    /** The quests of the day, read from the same log as the service; null when the layer could not be built. */
    val quests: QuestSource? = null,
    /** How to adapt a run to the person, read from the same log; null when the layer could not be built. */
    val pace: PaceSource? = null,
) {
    /** What is known at once of the preferences that decide where the app opens; null when Flux cannot be used. */
    fun startPrefs(): EngagementPrefs? =
        if (service == null) null else EngagementPrefs(enabled = switch.enabled && !switch.failedStart)

    /** Flux is about to be shown as the first screen of this start. */
    fun onStartingOnFlux() = switch.markStarting()

    /**
     * The Flux screen has settled its first load on something that works (a card, an end state, the disabled state): the next start
     * may open on it again. It is not called while Flux is unavailable.
     */
    fun onFirstFrame() = switch.markFrameDrawn()

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /**
         * Builds the layer over the library of the app (the same instance as the graph's) and the engagement database. Opens no
         * file: Room opens each at its first query, which the service makes off the main thread. Never throws, whatever the failure: an
         * [OutOfMemoryError] alone is rethrown, since the app cannot go on without memory anyway.
         */
        fun create(context: Context): FeedModule {
            val switch = FluxSwitch(context)
            return try {
                val app = context.applicationContext
                val data = LectioData.create(app)
                val engagement = LectioEngagement.create(app)
                val sources =
                    FeedSourcesImpl(
                        documents = data.documents,
                        reviews = data.reviews,
                        questionsOf = { data.questionStore.list(it) },
                        recallsOf = { data.recallStore.observe(it).first() },
                    )
                val service = MirroringFeedService(FeedServiceImpl(engagement.store, sources, data.reviews), switch)
                scope.launch { service.correctMirror() }
                FeedModule(service, sources, switch, QuestBoardReader(engagement.store, sources), PaceAdvisor(engagement.store))
            } catch (oom: OutOfMemoryError) {
                throw oom
            } catch (_: Throwable) {
                FeedModule(null, null, switch)
            }
        }
    }
}

/** Keeps the switch's copy of `enabled` equal to the stored preferences, which the start reads without opening the database. */
private class MirroringFeedService(private val inner: FeedService, private val switch: FluxSwitch) : FeedService by inner {
    private val lock = Any()
    private var updated = false

    override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
        var enabled: Boolean? = null
        inner.updatePrefs { old -> transform(old).also { enabled = it.enabled } }
        enabled?.let { value ->
            synchronized(lock) {
                updated = true
                switch.enabled = value
            }
        }
    }

    /**
     * Once, at the start: reads the real preferences and corrects the copy if it differs. When they cannot be read (the engagement
     * database does not open) the copy says "not enabled", so that the next start opens on the library; a later successful read
     * puts it right again.
     */
    suspend fun correctMirror() {
        val real =
            try {
                inner.prefs().enabled
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
        // A change made by the reader meanwhile is newer than what was read.
        synchronized(lock) { if (!updated && switch.enabled != real) switch.enabled = real }
    }
}

/**
 * The two things the start needs before any database is opened, in the preferences file the theme cache already uses: a copy of
 * `prefs.enabled`, and a marker that makes the app open on the library when the last start on Flux did not reach a frame.
 *
 * The marker: [markStarting] writes "starting"; [markFrameDrawn] clears it, and the Flux screen calls it only when its first load has
 * settled, so the marker also covers a crash during that load. A new process that finds "starting" knows the previous start on Flux
 * ended before that: it opens on the library ([failedStart]) and the marker becomes "failed", which stays until the Flux tab has
 * settled once more (the reader opened it and it worked). Nothing here throws.
 */
internal class FluxSwitch(context: Context) {
    private val preferences: SharedPreferences? = runCatching { context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE) }.getOrNull()

    /** Whether Flux is on, as far as the start knows. True until the reader switched it off. */
    var enabled: Boolean
        get() = runCatching { preferences?.getBoolean(KEY_ENABLED, true) }.getOrNull() ?: true
        set(value) {
            runCatching { preferences?.edit()?.putBoolean(KEY_ENABLED, value)?.apply() }
        }

    /** True when the previous start on Flux did not reach a frame and the Flux tab has not drawn one since. */
    @Volatile
    var failedStart: Boolean = false
        private set

    init {
        val marker = readMarker()
        if (marker == STARTING) writeMarker(FAILED)
        failedStart = marker == STARTING || marker == FAILED
    }

    fun markStarting() = writeMarker(STARTING)

    fun markFrameDrawn() {
        writeMarker(null)
        failedStart = false
    }

    private fun readMarker(): String? = runCatching { preferences?.getString(KEY_START, null) }.getOrNull()

    /** Committed, not applied: the marker must be on disk before the screen that may crash is composed. */
    private fun writeMarker(value: String?) {
        runCatching {
            val editor = preferences?.edit() ?: return
            if (value == null) editor.remove(KEY_START) else editor.putString(KEY_START, value)
            editor.commit()
        }
    }

    internal companion object {
        const val FILE = "lectio_app"
        const val KEY_ENABLED = "flux_enabled"
        const val KEY_START = "flux_start"
        private const val STARTING = "starting"
        private const val FAILED = "failed"
    }
}
