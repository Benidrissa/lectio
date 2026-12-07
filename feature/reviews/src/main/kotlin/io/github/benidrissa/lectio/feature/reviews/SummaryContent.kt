package io.github.benidrissa.lectio.feature.reviews

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal const val SummaryLineTag = "reviews-summary-line"
internal const val SummaryNextTag = "reviews-summary-next"
internal const val SummaryBackTag = "reviews-summary-back"

/** The end of a session, sober: « 9 cartes revues, 7 sues. Prochaine révision demain. » No score, no praise. */
@Composable
internal fun SummaryContent(summary: SessionSummary, actions: ReviewsActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.reviews_summary_title),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.reviews_summary_line,
                                pluralStringResource(R.plurals.reviews_summary_reviewed, summary.reviewed, summary.reviewed),
                                pluralStringResource(R.plurals.reviews_summary_known, summary.known, summary.known),
                            ),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.testTag(SummaryLineTag),
                    )
                    if (summary.removed > 0) {
                        Text(
                            text = pluralStringResource(R.plurals.reviews_summary_removed, summary.removed, summary.removed),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    if (summary.remainingDue > 0) {
                        Text(
                            text = pluralStringResource(R.plurals.reviews_summary_remaining, summary.remainingDue, summary.remainingDue),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag(SummaryNextTag),
                        )
                    } else if (summary.next != null) {
                        Text(
                            text = summary.next.nextReviewText(),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag(SummaryNextTag),
                        )
                    }
                }
            }
        }
        BottomBar {
            Button(
                onClick = actions::closeSummary,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(SummaryBackTag),
            ) {
                Text(stringResource(R.string.reviews_summary_back), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
