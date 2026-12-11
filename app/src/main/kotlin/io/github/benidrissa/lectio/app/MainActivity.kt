package io.github.benidrissa.lectio.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.benidrissa.lectio.app.incoming.IncomingIntents
import io.github.benidrissa.lectio.feature.library.ImportRequest

/**
 * The only activity. It draws [LectioApp], and turns what other apps hand over (a file to open, a link or some text to share, a
 * touch on the reminder) into state that the app frame hands to the library or to the tab bar.
 */
class MainActivity : ComponentActivity() {
    private var pendingImport by mutableStateOf<ImportRequest?>(null)
    private var pendingTab by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val app = application as LectioApplication
        val cachedTheme = ThemeCache.read(this)
        // Before the first frame: bars drawn for the theme of the last run, so that the dark theme never starts with white icons on white.
        applySystemBars(cachedTheme.isDark(isSystemDark()))
        super.onCreate(savedInstanceState)
        app.startReminderPlanning()
        // A recreated activity (rotation, restored after the process was killed) must not take the same intent a second time.
        if (savedInstanceState == null) handle(intent)

        setContent {
            LectioApp(
                graph = app.graph,
                feed = app.feed,
                feedSettings = app.feedSettings,
                reminders = app.nudgeBridge,
                gate = app.notificationGate,
                pendingImport = pendingImport,
                onImportConsumed = { pendingImport = null },
                pendingTab = pendingTab,
                onTabConsumed = { pendingTab = null },
                initialTheme = cachedTheme,
                onThemeChanged = { ThemeCache.write(this, it) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        if (intent == null) return
        // Brought back from the list of recent apps: the intent is the old one, already taken.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        // The browser coming back from Google's page: the app is in front again, which was all it was for. Any page of the
        // browser can send this address, so nothing it carries is read.
        if (IncomingIntents.isReturnFromSignIn(intent, packageName)) return
        IncomingIntents.tab(intent)?.let { pendingTab = it }
        IncomingIntents.importRequest(intent)?.let { pendingImport = it }
    }
}
