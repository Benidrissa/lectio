package io.github.benidrissa.lectio.feature.feed

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.feed.Quest
import io.github.benidrissa.lectio.feed.QuestBoard
import io.github.benidrissa.lectio.feed.QuestKind

// Test tags of the quests.
internal const val QuestsBlockTag = "flux-quests"
internal const val QuestsCountTag = "flux-quests-count"
internal const val QuestsToggleTag = "flux-quests-toggle"
internal const val QuestsAllDoneTag = "flux-quests-all-done"
internal const val QuestsChipTag = "flux-quests-chip"
internal const val QuestDoneTag = "flux-quest-done"

/** The picture and the words of a quest: its name, what to do, and why it works. */
internal class QuestLook(val icon: ImageVector, @StringRes val name: Int, @PluralsRes val goal: Int, @StringRes val why: Int)

internal fun questLook(kind: QuestKind): QuestLook =
    when (kind) {
        QuestKind.EFFORT -> QuestLook(Icons.Outlined.FitnessCenter, R.string.flux_quest_effort_name, R.plurals.flux_quest_effort_goal, R.string.flux_quest_effort_why)
        QuestKind.RIGHT -> QuestLook(Icons.Outlined.Psychology, R.string.flux_quest_right_name, R.plurals.flux_quest_right_goal, R.string.flux_quest_right_why)
        QuestKind.LUCID -> QuestLook(Icons.Outlined.Visibility, R.string.flux_quest_lucid_name, R.plurals.flux_quest_lucid_goal, R.string.flux_quest_lucid_why)
        QuestKind.REVENGE -> QuestLook(Icons.Outlined.Replay, R.string.flux_quest_revenge_name, R.plurals.flux_quest_revenge_goal, R.string.flux_quest_revenge_why)
        QuestKind.LONG_MEMORY ->
            QuestLook(Icons.Outlined.HourglassBottom, R.string.flux_quest_long_memory_name, R.plurals.flux_quest_long_memory_goal, R.string.flux_quest_long_memory_why)
        QuestKind.TWO_BOOKS -> QuestLook(Icons.Outlined.Shuffle, R.string.flux_quest_two_books_name, R.plurals.flux_quest_two_books_goal, R.string.flux_quest_two_books_why)
        QuestKind.ALOUD -> QuestLook(Icons.Outlined.RecordVoiceOver, R.string.flux_quest_aloud_name, R.plurals.flux_quest_aloud_goal, R.string.flux_quest_aloud_why)
    }

/** The test tag of the row of a quest. */
internal fun questTag(kind: QuestKind): String = "flux-quest-" + kind.name

/**
 * « Quêtes du jour »: the three goals of the day with how far each one is. A touch on the title opens the line that says, for
 * each quest, why it is worth doing; [startOpen] shows those lines from the start (the end state has the room, the recap keeps
 * « Encore cinq » in sight). Draws nothing on a day without quests. A quest is told done by a shape and a word, never by the
 * colour alone.
 */
@Composable
internal fun QuestsBlock(board: QuestBoard, modifier: Modifier = Modifier, startOpen: Boolean = false) {
    if (board.quests.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(startOpen) }
    val toggle = stringResource(if (open) R.string.flux_quests_hide_why else R.string.flux_quests_show_why)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth().testTag(QuestsBlockTag),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(onClickLabel = toggle, role = Role.Button) { open = !open }
                        .testTag(QuestsToggleTag),
            ) {
                Text(
                    stringResource(R.string.flux_quests_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Text(
                    stringResource(R.string.flux_quests_count, board.completed, board.quests.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(QuestsCountTag),
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    // The row says what a touch does (its click label): the arrow adds nothing to read.
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
            for (quest in board.quests) QuestRow(quest, withWhy = open)
            if (board.allComplete) {
                Text(stringResource(R.string.flux_quests_all_done), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag(QuestsAllDoneTag))
            }
        }
    }
}

@Composable
private fun QuestRow(quest: Quest, withWhy: Boolean) {
    val look = questLook(quest.kind)
    val done = quest.complete
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth().testTag(questTag(quest.kind)).semantics(mergeDescendants = true) {}) {
        Icon(
            imageVector = if (done) Icons.Filled.CheckCircle else look.icon,
            contentDescription = null,
            tint = if (done) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(look.name), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    if (done) stringResource(R.string.flux_quest_complete) else stringResource(R.string.flux_quest_progress, quest.done, quest.target),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (done) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(pluralStringResource(look.goal, quest.target, quest.target), style = MaterialTheme.typography.bodyMedium)
            QuestBar(quest)
            if (withWhy) Text(stringResource(look.why), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The bar of a quest: it fills as the quest moves, and empties when a row of bets is broken. */
@Composable
private fun QuestBar(quest: Quest) {
    val target = if (quest.target > 0) (quest.done.toFloat() / quest.target).coerceIn(0f, 1f) else 0f
    val fraction by animateFloatAsState(target, label = "flux-quest-bar")
    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(MaterialTheme.colorScheme.tertiary))
    }
}

/** « Quêtes 1/3 » in the header: a flag, and a tick once they are all done. */
@Composable
internal fun QuestsChip(board: QuestBoard, modifier: Modifier = Modifier) {
    if (board.quests.isEmpty()) return
    val description = stringResource(R.string.flux_quests_chip_description, board.completed, board.quests.size)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.testTag(QuestsChipTag).semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        Icon(
            imageVector = if (board.allComplete) Icons.Filled.CheckCircle else Icons.Outlined.Flag,
            contentDescription = null,
            tint = if (board.allComplete) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.flux_quests_chip, board.completed, board.quests.size), style = MaterialTheme.typography.labelLarge)
    }
}

/** Under an answer: « Quête accomplie : Lucide » for each quest this answer completed, and one more line when it was the last. */
@Composable
internal fun QuestsDone(kinds: List<QuestKind>, allComplete: Boolean, modifier: Modifier = Modifier) {
    if (kinds.isEmpty()) return
    Column(modifier.testTag(QuestDoneTag).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (kind in kinds) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.flux_quest_done_line, stringResource(questLook(kind).name)),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        if (allComplete) Text(stringResource(R.string.flux_quests_all_done), style = MaterialTheme.typography.bodyMedium)
    }
}
