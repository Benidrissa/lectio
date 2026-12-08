package io.github.benidrissa.lectio.feature.feed

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.feed.PaceSignal

// Test tags of the adaptation.
internal const val BreatherTag = "flux-pace-breather"
internal const val PaceNoteTag = "flux-pace-note"

/**
 * Why a run was made shorter, said on its recap: the adaptation is never silent about what it took away. One line per reason
 * the person can check against what just happened.
 */
internal enum class PaceNote(@StringRes val line: Int) {
    /** A short run to start with: the session before ended on answers missed in a row. */
    GENTLE_AFTER_MISSES(R.string.flux_pace_gentle_after_misses),

    /** A short run to start with: the person comes back after days away. */
    GENTLE_AFTER_DAYS(R.string.flux_pace_gentle_after_days),
    CUT_AFTER_MISSES(R.string.flux_pace_cut_misses),
    CUT_AFTER_SKIPS(R.string.flux_pace_cut_skips),
    CUT_USUAL_LENGTH(R.string.flux_pace_cut_length),
    CUT(R.string.flux_pace_cut),
    ;

    companion object {
        /** The line for a run shortened on [signals]; [atStart] when it was shortened before its first answer. */
        fun of(signals: Set<PaceSignal>, atStart: Boolean): PaceNote =
            when {
                atStart && PaceSignal.LAST_SESSION_ENDED_BADLY in signals -> GENTLE_AFTER_MISSES
                atStart -> GENTLE_AFTER_DAYS
                PaceSignal.MISSES_IN_A_ROW in signals -> CUT_AFTER_MISSES
                PaceSignal.SKIPPED in signals || PaceSignal.GAVE_UP in signals -> CUT_AFTER_SKIPS
                PaceSignal.PAST_USUAL_LENGTH in signals -> CUT_USUAL_LENGTH
                else -> CUT
            }
    }
}

/** « Pour reprendre pied »: on a card that was brought forward because it is the one the person is the most likely to find. */
@Composable
internal fun BreatherLabel(modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.testTag(BreatherTag)) {
        Icon(Icons.Outlined.Spa, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.flux_pace_breather), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The line of the recap that says why the run was shorter. */
@Composable
internal fun PaceLine(note: PaceNote, modifier: Modifier = Modifier) {
    Text(stringResource(note.line), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.testTag(PaceNoteTag))
}
