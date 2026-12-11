package io.github.benidrissa.lectio.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.readingMinutes
import io.github.benidrissa.lectio.ui.label
import io.github.benidrissa.lectio.ui.minutesLabel

/** The tag of a document in the library, whether it is shown as a line of the list or as a cover of the grid. */
internal fun documentRowTag(id: String): String = "document-row-$id"

internal fun documentMenuTag(id: String): String = "document-menu-$id"

internal const val DocumentMenuTitleTag = "document-menu-title"

/**
 * One document of the library: cover, title, author, type and indicative length, a thin progress bar or "Terminé".
 * A touch opens the sheet; a long press or the ⋮ button opens the actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentRow(
    document: DocumentInfo,
    wordsPerMinute: Int,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onChangeCover: () -> Unit,
    onToggleFinished: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val finished = document.finishedAt != null
    val minutes = readingMinutes(document.stats.wordCount, wordsPerMinute)
    Surface(
        modifier = modifier.fillMaxWidth().testTag(documentRowTag(document.id)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier =
                Modifier
                    .combinedClickable(
                        onClickLabel = stringResource(R.string.library_row_open),
                        onClick = onOpen,
                        onLongClickLabel = stringResource(R.string.library_row_actions),
                        onLongClick = { menuOpen = true },
                    ).padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.Top,
        ) {
            DocumentCover(document, Modifier.width(64.dp).height(88.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = document.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                document.author?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text =
                        if (minutes > 0) {
                            stringResource(R.string.library_row_meta, document.docType.label(), minutesLabel(minutes).replace(' ', '\u00a0'))
                        } else {
                            document.docType.label()
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                ProgressLine(document, finished)
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag(documentMenuTag(document.id))) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.library_row_menu, document.title))
                }
                DocumentMenu(
                    expanded = menuOpen,
                    finished = finished,
                    onDismiss = { menuOpen = false },
                    onRename = {
                        menuOpen = false
                        onRename()
                    },
                    onChangeCover = {
                        menuOpen = false
                        onChangeCover()
                    },
                    onToggleFinished = {
                        menuOpen = false
                        onToggleFinished()
                    },
                    onDelete = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun ProgressLine(document: DocumentInfo, finished: Boolean) {
    if (finished) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.library_row_finished),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        return
    }
    val progress = document.progress.coerceIn(0f, 1f)
    val percent = Math.round(progress * 100)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // The text says the same thing as the bar, so the bar stays silent for a screen reader.
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.weight(1f).height(4.dp).clearAndSetSemantics { },
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
        Text(
            text =
                if (percent > 0) {
                    stringResource(R.string.library_row_progress, percent)
                } else {
                    stringResource(R.string.library_row_not_started)
                },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The actions on a document, the same from a line of the list and from a cover of the grid. */
@Composable
internal fun DocumentMenu(
    expanded: Boolean,
    finished: Boolean,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onChangeCover: () -> Unit,
    onToggleFinished: () -> Unit,
    onDelete: () -> Unit,
    /** Written at the top of the menu where it may open over other documents, so that one sees which it is about. */
    title: String? = null,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 260.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp).testTag(DocumentMenuTitleTag),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_action_rename)) },
            leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
            onClick = onRename,
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_action_cover)) },
            leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
            onClick = onChangeCover,
        )
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(if (finished) R.string.library_action_mark_unfinished else R.string.library_action_mark_finished),
                    fontWeight = FontWeight.Normal,
                )
            },
            leadingIcon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null) },
            onClick = onToggleFinished,
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.library_action_delete), color = MaterialTheme.colorScheme.error) },
            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            onClick = onDelete,
        )
    }
}
