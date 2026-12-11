package io.github.benidrissa.lectio.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** The pages of the settings. The app opens any of them directly: the reader opens [VOICES], the evidence badges open [SOURCES]. */
enum class SettingsPage { MAIN, VOICES, AI, TRANSLATION, PRIVACY, DISPLAY, REMINDERS, PRONUNCIATION, SYNC, BACKUP, SOURCES, ABOUT }

/** The back stack survives a rotation and the death of the process: it is saved as the names of the pages. */
private val StackSaver =
    listSaver<List<SettingsPage>, String>(
        save = { stack -> stack.map { it.name } },
        restore = { names ->
            names.mapNotNull { name -> SettingsPage.entries.firstOrNull { it.name == name } }.ifEmpty { null }
        },
    )

/**
 * The settings. [start] is the page shown first. [onExit] is called when the person goes back from the first page; when the
 * settings are a main tab, pass [showBackOnStart] = false and the first page has no back arrow.
 *
 * The system back button goes back one page inside the host, then calls [onExit]. With [showBackOnStart] = false the host leaves the
 * system button alone on its first page, so that the app keeps handling it as it does for any tab.
 */
@Composable
fun SettingsHost(
    start: SettingsPage = SettingsPage.MAIN,
    onExit: () -> Unit = {},
    showBackOnStart: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var stack by rememberSaveable(start, stateSaver = StackSaver) { mutableStateOf(listOf(start)) }
    val atRoot = stack.size <= 1
    val canGoBack = !atRoot || showBackOnStart
    val goBack: () -> Unit = {
        if (atRoot) onExit() else stack = stack.dropLast(1)
    }
    BackHandler(enabled = canGoBack, onBack = goBack)

    val onBack: (() -> Unit)? = if (canGoBack) goBack else null
    val open: (SettingsPage) -> Unit = { page -> if (stack.last() != page) stack = stack + page }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (stack.last()) {
            SettingsPage.MAIN -> MainPage(onOpen = open, onBack = onBack)
            SettingsPage.VOICES -> VoicesPage(onBack = onBack)
            SettingsPage.AI -> AiPage(onBack = onBack)
            SettingsPage.TRANSLATION -> TranslationPage(onBack = onBack, onOpen = open)
            SettingsPage.PRIVACY -> PrivacyPage(onBack = onBack)
            SettingsPage.DISPLAY -> DisplayPage(onBack = onBack)
            SettingsPage.REMINDERS -> RemindersPage(onBack = onBack)
            SettingsPage.PRONUNCIATION -> PronunciationPage(onBack = onBack)
            SettingsPage.SYNC -> SyncPage(onBack = onBack)
            SettingsPage.BACKUP -> BackupPage(onBack = onBack)
            SettingsPage.SOURCES -> SourcesPage(onBack = onBack)
            SettingsPage.ABOUT -> AboutPage(onBack = onBack)
        }
    }
}
