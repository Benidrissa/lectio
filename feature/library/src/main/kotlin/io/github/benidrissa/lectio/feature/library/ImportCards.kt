package io.github.benidrissa.lectio.feature.library

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.ui.message

internal const val ImportProgressTag = "import-progress"
internal const val ImportFailureTag = "import-failure"

@Composable
private fun ImportStage.label(): String =
    stringResource(
        when (this) {
            ImportStage.DOWNLOADING -> R.string.library_stage_downloading
            ImportStage.READING -> R.string.library_stage_reading
            ImportStage.EXTRACTING_TEXT -> R.string.library_stage_extracting
            ImportStage.OCR -> R.string.library_stage_ocr
            ImportStage.ANALYZING -> R.string.library_stage_analyzing
            ImportStage.SAVING -> R.string.library_stage_saving
        },
    )

/** The import in progress: a card in the list, so the rest of the library stays usable. */
@Composable
internal fun ImportProgressCard(running: ImportUiState.Running, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val stage = running.stage.label()
    val fraction = running.fraction
    val percent = fraction?.let { Math.round(it * 100) }
    val percentText = percent?.let { stringResource(R.string.library_import_progress_percent, it) }
    Surface(
        modifier = modifier.fillMaxWidth().testTag(ImportProgressTag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.library_import_progress_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            // A live region lets a screen reader announce each stage as it changes, without stealing the focus.
            Text(
                text = stage,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().semantics { stateDescription = "$stage $percentText" },
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surface,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surface,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (percentText != null) {
                    Text(text = percentText, style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.library_import_cancel))
                }
            }
        }
    }
}

/** A failed import: the clear message of its kind, the detail when there is one, and "Réessayer" where it can help. */
@Composable
internal fun ImportFailureCard(
    failed: ImportUiState.Failed,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().testTag(ImportFailureTag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.library_import_failed_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = failed.error.message(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            failed.detail?.let {
                Text(text = stringResource(R.string.library_import_detail, it), style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.library_import_dismiss))
                }
                if (isRetryable(failed.error, failed.request)) {
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.library_import_retry))
                    }
                }
            }
        }
    }
}
