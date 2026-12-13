package io.github.benidrissa.lectio.feature.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropPortrait
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FormatAlignJustify
import androidx.compose.material.icons.filled.ImportContacts
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.StayCurrentLandscape
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationView
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.ui.inLanguages
import io.github.benidrissa.lectio.ui.languageNameAsTitle
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import io.github.benidrissa.lectio.ui.zoom.ReaderZoomController
import io.github.benidrissa.lectio.ui.zoom.TextSizeControl
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.Locale
import kotlin.math.roundToInt

/**
 * A panel that rises from the bottom over the text. It lives in the same window as the screen (no dialog window), so that it takes the
 * theme, can be tested and photographed with the rest, and closes with the back key, the scrim or its close button.
 */
@Composable
internal fun SheetPanel(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val close = stringResource(R.string.reader_close)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val maxSheetHeight = maxHeight * 0.88f
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = close, onClick = onDismiss)
                .testTag("reader_sheet_scrim"),
        )
        Surface(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .semantics { paneTitle = title }
                    .testTag("reader_sheet"),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.navigationBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.touchTarget().testTag("reader_sheet_close")) {
                        Icon(Icons.Filled.Close, contentDescription = close)
                    }
                }
                content()
            }
        }
    }
}

// ---- display settings -------------------------------------------------------------------------------------------------------

private const val MIN_LINE_SPACING = 1.2f
private const val MAX_LINE_SPACING = 2f

private fun roundTenth(value: Float): Float = (value * 10).roundToInt() / 10f

