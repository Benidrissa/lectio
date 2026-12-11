package io.github.benidrissa.lectio.feature.library

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.InfoNote

internal enum class ImportPage { CHOICES, LINK, TEXT }

internal const val ImportFileChoiceTag = "import-choice-file"
internal const val ImportLinkChoiceTag = "import-choice-link"
internal const val ImportTextChoiceTag = "import-choice-text"
internal const val LinkFieldTag = "import-link-field"
internal const val TextFieldTag = "import-text-field"
internal const val TextTitleFieldTag = "import-text-title-field"
internal const val LinkSubmitTag = "import-link-submit"
internal const val TextSubmitTag = "import-text-submit"

/** The sheet opened by « Importer »: three choices, and the small form of the two that need one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportSheet(
    onDismiss: () -> Unit,
    onPickFile: () -> Unit,
    onRequest: (ImportRequest) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        ImportSheetContent(
            onPickFile = {
                onDismiss()
                onPickFile()
            },
            onRequest = {
                onDismiss()
                onRequest(it)
            },
        )
    }
}

/** The inside of the sheet, apart from its window so that it can be shown and tested on its own. */
@Composable
internal fun ImportSheetContent(
    onPickFile: () -> Unit,
    onRequest: (ImportRequest) -> Unit,
    modifier: Modifier = Modifier,
    initialPage: ImportPage = ImportPage.CHOICES,
) {
    var page by rememberSaveable { mutableStateOf(initialPage) }
    BackHandler(enabled = page != ImportPage.CHOICES) { page = ImportPage.CHOICES }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        when (page) {
            ImportPage.CHOICES ->
                Choices(onFile = onPickFile, onLink = { page = ImportPage.LINK }, onText = { page = ImportPage.TEXT })
            ImportPage.LINK ->
                LinkForm(onBack = { page = ImportPage.CHOICES }, onSubmit = { onRequest(ImportRequest.FromUrl(it)) })
            ImportPage.TEXT ->
                TextForm(onBack = { page = ImportPage.CHOICES }, onSubmit = { title, text -> onRequest(ImportRequest.FromText(title, text)) })
        }
    }
}

@Composable
private fun Choices(onFile: () -> Unit, onLink: () -> Unit, onText: () -> Unit) {
    Text(
        text = stringResource(R.string.library_sheet_title),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
    )
    Choice(Icons.Outlined.FileOpen, R.string.library_import_file_title, R.string.library_import_file_description, onFile, ImportFileChoiceTag)
    Choice(Icons.Outlined.Link, R.string.library_import_link_title, R.string.library_import_link_description, onLink, ImportLinkChoiceTag)
    Choice(Icons.AutoMirrored.Outlined.TextSnippet, R.string.library_import_text_title, R.string.library_import_text_description, onText, ImportTextChoiceTag)
}

/** One choice of a sheet: a picture, a name and a line that explains it. */
@Composable
internal fun Choice(icon: ImageVector, title: Int, description: Int, onClick: () -> Unit, tag: String) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 12.dp)
                .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(48.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(24.dp))
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FormHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.library_sheet_back))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
}

@Composable
private fun PasteButton(onPaste: (String) -> Unit) {
    val context = LocalContext.current
    TextButton(
        onClick = { readClipboard(context)?.let(onPaste) },
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.library_link_paste))
    }
}

/** The text on the clipboard, or null. Reading can be refused on some phones: that is not an error for the person. */
private fun readClipboard(context: Context): String? =
    try {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = manager?.primaryClip
        if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotBlank() } else null
    } catch (e: Exception) {
        null
    }

@Composable
private fun LinkForm(onBack: () -> Unit, onSubmit: (String) -> Unit) {
    var text by rememberSaveable(stateSaver = BoundedTextSaver) { mutableStateOf("") }
    var showError by rememberSaveable { mutableStateOf(false) }
    fun submit() {
        val link = normalizeLink(text)
        if (link == null) showError = true else onSubmit(link)
    }
    FormHeader(stringResource(R.string.library_link_title), onBack)
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            showError = false
        },
        modifier = Modifier.fillMaxWidth().testTag(LinkFieldTag),
        label = { Text(stringResource(R.string.library_link_label)) },
        placeholder = { Text(stringResource(R.string.library_link_placeholder)) },
        trailingIcon = {
            PasteButton {
                text = it.trim()
                showError = false
            }
        },
        isError = showError,
        supportingText = if (showError) ({ Text(stringResource(R.string.library_link_invalid)) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { submit() }),
    )
    Spacer(Modifier.size(12.dp))
    InfoNote(stringResource(R.string.library_link_note))
    Spacer(Modifier.size(16.dp))
    Button(
        onClick = { submit() },
        enabled = text.isNotBlank(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(LinkSubmitTag),
    ) {
        Text(stringResource(R.string.library_link_submit))
    }
}

/** The most characters of a pasted text kept across a rotation: the saved state of an activity is limited to about 1 MB in all. */
private const val MaxSavedTextLength = 50_000

/** Saves a pasted text only when it is small enough to survive a rotation; a book-sized one stays in memory and is lost with the process. */
private val BoundedTextSaver =
    androidx.compose.runtime.saveable.Saver<String, String>(
        save = { if (it.length <= MaxSavedTextLength) it else "" },
        restore = { it },
    )

@Composable
private fun TextForm(onBack: () -> Unit, onSubmit: (title: String?, text: String) -> Unit) {
    var title by rememberSaveable(stateSaver = BoundedTextSaver) { mutableStateOf("") }
    var text by rememberSaveable(stateSaver = BoundedTextSaver) { mutableStateOf("") }
    FormHeader(stringResource(R.string.library_text_title), onBack)
    OutlinedTextField(
        value = title,
        onValueChange = { title = it },
        modifier = Modifier.fillMaxWidth().testTag(TextTitleFieldTag),
        label = { Text(stringResource(R.string.library_text_title_label)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
    )
    Spacer(Modifier.size(12.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier.fillMaxWidth().testTag(TextFieldTag),
        label = { Text(stringResource(R.string.library_text_label)) },
        minLines = 5,
        maxLines = 10,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        PasteButton { text = it }
    }
    Spacer(Modifier.size(8.dp))
    Button(
        onClick = { onSubmit(title.trim().ifEmpty { null }, text.trim()) },
        enabled = text.isNotBlank(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(TextSubmitTag),
    ) {
        Text(stringResource(R.string.library_text_submit))
    }
}
