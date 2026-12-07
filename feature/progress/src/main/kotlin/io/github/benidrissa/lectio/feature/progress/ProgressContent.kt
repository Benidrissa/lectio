package io.github.benidrissa.lectio.feature.progress

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.ProgressSummary
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.minutesLabel

internal const val ReviewNowTag = "progress-review-now"
internal const val SourcesTag = "progress-sources"
internal const val CalendarTag = "progress-calendar"
internal const val EncouragementTag = "progress-encouragement"

/** The progress screen from a state: easy to draw in tests and screenshots. [today] is a day number, like the active days. */
@Composable
internal fun ProgressContent(
    state: ProgressUiState,
    today: Long,
    onOpenReviews: () -> Unit,
    onOpenSources: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            LectioTopBar(title = stringResource(R.string.progress_title), onBack = null)
            if (!state.loaded) {
                val description = stringResource(R.string.progress_loading)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.semantics { contentDescription = description })
                }
            } else {
                val summary = state.summary
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    EncouragementLine(summary)
                    MemorySection(summary)
                    DocumentsSection(summary)
                    SessionsSection(summary)
                    RegularitySection(summary, today)
                    ReviewsSection(summary, onOpenReviews)
                    Footer(onOpenSources)
                }
            }
        }
    }
}

@Composable
private fun EncouragementLine(summary: ProgressSummary) {
    val text =
        when (encouragement(summary)) {
            Encouragement.REVIEWS_REMEMBERED -> stringResource(R.string.progress_encourage_reviews)
            Encouragement.REGULAR_WEEK -> stringResource(R.string.progress_encourage_regular)
            null -> return
        }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.testTag(EncouragementTag),
    )
}

/** A titled card: outlined, on the page colour, so that the bars and dots read well in every theme. */
@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

/**
 * A figure out of a total, in plain words, with a simple proportion bar. Without data it says what will appear here, and draws
 * no bar.
 */
@Composable
private fun Metric(label: String, part: Int, total: Int, emptyText: String, tag: String) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag(tag).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (total <= 0) {
            Text(text = emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(
                text = stringResource(R.string.progress_out_of_percent, part, total, percent(part, total)),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            ProportionBar(proportion(part, total))
        }
    }
}

@Composable
private fun ProportionBar(fraction: Float) {
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).clearAndSetSemantics {},
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/** A label and a value on one line. */
@Composable
private fun Figure(label: String, value: String, tag: String) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).testTag(tag).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(text = value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
    }
}

