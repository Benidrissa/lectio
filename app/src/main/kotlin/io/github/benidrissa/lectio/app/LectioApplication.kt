package io.github.benidrissa.lectio.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.benidrissa.lectio.app.feed.FeedModule
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.app.reminders.AndroidNudgePoster
import io.github.benidrissa.lectio.app.reminders.GateNudgePermission
import io.github.benidrissa.lectio.app.reminders.NudgeMemory
import io.github.benidrissa.lectio.app.reminders.NudgeOfferBridge
import io.github.benidrissa.lectio.app.reminders.NudgeOffers
import io.github.benidrissa.lectio.app.reminders.NudgePlanning
import io.github.benidrissa.lectio.app.reminders.ReplanningFeedService
import io.github.benidrissa.lectio.app.reminders.ReviewReminders
import io.github.benidrissa.lectio.app.reminders.WorkNudgeJobs
import io.github.benidrissa.lectio.app.sync.SyncJobs
import io.github.benidrissa.lectio.app.sync.SyncLinkingService
import io.github.benidrissa.lectio.model.FeedService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Holds the graph of the app for the process. Nothing is opened here: the graph builds its parts when a screen asks for them, so the
 * start of the process is as short as it can be.
 */
class LectioApplication : Application() {
    internal val notificationGate: NotificationGate by lazy {
        NotificationGate(this).also { gate ->
            // The permission was answered, whatever asked for it: the offer of a reminder on the Flux screen is read again.
            gate.onAnswered = { nudgeBridge?.refresh() }
        }
    }

    internal val graph: AppGraph by lazy { AppGraph(this, notificationGate) }

    internal val feed: FeedModule by lazy { FeedModule.create(this) }

    private val nudgeMemory: NudgeMemory by lazy { NudgeMemory(this) }

    /** The reminders of Flux. One instance, so that planning and firing never run at the same time. */
    internal val nudges: NudgePlanning by lazy {
        NudgePlanning(feed.service, graph.settings, nudgeMemory, WorkNudgeJobs(this), AndroidNudgePoster(this), foreground = { inForeground.get() })
    }

    /** The two questions the Flux screen puts about reminders: whether to ask them, and what an answer does. */
    internal val nudgeOffers: NudgeOffers by lazy {
        NudgeOffers(feed.service, graph.settings, nudgeMemory, GateNudgePermission(notificationGate), replan = { nudges.plan() })
    }

    /** What the Flux screen is told about reminders, and what its answers do; null without Flux. */
    internal val nudgeBridge: NudgeOfferBridge? by lazy { feed.service?.let { NudgeOfferBridge(nudgeOffers, appScope) } }

    /** Flux for the settings: each change of its preferences plans the reminders again. Null when Flux could not be built. */
    internal val feedSettings: FeedService? by lazy {
        feed.service?.let { service ->
            ReplanningFeedService(service, written = { nudges.preferencesChosen() }) {
                appScope.launch {
                    runCatching { nudges.plan() }
                    // The reminders were changed in the settings: what the Flux screen may ask has changed with them.
                    runCatching { nudgeBridge?.refresh() }
                }
            }
        }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** True while the app is in front: set by the lifecycle's observer on the main thread, read by the jobs on any thread. */
    private val inForeground = AtomicBoolean(false)
    private val planningStarted = AtomicBoolean(false)
    private val linkingFollowed = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        // When the app leaves the screen, what the reader still holds in memory (the position, the blocks seen) is written.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    inForeground.set(true)
                    appScope.launch {
                        runCatching { nudges.appSeen() }
                        // After the planning: it may have found the three ignored reminders that the Flux screen asks about.
                        runCatching { nudgeBridge?.refresh() }
                    }
                    // With a Google account linked, what the other devices did is fetched now. Without one, this does nothing.
                    appScope.launch { runCatching { graph.synchronisation.appStarted() } }
                    // From the first time the app is in front: while the person is on Google's page linking their account, a
                    // service keeps the app awake to hear the browser come back.
                    if (linkingFollowed.compareAndSet(false, true)) {
                        appScope.launch { runCatching { SyncLinkingService.follow(this@LectioApplication, graph.sync.state) } }
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    inForeground.set(false)
                    appScope.launch {
                        runCatching { graph.flush() }
                        // Once the position is written, it is sent: by a job, because the process may not live long enough to do it.
                        runCatching { if (graph.synchronisation.wantsBackgroundPass()) SyncJobs.plan(this@LectioApplication) }
                    }
                    appScope.launch { runCatching { nudges.appSeen() } }
                }
            },
        )
    }

    /**
     * Keeps the daily review job planned for the hour chosen in the settings: planned at app start and again whenever the hour or the
     * switch changes. It runs from the activity, not from [onCreate], so that the process the job itself wakes does not re-plan the job
     * it is running. The daily planning job is made, or cancelled, by each planning as reminders can, or cannot, be sent. Calling it
     * again does nothing.
     */
    internal fun startReminderPlanning() {
        if (!planningStarted.compareAndSet(false, true)) return
        appScope.launch {
            graph.settings.settings
                .map { it.remindersEnabled to it.reminderHour }
                .distinctUntilChanged()
                .collect { (enabled, hour) ->
                    runCatching { ReviewReminders.plan(this@LectioApplication, enabled, hour) }
                    runCatching { nudges.plan() }
                    runCatching { nudgeBridge?.refresh() }
                }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // From "the process is in the background list" up: the model on the phone is the biggest thing held, and a person who comes
        // back later can wait a few seconds for it to load again.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) graph.trimMemory()
    }
}
