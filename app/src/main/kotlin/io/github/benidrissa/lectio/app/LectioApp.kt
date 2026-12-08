package io.github.benidrissa.lectio.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.benidrissa.lectio.app.feed.FeedModule
import io.github.benidrissa.lectio.app.navigation.LectioBottomBar
import io.github.benidrissa.lectio.app.navigation.LectioNavHost
import io.github.benidrissa.lectio.app.navigation.RealScreens
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.navigation.Screens
import io.github.benidrissa.lectio.app.navigation.StartRoute
import io.github.benidrissa.lectio.app.navigation.bringTabToFront
import io.github.benidrissa.lectio.app.navigation.navigateToTab
import io.github.benidrissa.lectio.app.navigation.rememberDueCount
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.app.notifications.NotificationPermissionHost
import io.github.benidrissa.lectio.app.notifications.ReviewReminderPrompt
import io.github.benidrissa.lectio.app.reminders.NudgeOfferBridge
import io.github.benidrissa.lectio.app.reminders.ReminderPromise
import io.github.benidrissa.lectio.app.reminders.reminderPromise
import io.github.benidrissa.lectio.feature.feed.LocalFeed
import io.github.benidrissa.lectio.feature.feed.LocalFeedSupply
import io.github.benidrissa.lectio.feature.feed.LocalPace
import io.github.benidrissa.lectio.feature.feed.LocalQuests
import io.github.benidrissa.lectio.feature.feed.NoFeed
import io.github.benidrissa.lectio.feature.library.ImportRequest
import io.github.benidrissa.lectio.feature.settings.LocalFeedSettings
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph

/**
 * The frame around the screens of the feature modules: the theme (following the setting live), the system bars, the bottom
 * navigation on the five tabs, the navigation itself, and the questions about notifications.
 *
 * @param pendingImport a document handed over by another app: the library is brought to the front and takes it.
 * @param pendingTab the route of a tab to bring to the front (touch on the reminder).
 * @param initialTheme the theme of the last run, used until the settings are read.
 * @param feed Flux; null (tests, or no Flux at all) means the app opens on the library and the Flux tab says it is unavailable.
 * @param feedSettings Flux as the settings are given it (its preferences, and the reminders planned again after each change); null
 *   leaves the Flux section of the settings out.
 * @param reminders the two questions of the Flux screen about reminders and what their answers do; null (tests, no Flux) asks nothing.
 */
@Composable
internal fun LectioApp(
    graph: LectioGraph,
    gate: NotificationGate,
    modifier: Modifier = Modifier,
    screens: Screens = RealScreens,
    pendingImport: ImportRequest? = null,
    onImportConsumed: () -> Unit = {},
    pendingTab: String? = null,
    onTabConsumed: () -> Unit = {},
    initialTheme: ThemeMode = ThemeMode.SYSTEM,
    onThemeChanged: (ThemeMode) -> Unit = {},
    navController: NavHostController = rememberNavController(),
    feed: FeedModule? = null,
    feedSettings: FeedService? = null,
    reminders: NudgeOfferBridge? = null,
) {
    // Chosen once per start (saved with the activity's state, so that a rotation does not choose again, nor mark a new start on Flux while
    // the reader is elsewhere): a change of the preferences while the app runs does not move the reader to another tab.
    // The start is marked as "on Flux" only when Flux is what the reader will see: a start that a reminder or a document handed over
    // by another app sends to another tab at once would leave the mark behind, and the next start would wrongly open on the library.
    val startRoute =
        rememberSaveable {
            StartRoute.choose(feed?.startPrefs()).also {
                if (it == Routes.FEED && pendingTab == null && pendingImport == null) feed?.onStartingOnFlux()
            }
        }
    CompositionLocalProvider(
        LocalGraph provides graph,
        LocalQuests provides feed?.quests,
        LocalPace provides feed?.pace,
        LocalFeed provides (feed?.service ?: NoFeed),
        LocalFeedSupply provides feed?.supply,
        LocalFeedSettings provides feedSettings,
    ) {
        val settingsFlow = remember(graph) { graph.settings.settings }
        val settings by settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings(theme = initialTheme))
        LaunchedEffect(settings.theme) { onThemeChanged(settings.theme) }

        LectioTheme(settings.theme) {
            SystemBarsEffect(settings.theme)

            val backStack by navController.currentBackStackEntryAsState()
            val route = backStack?.destination?.route
            // Until the first destination is known, the start destination (a tab) is what is about to show.
            val onTab = route == null || route in Routes.TABS
            val dueCards by rememberDueCount(graph.reviews)
            // A new instance for each state: the screen reads the offer and the question at each recomposition.
            val fluxReminders =
                reminders?.let { bridge ->
                    val offerState = bridge.state.collectAsStateWithLifecycle().value
                    remember(bridge, offerState) { bridge.remindersFor(offerState) }
                }
            // What the reminders will send, from the mode the reader chose (read again before each question).
            var promise by remember { mutableStateOf(ReminderPromise.REVIEWS) }

            // An import or a touch on the reminder arrives while something else may be open: leave it (the session's data is already
            // saved) and show the tab.
            LaunchedEffect(pendingImport, route != null) {
                if (pendingImport != null && route != null) navController.bringTabToFront(Routes.LIBRARY)
            }
            LaunchedEffect(pendingTab, route != null) {
                if (pendingTab != null && route != null) {
                    if (pendingTab in Routes.TABS) navController.bringTabToFront(pendingTab)
                    onTabConsumed()
                }
            }

            Scaffold(
                modifier = modifier,
                containerColor = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.onBackground,
                // The screens are Scaffolds too, and handle the top and the sides themselves: only the bottom bar is taken care of here.
                contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
                bottomBar = {
                    AnimatedVisibility(visible = onTab, enter = expandVertically(), exit = shrinkVertically()) {
                        LectioBottomBar(currentRoute = route, dueCards = dueCards, onSelect = { navController.navigateToTab(it) })
                    }
                },
            ) { padding ->
                LectioNavHost(
                    navController = navController,
                    screens = screens,
                    pendingImport = pendingImport,
                    onImportConsumed = onImportConsumed,
                    startDestination = startRoute,
                    feedAvailable = feed?.service != null,
                    onFluxFirstFrame = { feed?.onFirstFrame() },
                    fluxReminders = fluxReminders,
                    modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                )
            }

            NotificationPermissionHost(gate, promise = { promise })
            ReviewReminderPrompt(gate, graph.reviews, settings.remindersEnabled, promise = { reminderPromise(feed?.service).also { promise = it } })
        }
    }
}
