package io.github.benidrissa.lectio.feature.feed

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.feed.Scoring
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedOutcome
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.SurpriseKind
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.ui.LocalLectioColors

/** The shape, the word and the colour of a verdict: never the colour alone. */
private class VerdictLook(val icon: ImageVector, val label: Int, val color: Color)

@Composable
private fun lookOf(verdict: Verdict): VerdictLook =
    when (verdict) {
        Verdict.RIGHT -> VerdictLook(Icons.Filled.CheckCircle, R.string.flux_verdict_right, LocalLectioColors.current.evidenceHigh)
        Verdict.PARTIAL -> VerdictLook(Icons.Filled.Contrast, R.string.flux_verdict_partial, MaterialTheme.colorScheme.tertiary)
        // Wrong, « Je ne sais pas » and anything else that is not a pass: the idea is to be seen again.
        else -> VerdictLook(Icons.Outlined.Replay, R.string.flux_verdict_review, MaterialTheme.colorScheme.error)
    }

/** What the person reads after an answer: verdict, both answers, the source, the points, the level and the two links. */
@Composable
internal fun Feedback(card: FluxCard, state: FluxState, vm: FluxViewModel) {
    val outcome = card.outcome ?: return
    val sober = state.prefs.sober
    val verdict = outcome.judgement.verdict
    val declined = verdict == Verdict.DECLINED
    val gold = outcome.event.gold && !sober
    val goldColor = MaterialTheme.colorScheme.tertiary
    val frame = if (gold) Modifier.border(2.dp, goldColor, RoundedCornerShape(16.dp)).padding(12.dp) else Modifier

    Column(modifier = Modifier.fillMaxWidth().then(frame), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        VerdictRow(verdict, outcome.judgement.evidence, showEvidence = !declined)
        AnswerPair(given = if (declined) null else card.givenText, expected = card.item.expected)
        SourceSentence(outcome)
        if (!sober) PointsBlock(outcome, gold)
        if (!sober && outcome.levelFrom != outcome.levelTo) {
            Text(
                stringResource(
                    R.string.flux_level_change,
                    stringResource(FluxFormat.levelName(outcome.levelFrom)),
                    stringResource(FluxFormat.levelName(outcome.levelTo)),
                ),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (!sober) QuestsDone(card.questsDone, allComplete = state.quests?.allComplete == true)
        val surprise = outcome.surprise
        if (surprise != null && !(sober && (surprise.kind == SurpriseKind.CHEST || surprise.kind == SurpriseKind.GOLD_CARD))) {
            Text(surprise.text, style = MaterialTheme.typography.bodyMedium)
        }
        if (outcome.board.validAttemptsToday == Thresholds.DAILY_FULL_UP_TO + 1) {
            Text(stringResource(R.string.flux_daily_limit), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Links(card, vm)
        if (card.proposesTutor) TutorOffer(card, vm)
        Button(onClick = vm::next, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(NextTag)) {
            Text(stringResource(R.string.flux_next))
        }
    }
}

@Composable
private fun VerdictRow(verdict: Verdict, evidence: EvidenceClass, showEvidence: Boolean) {
    val look = lookOf(verdict)
    val label = stringResource(look.label)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            shape = RoundedCornerShape(50),
            color = look.color.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, look.color),
            modifier = Modifier.testTag(VerdictTag).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(look.icon, contentDescription = null, tint = look.color, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        if (showEvidence) {
            Text(stringResource(evidenceLabel(evidence)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun evidenceLabel(evidence: EvidenceClass): Int =
    when (evidence) {
        EvidenceClass.EXACT -> R.string.flux_evidence_exact
        EvidenceClass.RULES -> R.string.flux_evidence_rules
        EvidenceClass.SELF -> R.string.flux_evidence_self
        EvidenceClass.AI -> R.string.flux_evidence_ai
    }

/** The sentence of the document, with the key words of the answer in bold. */
@Composable
private fun SourceSentence(outcome: FeedOutcome) {
    val parts = remember(outcome) { markMatched(outcome.source, outcome.judgement.matched) }
    val text: AnnotatedString =
        buildAnnotatedString {
            for (part in parts) {
                if (part.marked) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part.text) } else append(part.text)
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.flux_source), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** « +4 » and the line that adds it up. A declined answer shows nothing here: it paid nothing and says nothing about it. */
@Composable
private fun PointsBlock(outcome: FeedOutcome, gold: Boolean) {
    if (outcome.judgement.verdict == Verdict.DECLINED) return
    val points = outcome.event.points
    if (points <= 0) {
        Text(stringResource(R.string.flux_no_points), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val scale = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) { scale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy)) }
    val description = pluralStringResource(R.plurals.flux_points_description, points, points)
    val line = outcome.lines.joinToString(" · ") { "${it.label} +${it.points}" }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.flux_points_gained, points),
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.testTag(PointsTag).semantics { contentDescription = description }.graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
        )
        // The delay and its factor read as a success: only a right answer says them.
        if (outcome.judgement.verdict == Verdict.RIGHT) {
            gapLine(outcome.event.gapDays, outcome.event.freshness)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
        if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium)
        if (gold) Text(stringResource(R.string.flux_gold), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * « Retrouvée après 9 jours ×2,5 »: the delay that the engine's own lines do not state, and what it was worth. Null under one
 * day. The multiplier is left out when it is 1.
 */
@Composable
private fun gapLine(gapDays: Float?, freshness: Freshness): String? {
    if (gapDays == null || gapDays < 1f) return null
    val days = gapDays.toInt()
    val text = pluralStringResource(R.plurals.flux_gap_days, days, days)
    val factor = Scoring.delayFactor(gapDays, freshness)
    if (factor == 1f) return text
    return stringResource(R.string.flux_gap_line, text, FluxFormat.factorLabel(factor))
}

/** « Ma réponse était juste » and « Cette carte est inutile », each replaced by its confirmation once used. */
@Composable
private fun Links(card: FluxCard, vm: FluxViewModel) {
    Column {
        if (card.contested) {
            Text(stringResource(R.string.flux_contested), style = MaterialTheme.typography.bodyMedium)
        } else if (card.canContest) {
            TextButton(onClick = vm::contest, modifier = Modifier.heightIn(min = 48.dp).testTag(ContestTag)) { Text(stringResource(R.string.flux_contest)) }
        }
        if (card.flaggedUseless) {
            Text(stringResource(R.string.flux_useless_done), style = MaterialTheme.typography.bodyMedium)
        } else {
            TextButton(onClick = vm::flagUseless, modifier = Modifier.heightIn(min = 48.dp).testTag(UselessTag)) { Text(stringResource(R.string.flux_useless)) }
        }
    }
}
