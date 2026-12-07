package io.github.benidrissa.lectio.feature.reviews

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.LocalGraph

/**
 * The "Révisions du jour" tab: the cards due today and a calm way through them. A card shows its question; the person recalls the
 * answer in their head, in writing or out loud, looks at the answer and the quoted passage, then grades themselves with
 * « Oublié », « Su » or « Facile ». Everything graded is saved at once, so the session can be left at any time.
 */
@Composable
fun ReviewsScreen(
    onOpenPassage: (documentId: String, block: Int) -> Unit,
    onOpenSources: () -> Unit,
    onOpenVoices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val graph = LocalGraph.current
    val audioTitle = stringResource(R.string.reviews_audio_title)
    val viewModel: ReviewsViewModel =
        viewModel(
            factory =
                viewModelFactory {
                    initializer {
                        ReviewsViewModel(
                            reviews = graph.reviews,
                            documents = graph.documents,
                            questions = graph.questions,
                            audio = graph.audio,
                            voices = graph.voices,
                            dictation = graph.dictation,
                            audioTitle = audioTitle,
                        )
                    }
                },
        )
    ReviewsRoute(viewModel, graph.coach, onOpenPassage, onOpenSources, onOpenVoices, modifier)
}

/** Connects the view model to the Android side (permission, lifecycle, back key) and draws the screen. */
@Composable
internal fun ReviewsRoute(
    viewModel: ReviewsViewModel,
    coach: Coach,
    onOpenPassage: (documentId: String, block: Int) -> Unit,
    onOpenSources: () -> Unit,
    onOpenVoices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.onMicPermission(it) }

    // The permission and the clock can change while the screen is away (system settings, the voice choice, midnight).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    viewModel.setMicGranted(
                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                    )
                    viewModel.refresh()
                    viewModel.voicesMayHaveChanged()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.micRequest) {
        if (state.micRequest) launcher.launch(Manifest.permission.RECORD_AUDIO)
    }
    // The voice and the microphone stop with the screen.
    DisposableEffect(viewModel) { onDispose { viewModel.onScreenLeft() } }
    BackHandler(enabled = state.session != null || state.summary != null) {
        if (state.session != null) viewModel.finish() else viewModel.closeSummary()
    }

    val evidence = remember(coach) { runCatching { coach.evidence(Technique.SPACED_REVIEW) }.getOrNull() }
    ReviewsContent(state, viewModel, evidence, onOpenPassage, onOpenSources, onOpenVoices, modifier)
}

/** The screen itself, from a state and the actions: easy to draw in tests and screenshots. */
@Composable
internal fun ReviewsContent(
    state: ReviewsUiState,
    actions: ReviewsActions,
    evidence: Evidence?,
    onOpenPassage: (documentId: String, block: Int) -> Unit,
    onOpenSources: () -> Unit,
    onOpenVoices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = state.session
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            LectioTopBar(
                title = stringResource(R.string.reviews_title),
                onBack = null,
                actions = {
                    if (session != null) {
                        val description = stringResource(R.string.reviews_finish_description)
                        TextButton(
                            onClick = actions::finish,
                            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
                        ) {
                            Text(stringResource(R.string.reviews_finish))
                        }
                    }
                },
            )
            when {
                state.summary != null -> SummaryContent(state.summary, actions, Modifier.weight(1f))
                session != null -> SessionContent(state, session, actions, onOpenPassage, onOpenVoices, Modifier.weight(1f))
                else -> OverviewContent(state, evidence, actions, onOpenSources, onOpenVoices, Modifier.weight(1f))
            }
        }
    }
}
