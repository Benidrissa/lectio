package io.github.benidrissa.lectio.feature.progress

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.ui.LocalGraph
import java.time.ZoneId

/**
 * The "Progrès" tab: what the person has retained, the documents finished, the time spent mastering them and how regularly they
 * come back. No reading speed, no streak to protect, no badge, no ranking.
 */
@Composable
fun ProgressScreen(
    onOpenReviews: () -> Unit,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProgressRoute(onOpenReviews, onOpenSources, modifier)
}

/** [clock] and [zone] are there so that tests can fix the day. */
@Composable
internal fun ProgressRoute(
    onOpenReviews: () -> Unit,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
    clock: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val graph = LocalGraph.current
    val viewModel: ProgressViewModel = viewModel(factory = viewModelFactory { initializer { ProgressViewModel(graph.progress) } })
    val state by viewModel.state.collectAsStateWithLifecycle()
    // "Today" is read again whenever the screen comes back, so the calendar is right after midnight too.
    val currentClock by rememberUpdatedState(clock)
    val currentZone by rememberUpdatedState(zone)
    var today by remember { mutableLongStateOf(epochDayOf(clock(), zone)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) today = epochDayOf(currentClock(), currentZone)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    ProgressContent(
        state = state,
        today = today,
        onOpenReviews = onOpenReviews,
        onOpenSources = onOpenSources,
        modifier = modifier,
    )
}