@Composable
private fun MemorySection(summary: ProgressSummary) {
    Section(stringResource(R.string.progress_memory_title)) {
        val nothingYet = summary.quizTotal <= 0 && summary.recallTotal <= 0 && summary.reviewsDone <= 0
        if (nothingYet) {
            Text(
                text = stringResource(R.string.progress_memory_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("progress-memory-empty"),
            )
        } else {
            Metric(stringResource(R.string.progress_quiz_label), summary.quizCorrect, summary.quizTotal, stringResource(R.string.progress_quiz_empty), "progress-quiz")
            Metric(stringResource(R.string.progress_recall_label), summary.recallFound, summary.recallTotal, stringResource(R.string.progress_recall_empty), "progress-recall")
            Metric(
                stringResource(R.string.progress_reviews_done_label),
                summary.reviewsRemembered,
                summary.reviewsDone,
                stringResource(R.string.progress_reviews_done_empty),
                "progress-reviews-done",
            )
        }
    }
}

@Composable
private fun DocumentsSection(summary: ProgressSummary) {
    Section(stringResource(R.string.progress_documents_title)) {
        Metric(
            label = stringResource(R.string.progress_documents_label),
            part = summary.documentsFinished,
            total = summary.documentsTotal,
            emptyText = stringResource(R.string.progress_documents_empty),
            tag = "progress-documents",
        )
    }
}

@Composable
private fun SessionsSection(summary: ProgressSummary) {
    Section(stringResource(R.string.progress_sessions_title)) {
        if (summary.sessionsTotal <= 0) {
            Text(
                text = stringResource(R.string.progress_sessions_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("progress-sessions-empty"),
            )
        } else {
            Figure(stringResource(R.string.progress_sessions_label), summary.sessionsTotal.toString(), "progress-sessions")
            Metric(
                label = stringResource(R.string.progress_sessions_useful_label),
                part = summary.sessionsUseful,
                total = summary.sessionsRated,
                emptyText = stringResource(R.string.progress_sessions_useful_empty),
                tag = "progress-useful",
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Figure(stringResource(R.string.progress_time_label), minutesLabel(summary.minutesActive), "progress-time")
                Text(
                    text = stringResource(R.string.progress_time_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RegularitySection(summary: ProgressSummary, today: Long) {
    Section(stringResource(R.string.progress_regularity_title)) {
        val weeks = calendarWeeks(today, summary.activeDays)
        val shown = activeDaysShown(weeks)
        if (summary.activeDays.isEmpty() && summary.activeDaysThisWeek <= 0) {
            Text(
                text = stringResource(R.string.progress_regularity_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ActivityCalendar(weeks, pluralStringResource(R.plurals.progress_calendar_description, shown, shown))
            Text(
                text = pluralStringResource(R.plurals.progress_week_days, summary.activeDaysThisWeek, summary.activeDaysThisWeek),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("progress-week-days"),
            )
            Text(
                text = stringResource(R.string.progress_calendar_legend),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The last four weeks as a small calendar of dots: a filled dot is a day with a session or a review. Read as one sentence. */
@Composable
private fun ActivityCalendar(weeks: List<List<CalendarDay>>, description: String) {
    val initials = stringArrayResource(R.array.progress_weekdays)
    Column(
        modifier = Modifier.fillMaxWidth().testTag(CalendarTag).clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            initials.forEach { initial ->
                Text(
                    text = initial,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        weeks.forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { day -> Box(Modifier.weight(1f).height(32.dp), contentAlignment = Alignment.Center) { Dot(day) } }
            }
        }
    }
}

@Composable
private fun Dot(day: CalendarDay) {
    val primary = MaterialTheme.colorScheme.primary
    val hollow = MaterialTheme.colorScheme.outline.copy(alpha = if (day.isFuture) 0.35f else 0.7f)
    if (day.isToday) {
        // Today wears a ring, filled inside when it already counts.
        Box(Modifier.size(26.dp).border(2.dp, primary, CircleShape), contentAlignment = Alignment.Center) {
            if (day.active) Box(Modifier.size(14.dp).background(primary, CircleShape))
        }
    } else if (day.active) {
        Box(Modifier.size(18.dp).background(primary, CircleShape))
    } else {
        Box(Modifier.size(18.dp).border(1.5.dp, hollow, CircleShape))
    }
}

@Composable
private fun ReviewsSection(summary: ProgressSummary, onOpenReviews: () -> Unit) {
    Section(stringResource(R.string.progress_reviews_title)) {
        if (summary.cardsTotal <= 0) {
            Text(
                text = stringResource(R.string.progress_cards_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Figure(stringResource(R.string.progress_cards_total), summary.cardsTotal.toString(), "progress-cards-total")
            Figure(stringResource(R.string.progress_cards_due), summary.cardsDue.toString(), "progress-cards-due")
            if (summary.cardsDue > 0) {
                Button(
                    onClick = onOpenReviews,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(ReviewNowTag),
                ) {
                    Text(stringResource(R.string.progress_review_now), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun Footer(onOpenSources: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.progress_privacy),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onOpenSources, modifier = Modifier.heightIn(min = 48.dp).testTag(SourcesTag)) {
            Text(stringResource(R.string.progress_sources), style = MaterialTheme.typography.titleSmall)
        }
    }
}
