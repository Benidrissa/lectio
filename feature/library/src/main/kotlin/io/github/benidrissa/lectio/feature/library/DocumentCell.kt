package io.github.benidrissa.lectio.feature.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.DocumentInfo

/** Width over height of a cover in the grid: between a printed page and a paperback, so that neither loses much at the edges. */
private const val CoverRatio = 5f / 7f

/**
 * One document of the grid: its cover with the progress written on it, and its title underneath, because a first page is not
 * always a cover one can recognise. A touch opens the sheet; a long press opens the actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentCell(
    document: DocumentInfo,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onChangeCover: () -> Unit,
    onToggleFinished: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val finished = document.finishedAt != null
    val percent = Math.round(document.progress.coerceIn(0f, 1f) * 100)
    val progressText =
        when {
            finished -> stringResource(R.string.library_row_finished)
            percent > 0 -> stringResource(R.string.library_row_progress, percent)
            else -> stringResource(R.string.library_row_not_started)
        }
    val spoken = stringResource(R.string.library_cell_spoken, document.title, progressText)
    Box(modifier) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(documentRowTag(document.id))
                    .clip(RoundedCornerShape(10.dp))
                    .combinedClickable(
                        onClickLabel = stringResource(R.string.library_row_open),
                        onClick = onOpen,
                        onLongClickLabel = stringResource(R.string.library_row_actions),
                        onLongClick = { menuOpen = true },
                    ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box {
                DocumentCover(document, Modifier.fillMaxWidth().aspectRatio(CoverRatio))
                if (finished || percent > 0) {
                    ProgressBadge(finished, progressText, Modifier.align(Alignment.BottomEnd).padding(6.dp))
                }
            }
            Text(
                text = document.title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                // Said in one go, the title first: the badge on the cover is not read a second time.
                modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 4.dp).semantics { contentDescription = spoken },
            )
        }
        DocumentMenu(
            title = document.title,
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

/**
 * How far the reading is, on the cover. Dark with white letters in both themes: it sits on a picture whose colours are not
 * known, and this pair reads on a white page as on a dark jacket.
 */
@Composable
private fun ProgressBadge(finished: Boolean, text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.clearAndSetSemantics { },
        shape = RoundedCornerShape(50),
        color = Color.Black.copy(alpha = 0.72f),
        contentColor = Color.White,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (finished) Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(text = text, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}
