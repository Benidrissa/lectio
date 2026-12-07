package io.github.benidrissa.lectio.feature.library

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import io.github.benidrissa.lectio.ui.label

internal const val ImportButtonTag = "import-button"
internal const val SearchFieldTag = "library-search"
internal const val FiltersToggleTag = "library-filters-toggle"

/**
 * The library tab. [pendingImport] is an import asked from outside ("Open with Lectio", share): it starts at once and
 * [onImportConsumed] is called once it has been taken.
 */
@Composable
fun LibraryScreen(
    onOpenDocument: (documentId: String) -> Unit,
    pendingImport: ImportRequest? = null,
    onImportConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val graph = LocalGraph.current
    val viewModel: LibraryViewModel =
        viewModel(factory = viewModelFactory { initializer { LibraryViewModel(graph.documents, graph.importer, graph.settings) } })
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    // The request is handed to the view model first, then reported as consumed, so that it cannot be lost or run twice.
    LaunchedEffect(pendingImport) {
        if (pendingImport != null) {
            viewModel.startImport(pendingImport)
            onImportConsumed()
        }
    }
    val succeeded = state.import as? ImportUiState.Succeeded
    LaunchedEffect(succeeded) {
        if (succeeded != null) {
            onOpenDocument(succeeded.documentId)
            viewModel.importOpened()
        }
    }
    val noticeText = state.notice?.let { noticeText(it) }
    LaunchedEffect(state.notice, noticeText) {
        if (noticeText != null) {
            snackbar.showSnackbar(noticeText)
            viewModel.noticeShown()
        }
    }

    LibraryContent(
        state = state,
        actions =
            LibraryActions(
                onOpenDocument = onOpenDocument,
                onQueryChange = viewModel::setQuery,
                onTypeFilter = viewModel::setTypeFilter,
                onSourceFilter = viewModel::setSourceFilter,
                onClearFilters = viewModel::clearFilters,
                onRename = viewModel::rename,
                onSetFinished = viewModel::setFinished,
                onDelete = viewModel::delete,
                onStartImport = viewModel::startImport,
                onCancelImport = viewModel::cancelImport,
                onRetryImport = viewModel::retryImport,
                onDismissImport = viewModel::dismissImport,
                onImportWhileBusy = viewModel::notifyImportBusy,
            ),
        snackbarHostState = snackbar,
        modifier = modifier,
    )
}

@Composable
private fun noticeText(notice: Notice): String =
    stringResource(
        when (notice) {
            Notice.IMPORT_BUSY -> R.string.library_import_busy
            Notice.ACTION_FAILED -> R.string.library_action_failed
            Notice.DELETED -> R.string.library_deleted
        },
    )

internal class LibraryActions(
    val onOpenDocument: (String) -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onTypeFilter: (DocType?) -> Unit = {},
    val onSourceFilter: (SourceKind?) -> Unit = {},
    val onClearFilters: () -> Unit = {},
    val onRename: (id: String, title: String) -> Unit = { _, _ -> },
    val onSetFinished: (id: String, finished: Boolean) -> Unit = { _, _ -> },
    val onDelete: (String) -> Unit = {},
    val onStartImport: (ImportRequest) -> Unit = {},
    val onCancelImport: () -> Unit = {},
    val onRetryImport: () -> Unit = {},
    val onDismissImport: () -> Unit = {},
    val onImportWhileBusy: () -> Unit = {},
)

/** The whole library tab for a given state: the list, the import button, the import sheet and the dialogs. */
@Composable
internal fun LibraryContent(
    state: LibraryUiState,
    actions: LibraryActions,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    initialSheetOpen: Boolean = false,
) {
    val context = LocalContext.current
    var sheetOpen by rememberSaveable { mutableStateOf(initialSheetOpen) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }

    // The picker's launcher lives here, not in the sheet: the sheet closes as soon as the picker opens.
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                try {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                    // Not every provider offers a lasting permission, and the import only needs the one just granted.
                }
                actions.onStartImport(ImportRequest.FromUri(uri.toString(), sourceOfPickedUri(uri.authority)))
            }
        }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    if (state.import is ImportUiState.Running) actions.onImportWhileBusy() else sheetOpen = true
                },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.library_import)) },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.testTag(ImportButtonTag).heightIn(min = 56.dp),
            )
        },
    ) { padding ->
        LibraryList(
            state = state,
            actions = actions,
            onRename = { renameId = it },
            onDelete = { deleteId = it },
            modifier = Modifier.padding(padding).fillMaxSize(),
        )
    }

    if (sheetOpen) {
        ImportSheet(
            onDismiss = { sheetOpen = false },
            onPickFile = { picker.launch(PickerMimeTypes) },
            onRequest = actions.onStartImport,
        )
    }

    val toRename = renameId?.let { id -> state.items.firstOrNull { it.id == id } }
    if (toRename != null) {
        RenameDialog(
            document = toRename,
            onDismiss = { renameId = null },
            onConfirm = {
                actions.onRename(toRename.id, it)
                renameId = null
            },
        )
    }
    val toDelete = deleteId?.let { id -> state.items.firstOrNull { it.id == id } }
    if (toDelete != null) {
        DeleteDialog(
            document = toDelete,
            onDismiss = { deleteId = null },
            onConfirm = {
                actions.onDelete(toDelete.id)
                deleteId = null
            },
        )
    }
}

