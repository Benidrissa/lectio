package io.github.benidrissa.lectio.feature.document

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.readingMinutes
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.minutesLabel
import io.github.benidrissa.lectio.ui.wordsLabel

internal const val PartLineTag = "part-line"
internal const val PartChangeTag = "part-change"
internal const val PartFilterTag = "part-filter"
internal const val PartListTag = "part-list"
internal const val PartWholeTag = "part-whole"

internal fun partRowTag(section: Int): String = "part-row-$section"

private fun String.noBreak(): String = replace(' ', ' ')

/**
 * « Partie à travailler »: the part the session will work on, with a way to change it. It shows only for a long document that has
 * headings, once its structure has been read.
 */
@Composable
internal fun PartSection(state: DocumentUiState.Ready, onChange: () -> Unit, onFollowProposal: () -> Unit, modifier: Modifier = Modifier) {
    if (state.outline == null) return
    val part = state.part
    val words = part?.wordCount ?: state.outline.totalWords
    val minutes = readingMinutes(words, state.wordsPerMinute)
    val title = part?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.document_part_whole)
    Column(modifier = modifier.fillMaxWidth().testTag(PartLineTag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.document_part_heading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (part == null) Icons.AutoMirrored.Outlined.MenuBook else Icons.Outlined.AutoStories,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.document_part_size, wordsLabel(words).noBreak(), minutesLabel(minutes).noBreak()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onChange, modifier = Modifier.heightIn(min = 48.dp).testTag(PartChangeTag)) {
                    Text(stringResource(R.string.document_part_change))
                }
            }
        }
        Text(
            text = stringResource(if (part == null) R.string.document_part_hint_whole else R.string.document_part_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.partPicked) {
            TextButton(onClick = onFollowProposal, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.document_part_follow))
            }
        }
    }
}

/**
 * The page to choose the part: « Tout le document », then the table of contents as an indented tree with the words of each part
 * (sub-sections included). A lazy list with a filter field, so that 600 sections stay light.
 */
@Composable
internal fun PartPicker(
    state: DocumentUiState.Ready,
    onChoose: (section: Int?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val outline = state.outline
    var query by rememberSaveable { mutableStateOf("") }
    BackHandler(onBack = onClose)
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = { LectioTopBar(title = stringResource(R.string.document_part_heading), onBack = onClose) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.document_part_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (outline != null && outline.rows.size > FilterThreshold) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().testTag(PartFilterTag),
                        label = { Text(stringResource(R.string.document_part_filter)) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.document_part_filter_clear))
                                }
                            }
                        },
                        singleLine = true,
                    )
                }
            }
            val rows = remember(outline, query) { outline?.rows?.matching(query).orEmpty() }
            // Opens on the part now chosen, so that a long table of contents does not start at its top each time.
            val listState =
                rememberLazyListState(
                    initialFirstVisibleItemIndex = (rows.indexOfFirst { it.section == state.part?.section } + 1).coerceAtLeast(0),
                )
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f).testTag(PartListTag),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (query.isBlank() && outline != null) {
                    item(key = "whole") {
                        val words = outline.totalWords
                        PartRow(
                            title = stringResource(R.string.document_part_whole),
                            detail =
                                stringResource(
                                    R.string.document_part_size,
                                    wordsLabel(words).noBreak(),
                                    minutesLabel(readingMinutes(words, state.wordsPerMinute)).noBreak(),
                                ),
                            indent = 0,
                            selected = state.part == null,
                            onClick = { onChoose(null) },
                            tag = PartWholeTag,
                        )
                    }
                }
                if (rows.isEmpty() && query.isNotBlank()) {
                    item(key = "none") {
                        Text(
                            text = stringResource(R.string.document_part_none),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
                items(rows, key = { it.section }) { row ->
                    PartRow(
                        title = row.title,
                        detail =
                            stringResource(
                                R.string.document_part_size,
                                wordsLabel(row.part.wordCount).noBreak(),
                                minutesLabel(readingMinutes(row.part.wordCount, state.wordsPerMinute)).noBreak(),
                            ),
                        // Filtered rows are listed flat: their parents may be hidden, so an indent would mean nothing.
                        indent = if (query.isBlank()) (row.level - (outline?.topLevel ?: 1)).coerceIn(0, MaxIndent) else 0,
                        selected = state.part?.section == row.section,
                        onClick = { onChoose(row.section) },
                        tag = partRowTag(row.section),
                    )
                }
            }
        }
    }
}

private const val MaxIndent = 5
private const val FilterThreshold = 8

@Composable
private fun PartRow(title: String, detail: String, indent: Int, selected: Boolean, onClick: () -> Unit, tag: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(start = (indent * 16).dp).testTag(tag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
