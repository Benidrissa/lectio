package io.github.benidrissa.lectio.feature.practice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.ui.EvidenceBadge
import io.github.benidrissa.lectio.ui.label

/** The kind of a question, said discreetly: a concept, a fact, a comparison, a text to complete. */
@Composable
internal fun QuestionKind.shortLabel(): String =
    stringResource(
        when (this) {
            QuestionKind.CONCEPTUAL -> R.string.practice_kind_conceptual
            QuestionKind.FACTUAL -> R.string.practice_kind_factual
            QuestionKind.COMPARISON -> R.string.practice_kind_comparison
            QuestionKind.CLOZE -> R.string.practice_kind_cloze
        },
    )

/** A sentence that says what the engine that writes questions is and where the text goes. */
@Composable
internal fun AiEngineKind.note(): String =
    stringResource(
        when (this) {
            AiEngineKind.RULES -> R.string.practice_engine_rules_note
            AiEngineKind.LOCAL_MODEL -> R.string.practice_engine_local_note
            AiEngineKind.CLOUD -> R.string.practice_engine_cloud_note
        },
    )

/** « Qui les écrit : … » followed by what that means for the document. */
@Composable
internal fun EngineBlock(engine: AiEngineKind, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(R.string.practice_engine_by, engine.label()),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(engine.note(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A heading of the screen, announced as such by TalkBack. */
@Composable
internal fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.semantics { heading() },
    )
}

/** Which part of the document the session works on, when it works on one. */
@Composable
internal fun PartLine(hasPart: Boolean, title: String?, modifier: Modifier = Modifier) {
    if (!hasPart) return
    Text(
        text =
            if (title.isNullOrBlank()) {
                stringResource(R.string.practice_part_untitled)
            } else {
                stringResource(R.string.practice_part_line, title)
            },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/**
 * The evidence badge of a technique as a real touch target of 48 dp: a touch opens the sources. The badge on its own is only 28 dp
 * high, so the target is made here, around it.
 */
@Composable
internal fun EvidenceBadgeButton(
    evidence: Evidence?,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
    showScope: Boolean = false,
) {
    if (evidence == null) return
    Box(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClickLabel = stringResource(R.string.practice_sources_open), role = Role.Button, onClick = onOpenSources),
        contentAlignment = Alignment.Center,
    ) {
        EvidenceBadge(level = evidence.level, scope = if (showScope) evidence.scope.ifBlank { null } else null)
    }
}

/** The bar at the foot of a screen: always on screen, above the system navigation bar. */
@Composable
internal fun PracticeBottomBar(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 3.dp,
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = content,
            )
        }
    }
}

/** True while the on-screen keyboard is up: the bottom bars then give their room back to the text being written. */
@Composable
internal fun isKeyboardVisible(): Boolean = WindowInsets.ime.getBottom(LocalDensity.current) > 0
