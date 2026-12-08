package io.github.benidrissa.lectio.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.benidrissa.lectio.app.feed.FeedModule
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.app.reminders.ReviewReminders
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
    internal val notificationGate: NotificationGate by lazy { NotificationGate(this) }

    internal val graph: AppGraph by lazy { AppGraph(this, notificationGate) }

    internal val feed: FeedModule by lazy { FeedModule.create(this) }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val planningStarted = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        // When the app leaves the screen, what the reader still holds in memory (the position, the blocks seen) is written.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    appScope.launch { runCatching { graph.flush() } }
                }
            },
        )
    }

    /**
     * Keeps the daily review job planned for the hour chosen in the settings: planned at app start and again whenever the hour or the
     * switch changes. It runs from the activity, not from [onCreate], so that the process the job itself wakes does not re-plan the job
     * it is running. Calling it again does nothing.
     */
    internal fun startReminderPlanning() {
        if (!planningStarted.compareAndSet(false, true)) return
        appScope.launch {
            graph.settings.settings
                .map { it.remindersEnabled to it.reminderHour }
                .distinctUntilChanged()
                .collect { (enabled, hour) -> runCatching { ReviewReminders.plan(this@LectioApplication, enabled, hour) } }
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