@Composable
internal fun DisplaySheet(
    settings: AppSettings,
    controller: ReaderZoomController,
    onReader: (persist: Boolean, (ReaderSettings) -> ReaderSettings) -> Unit,
    onTheme: (ThemeMode) -> Unit,
    onPersist: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reader = settings.reader
    SheetPanel(stringResource(R.string.reader_display_title), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Through the controller, so that the passage being read stays in place and the text has one source of size.
            TextSizeControl(
                scale = controller.zoom.committed,
                onScale = controller::setScale,
                onReset = controller::reset,
                hint = stringResource(R.string.reader_display_text_hint),
            )
            StepSlider(
                label = stringResource(R.string.reader_display_line_spacing),
                valueText = String.format(Locale.FRANCE, "%.1f", reader.lineSpacing),
                value = reader.lineSpacing,
                range = MIN_LINE_SPACING..MAX_LINE_SPACING,
                steps = 7,
                lessIcon = null,
                lessDescription = stringResource(R.string.reader_display_spacing_tighter),
                moreIcon = null,
                moreDescription = stringResource(R.string.reader_display_spacing_looser),
                tag = "reader_line_spacing",
                onChange = { value -> onReader(false) { it.copy(lineSpacing = roundTenth(value)) } },
                onFinished = onPersist,
                onStep = { delta -> onReader(true) { it.copy(lineSpacing = roundTenth(it.lineSpacing + delta).coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING)) } },
            )
            VisualDropdown(
                label = stringResource(R.string.reader_display_font),
                options =
                    listOf(
                        VisualOption(ReaderFont.SERIF, Icons.AutoMirrored.Filled.MenuBook, stringResource(R.string.reader_font_serif_title), stringResource(R.string.reader_font_serif_description)),
                        VisualOption(ReaderFont.SANS, Icons.Filled.TextFields, stringResource(R.string.reader_font_sans_title), stringResource(R.string.reader_font_sans_description)),
                    ),
                selected = reader.font,
                onSelect = { font -> onReader(true) { it.copy(font = font) } },
                modifier = Modifier.testTag("reader_font"),
            )
            VisualDropdown(
                label = stringResource(R.string.reader_display_align),
                options =
                    listOf(
                        VisualOption(false, Icons.AutoMirrored.Filled.FormatAlignLeft, stringResource(R.string.reader_align_left_title), stringResource(R.string.reader_align_left_description)),
                        VisualOption(true, Icons.Filled.FormatAlignJustify, stringResource(R.string.reader_align_justify_title), stringResource(R.string.reader_align_justify_description)),
                    ),
                selected = reader.justify,
                onSelect = { justify -> onReader(true) { it.copy(justify = justify) } },
                modifier = Modifier.testTag("reader_align"),
            )
            VisualDropdown(
                label = stringResource(R.string.reader_display_theme),
                options =
                    listOf(
                        VisualOption(ThemeMode.SYSTEM, Icons.Filled.BrightnessAuto, stringResource(R.string.reader_theme_system_title), stringResource(R.string.reader_theme_system_description)),
                        VisualOption(ThemeMode.LIGHT, Icons.Filled.LightMode, stringResource(R.string.reader_theme_light_title), stringResource(R.string.reader_theme_light_description)),
                        VisualOption(ThemeMode.DARK, Icons.Filled.DarkMode, stringResource(R.string.reader_theme_dark_title), stringResource(R.string.reader_theme_dark_description)),
                        VisualOption(ThemeMode.SEPIA, Icons.Filled.AutoStories, stringResource(R.string.reader_theme_sepia_title), stringResource(R.string.reader_theme_sepia_description)),
                    ),
                selected = settings.theme,
                onSelect = onTheme,
                modifier = Modifier.testTag("reader_theme"),
            )
            VisualDropdown(
                label = stringResource(R.string.reader_display_layout),
                options =
                    listOf(
                        VisualOption(false, Icons.Filled.SwapVert, stringResource(R.string.reader_layout_scroll_title), stringResource(R.string.reader_layout_scroll_description)),
                        VisualOption(true, Icons.Filled.ViewCarousel, stringResource(R.string.reader_layout_pages_title), stringResource(R.string.reader_layout_pages_description)),
                    ),
                selected = reader.paged,
                onSelect = { paged -> onReader(true) { it.copy(paged = paged) } },
                modifier = Modifier.testTag("reader_layout"),
            )
            // The choice also holds for the original pages of a PDF, so it can be made in any layout; the line under it says that
            // the text itself needs the "Pages" layout.
            VisualDropdown(
                label = stringResource(R.string.reader_display_two_pages),
                options =
                    listOf(
                        VisualOption(TwoPages.AUTO, Icons.Filled.ImportContacts, stringResource(R.string.reader_two_pages_auto_title), stringResource(R.string.reader_two_pages_auto_description)),
                        VisualOption(TwoPages.LANDSCAPE, Icons.Filled.StayCurrentLandscape, stringResource(R.string.reader_two_pages_landscape_title), stringResource(R.string.reader_two_pages_landscape_description)),
                        VisualOption(TwoPages.NEVER, Icons.Filled.CropPortrait, stringResource(R.string.reader_two_pages_never_title), stringResource(R.string.reader_two_pages_never_description)),
                    ),
                selected = reader.twoPages,
                onSelect = { choice -> onReader(true) { it.copy(twoPages = choice) } },
                modifier = Modifier.testTag("reader_two_pages"),
            )
            if (!reader.paged) {
                Text(
                    text = stringResource(R.string.reader_two_pages_needs_pages),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reader_two_pages_hint"),
                )
            }
            SwitchRow(
                label = stringResource(R.string.reader_display_keep_on),
                checked = reader.keepScreenOn,
                onChange = { keep -> onReader(true) { it.copy(keepScreenOn = keep) } },
                tag = "reader_keep_on",
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun StepSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    lessIcon: ImageVector?,
    lessDescription: String,
    moreIcon: ImageVector?,
    moreDescription: String,
    tag: String,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
    onStep: (Float) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("${tag}_value"))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onStep(-0.1f) }, modifier = Modifier.touchTarget().testTag("${tag}_less")) {
                if (lessIcon != null) {
                    Icon(lessIcon, contentDescription = lessDescription)
                } else {
                    Text("−", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { contentDescription = lessDescription })
                }
            }
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = onChange,
                onValueChangeFinished = onFinished,
                valueRange = range,
                steps = steps,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag("${tag}_slider")
                        .semantics {
                            contentDescription = label
                            stateDescription = valueText
                        },
            )
            IconButton(onClick = { onStep(0.1f) }, modifier = Modifier.touchTarget().testTag("${tag}_more")) {
                if (moreIcon != null) {
                    Icon(moreIcon, contentDescription = moreDescription)
                } else {
                    Text("+", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { contentDescription = moreDescription })
                }
            }
        }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

// ---- table of contents ------------------------------------------------------------------------------------------------------

/**
 * The table of contents: a lazy, indented list that opens on the section being read, with a field to filter the titles (a textbook
 * can have hundreds of them).
 *
 * It reads in the language the text is shown in ([display]): the translation of a title in the place of the title, or under it when
 * both are shown, as soon as [translated] holds it; until then the title as the document has it. A title is the heading of its
 * section, so its translation is the one of that heading in the text. Only the titles on screen are asked for, and with [ahead]
 * the next screen of them ([onTitlesShown], the heading blocks; an empty list when the table goes): the table of a whole book is
 * never translated for having been opened. [working] is false once the translator has stopped on a problem (the reader's card says
 * which): a title is then no longer shown as on its way.
 */
