package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Test tags of [ZoomBadge]. */
object ZoomBadgeTags {
    const val BADGE = "zoom_badge"
    const val ANNOUNCEMENT = "zoom_announcement"
}

/** How long the percentage stays on screen after the last finger lifts. */
private const val BADGE_LINGER_MILLIS = 1_000L

/**
 * The percentage shown while the fingers are on the text, and for a second after, with "(maximum)" or "(minimum)" at the limits.
 * Put it over the text, aligned by the caller (`Modifier.align(Alignment.TopCenter)`).
 *
 * It shows the size the text will settle on (a multiple of 5 %, 100 % within 4 %), not the raw fingers' ratio, so that what is
 * read is what is obtained. For a screen reader the badge is hidden (its text would be spoken at every frame); a separate, empty
 * node with a polite live region says "Texte à 150 %" once, when the size is committed and no finger is down, never when the
 * reader opens.
 *
 * It reads [ReflowZoomState.target] itself, so only the badge is recomposed while the fingers move.
 */
@Composable
fun ZoomBadge(zoom: ReflowZoomState, modifier: Modifier = Modifier) {
    var shown by remember(zoom) { mutableStateOf(false) }
    var announced by remember(zoom) { mutableStateOf<Int?>(null) }

    LaunchedEffect(zoom) {
        snapshotFlow { zoom.active }.collectLatest { active ->
            if (active) {
                shown = true
            } else {
                delay(BADGE_LINGER_MILLIS)
                shown = false
            }
        }
    }
    LaunchedEffect(zoom) {
        var last = zoom.committed
        // Only the settled size, with no finger down: a drift commit in the middle of a pinch is not announced.
        snapshotFlow { if (zoom.active) null else zoom.committed }.collect { value ->
            if (value != null && value != last) {
                last = value
                announced = TextZoom.percent(value)
            }
        }
    }

    Box(modifier) {
        if (shown) {
            val percent = TextZoom.percent(TextZoom.settle(zoom.target))
            val text =
                when {
                    TextZoom.settle(zoom.target) >= TextZoom.MAX -> stringResource(R.string.ui_zoom_badge_max, percent)
                    TextZoom.settle(zoom.target) <= TextZoom.MIN -> stringResource(R.string.ui_zoom_badge_min, percent)
                    else -> stringResource(R.string.ui_zoom_percent, percent)
                }
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 4.dp,
                modifier = Modifier.testTag(ZoomBadgeTags.BADGE).semantics { hideFromAccessibility() },
            ) {
                Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
            }
        }
        val spoken = announced
        if (spoken != null) {
            val description = stringResource(R.string.ui_zoom_announce, spoken)
            Box(
                Modifier
                    .size(1.dp)
                    .testTag(ZoomBadgeTags.ANNOUNCEMENT)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = description
                    },
            )
        }
    }
}
