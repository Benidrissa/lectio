package io.github.benidrissa.lectio.feature.feed

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Scoreboard

/** The size of a run: a backlog is only worth a line when it is bigger than one run. */
private const val RUN_SIZE = 5

/** The strip above the feed: flame and streak, the ring of the day, the level, and the menu. Sober mode keeps only the menu and the backlog. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FluxHeader(state: FluxState, onHow: () -> Unit, onSettings: () -> Unit, onDisable: () -> Unit, onFed: () -> Unit, modifier: Modifier = Modifier) {
    val board = state.board
    val showGame = board != null && !state.prefs.sober
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // At a large font the flame and the ring go on two lines instead of squeezing each other.
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (board != null && showGame) {
                    StreakFlame(board.streakDays)
                    PointsRing(board.todayPoints, board.goalPoints)
                }
            }
            FluxMenu(onHow, onSettings, onFed, onDisable)
        }
        if (board != null && showGame) {
            // The level and the welcome days wrap below a width: a large font never cuts them.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                LevelChip(board)
                if (board.welcomeDays) {
                    Text(stringResource(R.string.flux_welcome_days), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (board != null && board.dueCount > RUN_SIZE && !state.reprise) {
            Text(stringResource(R.string.flux_backlog, board.dueCount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StreakFlame(days: Int) {
    val description = pluralStringResource(R.plurals.flux_streak_description, days, days)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.testTag(FlameTag).semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        Icon(Icons.Filled.LocalFireDepartment, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.flux_streak, days), style = MaterialTheme.typography.titleMedium)
    }
}

/** The arc fills with the points of the day against the goal, and moves when a point is won. */
@Composable
private fun PointsRing(points: Int, goal: Int) {
    val target = if (goal > 0) (points.toFloat() / goal).coerceIn(0f, 1f) else 0f
    val progress by animateFloatAsState(target, label = "flux-ring")
    val track = MaterialTheme.colorScheme.surfaceVariant
    val arc = MaterialTheme.colorScheme.tertiary
    val description = pluralStringResource(R.plurals.flux_ring_description, points, points, goal)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.testTag(RingTag).semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        Canvas(Modifier.size(32.dp)) {
            val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            val inset = stroke.width / 2
            val box = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(color = track, startAngle = 0f, sweepAngle = 360f, useCenter = false, topLeft = Offset(inset, inset), size = box, style = stroke)
            drawArc(color = arc, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false, topLeft = Offset(inset, inset), size = box, style = stroke)
        }
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.flux_ring_text, points, goal), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun LevelChip(board: Scoreboard) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.testTag(LevelChipTag),
    ) {
        Text(
            stringResource(R.string.flux_level_chip, board.level, board.levelName),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun FluxMenu(onHow: () -> Unit, onSettings: () -> Unit, onFed: () -> Unit, onDisable: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var feeding by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp).testTag(MenuTag)) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.flux_menu_description))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.flux_menu_how)) },
                onClick = {
                    open = false
                    onHow()
                },
                modifier = Modifier.testTag(MenuHowTag),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.flux_menu_settings)) },
                onClick = {
                    open = false
                    onSettings()
                },
                modifier = Modifier.testTag(MenuSettingsTag),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.flux_menu_feed)) },
                onClick = {
                    open = false
                    feeding = true
                },
                modifier = Modifier.testTag(MenuFeedTag),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.flux_menu_disable)) },
                onClick = {
                    open = false
                    onDisable()
                },
                modifier = Modifier.testTag(MenuDisableTag),
            )
        }
    }
    if (feeding) {
        AlertDialog(
            onDismissRequest = { feeding = false },
            title = { Text(stringResource(R.string.flux_menu_feed)) },
            text = {
                FeedTheFlux(
                    onFed = {
                        feeding = false
                        onFed()
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { feeding = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.flux_close)) }
            },
        )
    }
}
