package io.github.benidrissa.lectio.feature.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.formatThousands

internal const val MINI_BAR_TAG = "player_minibar"
internal const val MINI_PLAY_TAG = "player_minibar_play"

/**
 * A slim bar for the bottom of the reader, visible while the voice is active. Shows nothing when the player is idle.
 *
 * It follows `LocalGraph.current.audio`: play or pause, back ten seconds, repeat the sentence, the current speed and an arrow
 * that open the full player ([onOpenPlayer]), and a thin line for the place reached. A short status says when the voice is
 * being prepared, and an error is told plainly.
 */
@Composable
fun AudioMiniBar(onOpenPlayer: () -> Unit, modifier: Modifier = Modifier) {
    val audio = LocalGraph.current.audio
    val state by audio.state.collectAsStateWithLifecycle()
    MiniBarContent(state, audio, onOpenPlayer, modifier)
}

@Composable
internal fun MiniBarContent(
    state: AudioState,
    controller: AudioController,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.showsMiniBar()) return
    val error = state.shownError()
    val failed = state.hasFailed()
    val colors = MaterialTheme.colorScheme
    val status =
        when {
            error != null -> null
            state.status == AudioStatus.PREPARING -> stringResource(R.string.player_status_preparing)
            state.status == AudioStatus.BUFFERING -> stringResource(R.string.player_status_buffering)
            else -> null
        }
    Surface(
        modifier = modifier.fillMaxWidth().testTag(MINI_BAR_TAG),
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
        shadowElevation = 6.dp,
    ) {
        Column {
            PositionLine(state)
            if (error != null) ErrorLine(error.message())
            if (status != null) StatusLine(status)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!failed || state.canRetry()) {
                    PlayPauseButton(state, controller)
                }
                if (!failed) {
                    IconButton(onClick = { controller.rewind(10) }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Replay10, contentDescription = stringResource(R.string.player_back10))
                    }
                    IconButton(onClick = controller::repeatSentence, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.RepeatOne, contentDescription = stringResource(R.string.player_repeat))
                    }
                }
                // The title fills the room left over and, like the speed and the arrow, opens the full player.
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClick = onOpenPlayer)
                            .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (state.title.isNotBlank()) {
                        Text(
                            text = state.title,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!failed) {
                    val speed = formatSpeed(state.speed)
                    val description = stringResource(R.string.player_speed_button, spokenSpeed(state.speed))
                    TextButton(
                        onClick = onOpenPlayer,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = description },
                    ) {
                        Text(speed, style = MaterialTheme.typography.labelLarge)
                    }
                }
                IconButton(onClick = onOpenPlayer, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.player_open))
                }
            }
        }
    }
}

/** The thin line that shows how far the voice has gone: item `index` of `total`. */
@Composable
private fun PositionLine(state: AudioState) {
    val description =
        if (state.total > 0) {
            stringResource(R.string.player_progress_state, formatThousands(state.shownPosition()), formatThousands(state.total))
        } else {
            stringResource(R.string.player_minibar_description)
        }
    LinearProgressIndicator(
        progress = { state.positionFraction() },
        modifier = Modifier.fillMaxWidth().height(3.dp).semantics { stateDescription = description },
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.15f),
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

@Composable
private fun PlayPauseButton(state: AudioState, controller: AudioController) {
    val pausing = state.wantsToPlay()
    val description =
        stringResource(
            when {
                state.hasFailed() -> R.string.player_retry
                pausing -> R.string.player_pause
                else -> R.string.player_play
            },
        )
    FilledIconButton(
        onClick = { if (pausing) controller.pause() else controller.play() },
        modifier = Modifier.size(56.dp).testTag(MINI_PLAY_TAG),
        colors =
            IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
    ) {
        Icon(
            imageVector = if (pausing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = description,
            modifier = Modifier.size(32.dp),
        )
    }
}

/** What the voice is doing before it speaks: preparing, or waiting for the next sentence. Read out when it appears. */
@Composable
private fun StatusLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun ErrorLine(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            Icon(Icons.Filled.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
}
