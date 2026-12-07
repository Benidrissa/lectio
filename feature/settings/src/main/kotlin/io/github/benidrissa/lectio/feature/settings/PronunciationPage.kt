package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal const val AddPronunciationTag = "pronunciation-add"
internal const val WrittenFieldTag = "pronunciation-written"
internal const val SpokenFieldTag = "pronunciation-spoken"
internal const val LanguageDropdownTag = "pronunciation-language"
internal const val SaveEntryTag = "pronunciation-save"
internal const val CancelEntryTag = "pronunciation-cancel"
internal const val EntryFormTag = "pronunciation-form"
internal const val EmptyDictionaryTag = "pronunciation-empty"

internal fun entryTag(kind: String, id: Long): String = "pronunciation-$kind:$id"

internal class PronunciationViewModel(private val repository: PronunciationRepository) : ViewModel() {
    /** Null until the dictionary has been read once. */
    val entries: StateFlow<List<PronunciationEntry>?> =
        repository.observe()
            .map<List<PronunciationEntry>, List<PronunciationEntry>?> { it.inDictionaryOrder() }
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    fun save(entry: PronunciationEntry) {
        viewModelScope.launch { softly { repository.save(entry) } }
    }

    fun delete(id: Long) {
        viewModelScope.launch { softly { repository.delete(id) } }
    }
}

@Composable
internal fun PronunciationPage(onBack: (() -> Unit)?) {
    val graph = LocalGraph.current
    val viewModel: PronunciationViewModel =
        viewModel(factory = viewModelFactory { initializer { PronunciationViewModel(graph.pronunciation) } })
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    PronunciationContent(entries = entries, onSave = viewModel::save, onDelete = viewModel::delete, onBack = onBack)
}

@Composable
internal fun PronunciationContent(
    entries: List<PronunciationEntry>?,
    onSave: (PronunciationEntry) -> Unit,
    onDelete: (Long) -> Unit,
    onBack: (() -> Unit)?,
) {
    // The form is part of the page, not a dialog: it opens where the entry is, and what was typed survives a rotation.
    var editing by rememberSaveable { mutableStateOf(false) }
    var draftId by rememberSaveable { mutableLongStateOf(0L) }
    var draftWritten by rememberSaveable { mutableStateOf("") }
    var draftSpoken by rememberSaveable { mutableStateOf("") }
    var draftLanguage by rememberSaveable { mutableStateOf("") }

    fun open(entry: PronunciationEntry?) {
        draftId = entry?.id ?: 0L
        draftWritten = entry?.written.orEmpty()
        draftSpoken = entry?.spoken.orEmpty()
        draftLanguage = entry?.language.orEmpty()
        editing = true
    }

    val form: @Composable () -> Unit = {
        EntryForm(
            isNew = draftId == 0L,
            written = draftWritten,
            onWritten = { draftWritten = it },
            spoken = draftSpoken,
            onSpoken = { draftSpoken = it },
            language = draftLanguage,
            onLanguage = { draftLanguage = it },
            onSave = {
                cleanEntry(draftId, draftWritten, draftSpoken, draftLanguage)?.let(onSave)
                editing = false
            },
            onCancel = { editing = false },
        )
    }

    PageScaffold(SettingsPage.PRONUNCIATION, stringResource(R.string.settings_pronunciation_title), onBack) {
        PageHeading(stringResource(R.string.settings_pronunciation_heading))
        Paragraph(stringResource(R.string.settings_pronunciation_intro))
        InfoNote(stringResource(R.string.settings_pronunciation_example), icon = Icons.Outlined.Translate)
        if (editing && draftId == 0L) {
            form()
        } else {
            Button(
                onClick = { open(null) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(AddPronunciationTag),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.settings_pronunciation_add), modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (entries != null) {
            if (entries.isEmpty()) {
                if (!editing) {
                    Paragraph(stringResource(R.string.settings_pronunciation_empty), muted = true, modifier = Modifier.testTag(EmptyDictionaryTag))
                }
            } else {
                SettingsCard {
                    entries.forEach { entry ->
                        if (editing && draftId == entry.id) {
                            form()
                        } else {
                            EntryRow(entry, onEdit = { open(entry) }, onDelete = { onDelete(entry.id) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryForm(
    isNew: Boolean,
    written: String,
    onWritten: (String) -> Unit,
    spoken: String,
    onSpoken: (String) -> Unit,
    language: String,
    onLanguage: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val canSave = cleanEntry(0, written, spoken, language) != null
    Column(Modifier.fillMaxWidth().testTag(EntryFormTag), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(if (isNew) R.string.settings_pronunciation_new else R.string.settings_pronunciation_edit),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        OutlinedTextField(
            value = written,
            onValueChange = onWritten,
            label = { Text(stringResource(R.string.settings_pronunciation_written)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag(WrittenFieldTag),
        )
        OutlinedTextField(
            value = spoken,
            onValueChange = onSpoken,
            label = { Text(stringResource(R.string.settings_pronunciation_spoken)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag(SpokenFieldTag),
        )
        VisualDropdown(
            label = stringResource(R.string.settings_pronunciation_language),
            options = languageOptions(language),
            selected = language,
            onSelect = onLanguage,
            modifier = Modifier.testTag(LanguageDropdownTag),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSave, enabled = canSave, modifier = Modifier.heightIn(min = 48.dp).testTag(SaveEntryTag)) {
                Text(stringResource(R.string.settings_save))
            }
            OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag(CancelEntryTag)) {
                Text(stringResource(R.string.settings_cancel))
            }
        }
    }
}

@Composable
private fun EntryRow(entry: PronunciationEntry, onEdit: () -> Unit, onDelete: () -> Unit) {
    val language = entry.language?.let { languageName(it) }
    val summary = stringResource(R.string.settings_pronunciation_row_description, entry.written, entry.spoken)
    Row(
        Modifier.fillMaxWidth().testTag(entryTag("row", entry.id)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = summary }) {
            Text(
                stringResource(R.string.settings_pronunciation_row, entry.written, entry.spoken),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (language != null) {
                Text(language, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = onEdit, modifier = Modifier.testTag(entryTag("edit", entry.id))) {
            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.settings_pronunciation_edit_entry, entry.written))
        }
        IconButton(onClick = onDelete, modifier = Modifier.testTag(entryTag("delete", entry.id))) {
            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.settings_pronunciation_delete_entry, entry.written))
        }
    }
}

/** "All languages", French and English, plus the language of an existing entry when it is another one, so that editing keeps it. */
@Composable
private fun languageOptions(current: String): List<VisualOption<String>> {
    val codes = (PronunciationLanguages + current).filter { it.isNotEmpty() }.distinct()
    return buildList {
        add(
            VisualOption(
                "",
                Icons.Outlined.Language,
                stringResource(R.string.settings_pronunciation_all_languages),
                stringResource(R.string.settings_pronunciation_all_languages_description),
            ),
        )
        codes.forEach { code ->
            add(
                VisualOption(
                    code,
                    Icons.Outlined.Translate,
                    languageName(code),
                    stringResource(R.string.settings_pronunciation_one_language_description, languageName(code).lowercase(java.util.Locale.FRENCH)),
                ),
            )
        }
    }
}