@Composable
internal fun TocSheet(
    entries: List<TocEntry>,
    currentSection: Int?,
    onJump: (TocEntry) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    display: TranslationDisplay = TranslationDisplay.ORIGINAL,
    translated: TranslationView? = null,
    translatedLocale: LocaleList? = null,
    ahead: Boolean = true,
    working: Boolean = true,
    onTitlesShown: (List<Int>) -> Unit = {},
) {
    val inTranslation = display != TranslationDisplay.ORIGINAL
    val titleIn: (TocEntry) -> String? = { entry -> if (inTranslation) translated?.get(entry.firstBlock)?.takeIf { it.isWritten }?.text else null }
    SheetPanel(stringResource(R.string.reader_toc_title), onDismiss, modifier) {
        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.reader_toc_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            )
        } else {
            var filter by rememberSaveable { mutableStateOf("") }
            val foldedTitles = remember(entries) { entries.map { DocumentSearch.fold(it.title) } }
            val needle = DocumentSearch.fold(filter.trim())
            // The filter looks at the title as it is read as well: a title shown in French is found by its French words. The titles
            // translated so far only: the filter asks for no translation.
            val shown =
                remember(entries, foldedTitles, needle, if (needle.isEmpty() || !inTranslation) null else translated) {
                    if (needle.isEmpty()) {
                        entries
                    } else {
                        entries.filterIndexed { i, entry -> foldedTitles[i].contains(needle) || titleIn(entry)?.let { DocumentSearch.fold(it).contains(needle) } == true }
                    }
                }
            TextField(
                value = filter,
                onValueChange = { filter = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.reader_toc_filter)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (filter.isNotEmpty()) {
                        IconButton(onClick = { filter = "" }, modifier = Modifier.touchTarget()) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.reader_toc_filter_clear)) }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("reader_toc_filter"),
            )
            val currentIndex = shown.indexOfFirst { it.section == currentSection }
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 2).coerceAtLeast(0))
            if (inTranslation) {
                val report by rememberUpdatedState(onTitlesShown)
                LaunchedEffect(listState, shown, ahead) {
                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.let { (it.firstOrNull()?.index ?: -1) to (it.lastOrNull()?.index ?: -1) } }
                        .distinctUntilChanged()
                        .collect { (first, last) -> report(tocTitlesWanted(shown, first, last, ahead)) }
                }
                DisposableEffect(Unit) { onDispose { report(emptyList()) } }
            }
            if (shown.isEmpty()) {
                Text(
                    stringResource(R.string.reader_toc_no_match),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                )
            }
            LazyColumn(Modifier.weight(1f, fill = false).testTag("reader_toc_list"), state = listState) {
                itemsIndexed(shown, key = { _, entry -> entry.section }, contentType = { _, _ -> "toc" }) { _, entry ->
                    val current = entry.section == currentSection
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(role = Role.Button) { onJump(entry) }
                            .semantics { selected = current }
                            .padding(start = (24 + entry.indent * 16).dp, end = 24.dp, top = 8.dp, bottom = 8.dp)
                            .testTag("reader_toc_${entry.section}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val written = titleIn(entry)
                        val replaced = display == TranslationDisplay.TRANSLATION && written != null
                        // As in the text: a title whose translation is on its way is a little paler until it comes.
                        val awaited = working && display == TranslationDisplay.TRANSLATION && written == null && translated.isWaiting(entry.firstBlock)
                        val style = if (entry.indent == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (replaced) written.orEmpty() else entry.title,
                                style = if (replaced && translatedLocale != null) style.copy(localeList = translatedLocale) else style,
                                fontWeight = if (current) FontWeight.Bold else null,
                                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = if (awaited) Modifier.alpha(0.72f) else Modifier,
                            )
                            if (display == TranslationDisplay.BOTH && written != null) {
                                val under = MaterialTheme.typography.bodyMedium
                                Text(
                                    written,
                                    style = if (translatedLocale != null) under.copy(localeList = translatedLocale) else under,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 2.dp).testTag("reader_toc_translated_${entry.section}"),
                                )
                            }
                        }
                        if (current) {
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = stringResource(R.string.reader_toc_current),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ---- the voice --------------------------------------------------------------------------------------------------------------

/**
 * Said without blame: no natural voice is ready, the app never uses a robotic one, and here is how to get one. It names the
 * language that has no voice, because a voice is chosen for each language. When the import could not tell the language of the
 * document and several languages have a voice, the person says which one it is, among those that have a voice.
 */
@Composable
internal fun NoVoiceSheet(
    readiness: VoiceReadiness,
    onChooseVoice: () -> Unit,
    onDocumentLanguage: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    evidence: Evidence? = null,
    onOpenSources: () -> Unit = {},
) {
    val language = readiness.language
    val known = language.isNotEmpty()
    val title =
        if (known) {
            stringResource(R.string.reader_novoice_title_language, inLanguages(listOf(language)))
        } else {
            stringResource(R.string.reader_novoice_title_unknown)
        }
    val otherLanguages = readiness.chosenLanguages.filter { it != language }
    SheetPanel(title, onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val body =
                when {
                    !known && readiness.availability == AudioAvailability.NEEDS_LANGUAGE -> stringResource(R.string.reader_novoice_unknown_several)
                    !known -> stringResource(R.string.reader_novoice_unknown_none)
                    otherLanguages.isNotEmpty() ->
                        stringResource(R.string.reader_novoice_other_voices, inLanguages(otherLanguages), inLanguages(listOf(language)))
                    else -> stringResource(R.string.reader_novoice_body)
                }
            Text(body, style = MaterialTheme.typography.bodyLarge)
            if (known && readiness.chosenVoiceMissing) {
                Text(
                    stringResource(R.string.reader_novoice_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (readiness.availability == AudioAvailability.NEEDS_VALIDATION) {
                Text(
                    // With a voice chosen for another language, "none accepted yet" must say for which language.
                    if (known) {
                        stringResource(R.string.reader_novoice_validation_language, inLanguages(listOf(language)))
                    } else {
                        stringResource(R.string.reader_novoice_validation)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // The language is asked only when the import could not tell it, and only among the languages that have a voice. A
            // language the import did recognise is not corrected here.
            if (!known && otherLanguages.isNotEmpty()) {
                val options =
                    buildList {
                        add(
                            VisualOption(
                                "",
                                Icons.Filled.QuestionMark,
                                stringResource(R.string.reader_novoice_language_unknown_title),
                                stringResource(R.string.reader_novoice_language_unknown_description),
                            ),
                        )
                        otherLanguages.forEach {
                            add(VisualOption(it, Icons.Filled.RecordVoiceOver, languageNameAsTitle(it), stringResource(R.string.reader_novoice_language_voice_description)))
                        }
                    }
                VisualDropdown(
                    label = stringResource(R.string.reader_novoice_document_language),
                    options = options,
                    selected = "",
                    onSelect = { if (it.isNotEmpty()) onDocumentLanguage(it) },
                    modifier = Modifier.fillMaxWidth().testTag("reader_novoice_language"),
                )
            }
            InfoNote(stringResource(R.string.reader_novoice_policy))
            // Listening is a technique the screen offers, so its level of evidence is shown, and opens the sources.
            if (evidence != null) {
                SourcesBadge(evidence, onOpenSources, Modifier.testTag("reader_listening_badge"))
            }
            Button(onClick = onChooseVoice, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_choose_voice")) {
                Text(stringResource(R.string.reader_novoice_choose))
            }
            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reader_novoice_later")) {
                Text(stringResource(R.string.reader_novoice_later))
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ---- questions --------------------------------------------------------------------------------------------------------------

/** The question(s) that this passage answers. Never the answer: it is shown after the reading. */
@Composable
internal fun QuestionsSheet(marks: List<AnswerMark>, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    SheetPanel(pluralStringResource(R.plurals.reader_questions_title, marks.size), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            marks.forEach { mark ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Filled.QuestionMark,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(mark.question, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("reader_question_text"))
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                stringResource(R.string.reader_questions_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ---- the skim mode, what is known of it -----------------------------------------------------------------------------------

/** The evidence badge of the skim mode, what the studies show, the honest warning, and the way to the sources. */
@Composable
internal fun SkimInfoSheet(evidence: Evidence?, onOpenSources: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    SheetPanel(stringResource(R.string.reader_skim_info_title), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (evidence != null) {
                SourcesBadge(evidence, onOpenSources, Modifier.testTag("reader_skim_info_badge"))
                if (evidence.summary.isNotBlank()) Text(evidence.summary, style = MaterialTheme.typography.bodyLarge)
                InfoNote(evidence.caveat.ifBlank { stringResource(R.string.reader_skim_warning) })
            } else {
                InfoNote(stringResource(R.string.reader_skim_warning))
            }
            OutlinedButton(onClick = onOpenSources, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_skim_info_sources")) {
                Text(stringResource(R.string.reader_skim_info_sources))
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
