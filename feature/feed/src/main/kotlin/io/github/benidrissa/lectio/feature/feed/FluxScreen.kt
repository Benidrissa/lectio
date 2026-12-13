package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.ui.LocalGraph

/**
 * The Flux tab: a feed of memory challenges drawn from the reader's own cards. Everything it shows comes from [LocalFeed]; when
 * that fails, the screen says so and the way to the library stays open.
 *
 * [onOpenSettings] is called by « Réglages de Flux » in the menu: it opens the reminders page of the settings, where the section of
 * Flux is. [reminders] comes from the app; null means no reminder is ever offered. [onOpenTutor] opens the tutor on an idea that
 * resists; null (the app has no tutor) means no talk is ever proposed. With a tutor, a talk is proposed only while a model can
 * answer: the cloud model, or the one installed on the phone.
 */
@Composable
fun FluxScreen(
    onOpenLibrary: () -> Unit,
    onOpenDocument: (documentId: String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onFirstFrame: () -> Unit = {},
    reminders: FluxReminders? = null,
    onOpenTutor: ((FluxTutorInvite) -> Unit)? = null,
) {
    val feed = LocalFeed.current
    val supply = LocalFeedSupply.current
    val quests = LocalQuests.current
    val pace = LocalPace.current
    val graph = LocalGraph.current
    val viewModel: FluxViewModel =
        viewModel(
            factory =
                viewModelFactory {
                    // The speech stack is built only when the microphone is first used: Flux is the first screen of the app.
                    initializer {
                        FluxViewModel(
                            feed = feed,
                            supply = supply,
                            documents = graph.documents,
                            dictation = { graph.dictation },
                            quests = quests,
                            pace = pace,
                            // The tutor answers with the cloud model or with the model on the phone: a talk is proposed when either can.
                            tutorReady = {
                                // As the tutor itself decides: the cloud is out when the person chose the phone alone.
                                val phoneOnly = graph.ai.status.value.preference == AiPreference.LOCAL_ONLY
                                (!phoneOnly && graph.ai.ready(LlmRoute.CLOUD) != null) || graph.ai.ready(LlmRoute.LOCAL) != null
                            },
                        )
                    }
                },
        )
    FluxRoute(viewModel, onOpenLibrary, onOpenDocument, onOpenSettings, modifier, onFirstFrame, reminders, onOpenTutor)
}

/** Shown in place of Flux when the layer could not start: one line and the way to the library. */
@Composable
fun FluxUnavailable(onOpenLibrary: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        UnavailableBody(onOpenLibrary = onOpenLibrary, onRetry = null, modifier = Modifier.statusBarsPadding())
    }
}

/**
 * The Android glue of the screen: starts the view model, reads the preferences again on return, stops the dictation when the
 * screen stops, and calls [onFirstFrame] once, one frame after the first load has settled on something that works (a card, an
 * end state, the disabled state). A load that ends "unavailable" is not a good start: nothing is reported until a retry works.
 */
@Composable
internal fun FluxRoute(
    viewModel: FluxViewModel,
    onOpenLibrary: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onFirstFrame: () -> Unit = {},
    reminders: FluxReminders? = null,
    onOpenTutor: ((FluxTutorInvite) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.start() }
    // The start marker of the app is cleared only once the first load has settled on something that works. While Flux is
    // unavailable the marker stays, so that the next start of the app opens on the library and not on this line again.
    val settled = state.screen != FluxScreenKind.LOADING && state.screen != FluxScreenKind.UNAVAILABLE
    var reported by remember { mutableStateOf(false) }
    val report by rememberUpdatedState(onFirstFrame)
    LaunchedEffect(settled) {
        if (settled && !reported) {
            withFrameNanos { }
            reported = true
            report()
        }
    }
    // Leaving while the first load is still running (another tab, the activity closed) is not a crash: the marker is cleared.
    // Leaving while "unavailable" keeps it. Read the latest state when the entry leaves.
    val leavingIsFine by rememberUpdatedState(state.screen != FluxScreenKind.UNAVAILABLE)
    DisposableEffect(Unit) {
        onDispose {
            if (leavingIsFine && !reported) {
                reported = true
                report()
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> viewModel.refresh()
                    // The microphone is not kept in the background; what was heard so far stays in the field.
                    Lifecycle.Event.ON_STOP -> viewModel.stopDictation()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopDictation()
        }
    }
    CompositionLocalProvider(LocalFluxReminders provides reminders, LocalFluxTutor provides onOpenTutor) {
        FluxContent(state, viewModel, onOpenLibrary, onOpenDocument, onOpenSettings, modifier)
    }
}

@Composable
internal fun FluxContent(
    state: FluxState,
    vm: FluxViewModel,
    onOpenLibrary: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showHow by rememberSaveable { mutableStateOf(false) }

    // One light tick when a verdict arrives, if the person kept haptics on.
    val haptic = LocalHapticFeedback.current
    val answeredIndex = if (state.current?.phase == CardPhase.ANSWERED) state.index else -1
    val ticks = state.prefs.haptics
    LaunchedEffect(answeredIndex) {
        if (answeredIndex >= 0 && ticks) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Surface(modifier = modifier.fillMaxSize().testTag(FluxScreenTag), color = MaterialTheme.colorScheme.background) {
        if (showHow) {
            HowItWorks(state, onBack = { showHow = false }, modifier = Modifier.statusBarsPadding())
        } else {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    val withHeader = state.screen == FluxScreenKind.CARDS || state.screen == FluxScreenKind.RECAP || state.screen == FluxScreenKind.END
                    if (withHeader) {
                        FluxHeader(state, onHow = { showHow = true }, onSettings = onOpenSettings, onDisable = { vm.disable { onOpenLibrary() } })
                    }
                    state.notice?.let { NoticeBar(stringResource(it.message), vm::dismissNotice) }
                    when (state.screen) {
                        FluxScreenKind.LOADING -> LoadingBody()
                        FluxScreenKind.UNAVAILABLE -> UnavailableBody(onOpenLibrary, onRetry = vm::retry)
                        FluxScreenKind.DISABLED -> DisabledBody(busy = state.busy, onEnable = vm::enable)
                        FluxScreenKind.CARDS, FluxScreenKind.RECAP -> FluxFeed(state, vm, Modifier.weight(1f).fillMaxWidth().imePadding())
                        FluxScreenKind.END -> EmptyState(state, vm, onOpenLibrary, onOpenDocument, Modifier.weight(1f))
                    }
                }
                // The goal moment waits until the person moves on, so that the verdict of the answer that crossed it stays readable.
                if (state.showGoalReached && state.current?.phase != CardPhase.ANSWERED) {
                    if (state.prefs.sober) {
                        LaunchedEffect(Unit) { vm.dismissGoalReached() }
                    } else {
                        GoalReached(state, onContinue = vm::dismissGoalReached)
                    }
                }
            }
        }
    }
}

/** A quiet line for an action that did not go through. */
@Composable
private fun NoticeBar(message: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth().testTag(NoticeTag).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.flux_close)) }
        }
    }
}