@Composable
private fun LibraryList(
    state: LibraryUiState,
    actions: LibraryActions,
    onRename: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        // The bottom space keeps the last document clear of the floating button.
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "title") {
            Text(
                text = stringResource(R.string.library_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 8.dp).semantics { heading() },
            )
        }
        when (val import = state.import) {
            is ImportUiState.Running -> item(key = "import") { ImportProgressCard(import, onCancel = actions.onCancelImport) }
            is ImportUiState.Failed ->
                item(key = "import") { ImportFailureCard(import, onRetry = actions.onRetryImport, onDismiss = actions.onDismissImport) }
            else -> Unit
        }
        if (state.isEmptyLibrary) {
            item(key = "welcome") { Welcome() }
        } else {
            if (state.showSearch || state.showFilters) {
                item(key = "filters") { FilterSection(state, actions) }
            }
            if (state.hasNoMatch) {
                item(key = "no-match") { NoMatch() }
            }
            items(state.items, key = { it.id }) { document ->
                DocumentRow(
                    document = document,
                    wordsPerMinute = state.wordsPerMinute,
                    onOpen = { actions.onOpenDocument(document.id) },
                    onRename = { onRename(document.id) },
                    onToggleFinished = { actions.onSetFinished(document.id, document.finishedAt == null) },
                    onDelete = { onDelete(document.id) },
                )
            }
        }
    }
}

@Composable
private fun Welcome() {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(
            Icons.AutoMirrored.Outlined.LibraryBooks,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.library_empty_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = stringResource(R.string.library_empty_honest),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.library_empty_privacy),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.library_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun NoMatch() {
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.library_no_match_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = stringResource(R.string.library_no_match_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun countLabel(count: Int): String =
    if (count == 0) {
        stringResource(R.string.library_documents_none)
    } else {
        pluralStringResource(R.plurals.library_documents_count, count, count)
    }

/** The search field and the two drop-downs of type and source. The drop-downs fold away; an active filter stays visible. */
@Composable
private fun FilterSection(state: LibraryUiState, actions: LibraryActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    val active = state.filters.activeCount
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.showSearch) {
            OutlinedTextField(
                value = state.filters.query,
                onValueChange = actions.onQueryChange,
                modifier = Modifier.fillMaxWidth().testTag(SearchFieldTag),
                label = { Text(stringResource(R.string.library_search_label)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.filters.query.isNotEmpty()) {
                        IconButton(onClick = { actions.onQueryChange("") }) {
                            Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.library_search_clear))
                        }
                    }
                },
                singleLine = true,
            )
        }
        if (state.showFilters) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { open = !open }, modifier = Modifier.heightIn(min = 48.dp).testTag(FiltersToggleTag)) {
                    Icon(Icons.Outlined.FilterList, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(
                        text =
                            if (active > 0) {
                                stringResource(R.string.library_filters_count, active)
                            } else {
                                stringResource(R.string.library_filters)
                            },
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    Icon(
                        if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = stringResource(if (open) R.string.library_filters_hide else R.string.library_filters_show),
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (active > 0) {
                    TextButton(onClick = actions.onClearFilters, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.library_filter_clear))
                    }
                }
            }
            if (!open && active > 0) {
                val summary = listOfNotNull(state.filters.type?.label(), state.filters.source?.label()).joinToString(" · ")
                Text(
                    text = stringResource(R.string.library_filters_summary, summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AnimatedVisibility(visible = open) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TypeFilter(state, actions)
                    SourceFilter(state, actions)
                }
            }
        }
    }
}

@Composable
private fun TypeFilter(state: LibraryUiState, actions: LibraryActions) {
    val options =
        listOf(VisualOption<DocType?>(null, Icons.AutoMirrored.Outlined.ViewList, stringResource(R.string.library_filter_all), stringResource(R.string.library_filter_all_types))) +
            DocType.entries.map { type ->
                VisualOption<DocType?>(type, type.filterIcon(), type.label(), countLabel(state.typeCounts[type] ?: 0))
            }
    VisualDropdown(
        label = stringResource(R.string.library_filter_type),
        options = options,
        selected = state.filters.type,
        onSelect = actions.onTypeFilter,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SourceFilter(state: LibraryUiState, actions: LibraryActions) {
    val options =
        listOf(VisualOption<SourceKind?>(null, Icons.AutoMirrored.Outlined.ViewList, stringResource(R.string.library_filter_all), stringResource(R.string.library_filter_all_sources))) +
            SourceKind.entries.map { source ->
                VisualOption<SourceKind?>(source, source.filterIcon(), source.label(), countLabel(state.sourceCounts[source] ?: 0))
            }
    VisualDropdown(
        label = stringResource(R.string.library_filter_source),
        options = options,
        selected = state.filters.source,
        onSelect = actions.onSourceFilter,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun RenameDialog(document: DocumentInfo, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var title by rememberSaveable(document.id) { mutableStateOf(document.title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.library_rename_title)) },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text(stringResource(R.string.library_rename_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(title) }, enabled = title.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.library_rename_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.library_cancel)) }
        },
    )
}

@Composable
private fun DeleteDialog(document: DocumentInfo, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.library_delete_title)) },
        text = { Text(stringResource(R.string.library_delete_body, document.title)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.library_delete_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.library_cancel)) }
        },
    )
}
