package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Subject
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.TimeBudget
import io.github.benidrissa.lectio.ui.EvidenceBadge
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.formatThousands
import io.github.benidrissa.lectio.ui.minutesLabel
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A touch target of 48 dp, as the accessibility rules ask: the 40 dp of a plain icon button is made up to it. */
internal fun Modifier.touchTarget(): Modifier = size(48.dp)

/*
 * The bars around the text. The top and the bottom bars hide on scroll by sliding out of view while their layout size stays the
 * same: the list keeps a constant padding, so hiding and showing them never moves the text.
 */

/**
 * The top of the screen: a [bar] that can slide away and a [strip] (coverage bar, timer) that stays in view and moves up to the
 * status bar when the bar is gone. [hide] is 0 with the bar shown and 1 with it hidden; it is read when placing, not when composing.
 */
@Composable
internal fun TopChrome(
    barVisible: Boolean,
    hide: () -> Float,
    statusTopPx: Int,
    onHeight: (Int) -> Unit,
    bar: @Composable () -> Unit,
    strip: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onStripHeight: (Int) -> Unit = {},
) {
    Layout(
        content = {
            Box(
                Modifier
                    .graphicsLayer { alpha = 1f - hide() }
                    .then(if (barVisible) Modifier else Modifier.clearAndSetSemantics { }),
            ) { bar() }
            Box(Modifier.onSizeChanged { onStripHeight(it.height) }) { strip() }
        },
        modifier = modifier.onSizeChanged { onHeight(it.height) },
    ) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val barPlaceable = measurables[0].measure(loose)
        val stripPlaceable = measurables[1].measure(loose)
        val width = maxOf(barPlaceable.width, stripPlaceable.width, constraints.minWidth)
        layout(width, barPlaceable.height + stripPlaceable.height) {
            val h = hide()
            barPlaceable.placeRelative(0, (-barPlaceable.height * h).roundToInt())
            val travel = (barPlaceable.height - statusTopPx).coerceAtLeast(0)
            stripPlaceable.placeRelative(0, barPlaceable.height - (travel * h).roundToInt())
        }
    }
}

/** The bottom of the screen: [persistent] things (audio bar, progress) that stay, above a [toolbar] that slides down and away. */
@Composable
internal fun BottomChrome(
    toolbarVisible: Boolean,
    hide: () -> Float,
    onHeight: (Int) -> Unit,
    persistent: @Composable () -> Unit,
    toolbar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onPersistentHeight: (Int) -> Unit = {},
) {
    Layout(
        content = {
            Box(Modifier.onSizeChanged { onPersistentHeight(it.height) }) { persistent() }
            Box(if (toolbarVisible) Modifier else Modifier.clearAndSetSemantics { }) { toolbar() }
        },
        modifier = modifier.onSizeChanged { onHeight(it.height) },
    ) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val persistentPlaceable = measurables[0].measure(loose)
        val toolbarPlaceable = measurables[1].measure(loose)
        val width = maxOf(persistentPlaceable.width, toolbarPlaceable.width, constraints.minWidth)
        layout(width, persistentPlaceable.height + toolbarPlaceable.height) {
            val h = hide()
            persistentPlaceable.placeRelative(0, (toolbarPlaceable.height * h).roundToInt())
            toolbarPlaceable.placeRelative(0, persistentPlaceable.height + (toolbarPlaceable.height * h).roundToInt())
        }
    }
}

/** The title bar: back, title, search and the menu. */
@Composable
internal fun ReaderTopBar(
    title: String,
    hasOriginal: Boolean,
    hasTimer: Boolean,
    timerHidden: Boolean,
    onSkimInfo: () -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onToc: () -> Unit,
    onOriginal: () -> Unit,
    onToggleTimer: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
    onTranslation: () -> Unit = {},
    onTutor: (() -> Unit)? = null,
    /** Opens the sheet of the sentences an AI chooses for the skim mode; null (skim off, no AI wired) hides its line. */
    onKeySentences: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    LectioTopBar(
        title = title,
        onBack = onBack,
        modifier = modifier,
        actions = {
            // The tutor is reachable at any moment of the reading: it comes first, and it is not hidden in the menu only.
            if (onTutor != null) {
                IconButton(onClick = onTutor, modifier = Modifier.touchTarget().testTag("reader_tutor")) {
                    Icon(Icons.Outlined.School, contentDescription = stringResource(R.string.reader_tutor_action))
                }
            }
            IconButton(onClick = onTranslation, modifier = Modifier.touchTarget().testTag("reader_translation")) {
                Icon(Icons.Filled.Translate, contentDescription = stringResource(R.string.reader_tr_action))
            }
            IconButton(onClick = onSearch, modifier = Modifier.touchTarget().testTag("reader_search")) {
                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.reader_search_action))
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.touchTarget().testTag("reader_menu")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.reader_menu_more))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    MenuEntry(R.string.reader_menu_toc, "reader_menu_toc") {
                        menuOpen = false
                        onToc()
                    }
                    MenuEntry(R.string.reader_menu_search, "reader_menu_search") {
                        menuOpen = false
                        onSearch()
                    }
                    MenuEntry(R.string.reader_tr_menu, "reader_menu_translation") {
                        menuOpen = false
                        onTranslation()
                    }
                    if (onTutor != null) {
                        MenuEntry(R.string.reader_tutor_menu, "reader_menu_tutor") {
                            menuOpen = false
                            onTutor()
                        }
                    }
                    if (hasOriginal) {
                        MenuEntry(R.string.reader_menu_original, "reader_menu_original") {
                            menuOpen = false
                            onOriginal()
                        }
                    }
                    MenuEntry(R.string.reader_menu_skim_info, "reader_menu_skim_info") {
                        menuOpen = false
                        onSkimInfo()
                    }
                    if (onKeySentences != null) {
                        MenuEntry(R.string.reader_keys_menu, "reader_menu_keys") {
                            menuOpen = false
                            onKeySentences()
                        }
                    }
                    if (hasTimer) {
                        MenuEntry(if (timerHidden) R.string.reader_menu_timer_show else R.string.reader_menu_timer_hide, "reader_menu_timer") {
                            menuOpen = false
                            onToggleTimer()
                        }
                    }
                    MenuEntry(R.string.reader_menu_finish, "reader_menu_finish") {
                        menuOpen = false
                        onFinish()
                    }
                }
            }
        },
    )
}

@Composable
private fun MenuEntry(label: Int, tag: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = onClick, modifier = Modifier.testTag(tag))
}

/** Search in the document: a field, the count, and the arrows between matches. */
@Composable
internal fun ReaderSearchBar(
    search: SearchState,
    onQuery: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (e: IllegalStateException) {
            // The field is not attached yet (it is in the first frame of a test): the person can still touch it.
        }
    }
    val count =
        when {
            search.query.trim().length < DocumentSearch.MIN_QUERY_LENGTH -> stringResource(R.string.reader_search_short)
            search.searching -> ""
            search.matches.isEmpty() -> stringResource(R.string.reader_search_none)
            search.truncated -> stringResource(R.string.reader_search_too_many, formatThousands(DocumentSearch.MAX_MATCHES))
            else -> stringResource(R.string.reader_search_count, search.current + 1, search.matches.size)
        }
    Surface(modifier.fillMaxWidth(), tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.statusBarsPadding().padding(bottom = 6.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose, modifier = Modifier.touchTarget().testTag("reader_search_close")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.reader_search_close))
                }
                TextField(
                    value = search.query,
                    onValueChange = onQuery,
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.reader_search_hint)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onNext() }),
                    colors =
                        TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = MaterialTheme.colorScheme.primary,
                        ),
                    modifier = Modifier.weight(1f).focusRequester(focus).testTag("reader_search_field"),
                )
                IconButton(onClick = onPrevious, enabled = search.matches.isNotEmpty(), modifier = Modifier.touchTarget().testTag("reader_search_previous")) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.reader_search_previous))
                }
                IconButton(onClick = onNext, enabled = search.matches.isNotEmpty(), modifier = Modifier.touchTarget().testTag("reader_search_next")) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.reader_search_next))
                }
            }
            Text(
                count,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(start = 64.dp, end = 16.dp)
                        .testTag("reader_search_count")
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** An evidence badge that opens the sources, with a touch target of 48 dp (the badge alone is only 28 dp high). */
@Composable
internal fun SourcesBadge(evidence: Evidence, onOpenSources: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onOpenSources),
        contentAlignment = Alignment.CenterStart,
    ) {
        EvidenceBadge(evidence.level, scope = evidence.scope.ifBlank { null })
    }
}

/**
 * The evidence badge of the skim mode, which opens the sources, the button that brings the warning back and, when an AI is wired
 * ([onKeySentences]), the way to the sentences it chooses for the page.
 */
@Composable
internal fun SkimBadgeRow(
    evidence: Evidence?,
    onOpenSources: () -> Unit,
    onShowWarning: () -> Unit,
    modifier: Modifier = Modifier,
    onKeySentences: (() -> Unit)? = null,
    /** A request for the AI's sentences is on its way, asked for by the person or by the reader itself. */
    keysBusy: Boolean = false,
    /** The automatic mode is on and waits for the person (a pause on spending, a failure): the sheet says why. */
    keysStopped: Boolean = false,
) {
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (evidence != null) SourcesBadge(evidence, onOpenSources, Modifier.testTag("reader_skim_badge"))
        }
        if (onKeySentences != null) {
            val status =
                when {
                    keysBusy -> stringResource(R.string.reader_keys_state_busy)
                    keysStopped -> stringResource(R.string.reader_keys_state_stopped)
                    else -> null
                }
            TextButton(
                onClick = onKeySentences,
                modifier = Modifier.heightIn(min = 48.dp).testTag("reader_skim_keys").semantics { if (status != null) stateDescription = status },
            ) {
                when {
                    keysBusy -> CircularProgressIndicator(Modifier.size(18.dp).testTag("reader_skim_keys_busy"), strokeWidth = 2.dp)
                    keysStopped -> Icon(Icons.Filled.PauseCircle, contentDescription = null, modifier = Modifier.size(18.dp).testTag("reader_skim_keys_stopped"))
                    else -> Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.reader_keys_action), maxLines = 1)
            }
        }
        IconButton(onClick = onShowWarning, modifier = Modifier.touchTarget().testTag("reader_skim_info")) {
            Icon(Icons.Filled.Info, contentDescription = stringResource(R.string.reader_skim_info), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Once an AI has chosen sentences: the switch that puts the first sentences back and the AI's again, to compare them on the page. */
@Composable
internal fun KeysCompareRow(shown: Boolean, onShown: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = shown, role = Role.Switch, onValueChange = onShown)
            .padding(start = 16.dp, end = 16.dp)
            .testTag("reader_skim_keys_compare"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.reader_keys_compare),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Switch(checked = shown, onCheckedChange = null)
    }
}

/** "Ce mode retient l'essentiel, pas les détails." with how to open a dimmed paragraph. */
@Composable
internal fun SkimWarning(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reader_skim_warning").semantics { liveRegion = LiveRegionMode.Polite },
                )
                Text(
                    stringResource(R.string.reader_skim_touch_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.reader_skim_warning_dismiss)) }
        }
    }
}

/** A thin bar cut into the sections of the document, each filled by the share of its blocks already seen. */
@Composable
internal fun CoverageBar(coverage: Coverage, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill = MaterialTheme.colorScheme.primary
    val percent = (coverage.overall * 100).roundToInt()
    val description = stringResource(R.string.reader_coverage_description)
    val state = stringResource(R.string.reader_coverage_state, percent)
    Canvas(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .testTag("reader_coverage")
            .semantics {
                contentDescription = description
                stateDescription = state
            },
    ) {
        val total = coverage.weights.sum()
        if (total <= 0f) {
            drawRect(track)
            return@Canvas
        }
        val gap = if (size.width / coverage.weights.size > 8f) 1.5.dp.toPx() else 0f
        var x = 0f
        coverage.weights.forEachIndexed { i, weight ->
            if (weight <= 0f) return@forEachIndexed
            val segment = size.width * weight / total
            val width = (segment - gap).coerceAtLeast(0.5f)
            drawRect(track, Offset(x, 0f), Size(width, size.height))
            val fraction = coverage.fills.getOrElse(i) { 0f }
            if (fraction > 0f) drawRect(fill, Offset(x, 0f), Size(width * fraction, size.height))
            x += segment
        }
    }
}

/** Time left and, soberly, whether the reading is on pace to cover the whole document. */
@Composable
internal fun TimerRow(budget: TimeBudget, elapsedSeconds: Int, section: Int, onHide: () -> Unit, modifier: Modifier = Modifier) {
    val remaining = remainingSeconds(budget, elapsedSeconds)
    val pace = paceOf(budget, section, elapsedSeconds)
    val remainingText =
        when {
            remaining <= 0 -> stringResource(R.string.reader_timer_over)
            remaining < 60 -> stringResource(R.string.reader_timer_remaining, stringResource(R.string.reader_timer_less_than_minute))
            else -> stringResource(R.string.reader_timer_remaining, minutesLabel(ceil(remaining / 60.0).toInt()))
        }
    val paceText = stringResource(if (pace == Pace.ON_TIME) R.string.reader_pace_on_time else R.string.reader_pace_late)
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f).testTag("reader_timer")) {
            Text(remainingText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                paceText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("reader_pace"),
            )
        }
        IconButton(onClick = onHide, modifier = Modifier.touchTarget().testTag("reader_timer_hide")) {
            Icon(Icons.Filled.VisibilityOff, contentDescription = stringResource(R.string.reader_timer_hide), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Survol, Questions, Audio, Rappel, Affichage: large labelled targets. */
@Composable
internal fun ReaderToolbar(
    skim: Boolean,
    audioActive: Boolean,
    onSkim: () -> Unit,
    onQuestions: () -> Unit,
    onAudio: () -> Unit,
    onRecall: () -> Unit,
    onDisplay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // The labels stay readable at the largest system font size without pushing the five targets off the screen.
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.3f))) {
        Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp, shadowElevation = 4.dp) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.navigationBarsPadding().padding(horizontal = 4.dp)) {
                    ToolbarButton(Icons.Filled.Subject, R.string.reader_tool_skim, "reader_tool_skim", selected = skim, onClick = onSkim)
                    ToolbarButton(Icons.Filled.Quiz, R.string.reader_tool_questions, "reader_tool_questions", onClick = onQuestions)
                    ToolbarButton(Icons.Filled.Headphones, R.string.reader_tool_audio, "reader_tool_audio", highlighted = audioActive, onClick = onAudio)
                    ToolbarButton(Icons.Filled.Replay, R.string.reader_tool_recall, "reader_tool_recall", onClick = onRecall)
                    ToolbarButton(Icons.Filled.FormatSize, R.string.reader_tool_display, "reader_tool_display", onClick = onDisplay)
                }
            }
        }
    }
}

@Composable
private fun RowScope.ToolbarButton(
    icon: ImageVector,
    label: Int,
    tag: String,
    onClick: () -> Unit,
    selected: Boolean? = null,
    highlighted: Boolean = false,
) {
    val interaction =
        if (selected != null) {
            Modifier.toggleable(value = selected, role = Role.Switch, onValueChange = { onClick() })
        } else {
            Modifier.clickable(role = Role.Button, onClick = onClick)
        }
    val on = selected == true || highlighted
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(16.dp))
            .then(interaction)
            .padding(vertical = 6.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(width = 56.dp, height = 32.dp)
                .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The quiet progress indication: the source page when the blocks carry pages, and the percentage. With [lastPage] (two pages of
 * text can hold several source pages), the range from [page] to it.
 */
@Composable
internal fun ProgressLine(page: Int?, percent: Int, paged: Boolean, modifier: Modifier = Modifier, lastPage: Int? = null) {
    val percentText = stringResource(R.string.reader_progress_percent, percent)
    val pages = pageRange(page, lastPage)
    val pageText =
        when {
            pages == null -> null
            pages.second != null -> stringResource(R.string.reader_progress_pages, pages.first, pages.second ?: pages.first)
            else -> stringResource(R.string.reader_progress_page, pages.first)
        }
    val text = if (pageText != null) "$pageText · $percentText" else percentText
    // A screen reader stumbles on the dash of "p. 3–4": it is given the range in words.
    val spoken = pages?.second?.let { stringResource(R.string.reader_progress_pages_spoken, pages.first, it) + " · " + percentText } ?: text
    val description = stringResource(R.string.reader_progress_description, spoken)
    Box(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), contentAlignment = if (paged) Alignment.Center else Alignment.CenterEnd) {
        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
            Text(
                text,
                style = if (paged) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                        .testTag("reader_progress")
                        .semantics { contentDescription = description },
            )
        }
    }
}

/** A line shown for a few seconds, e.g. "Ce passage répond à l'une de vos questions." */
@Composable
internal fun NoticeLine(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier.padding(horizontal = 16.dp),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 4.dp,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            modifier =
                Modifier
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag("reader_notice")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            textAlign = TextAlign.Center,
        )
    }
}

/** Shown while the voice reads and the list no longer follows it. */
@Composable
internal fun FollowVoiceButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp).testTag("reader_follow_voice")) {
        Icon(Icons.Filled.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.reader_follow_voice))
    }
}

/** The end of the list: « J'ai terminé ». */
@Composable
internal fun EndCard(onFinish: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(Modifier.padding(bottom = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            stringResource(R.string.reader_end_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.reader_end_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onFinish, modifier = Modifier.heightIn(min = 52.dp).testTag("reader_finish")) {
            Text(stringResource(R.string.reader_finish))
        }
    }
}

/** The discreet line that opens the part of the document chosen for the session. */
@Composable
internal fun PartStartMarker(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            stringResource(R.string.reader_part_start),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp).testTag("reader_part_start"),
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/**
 * The end of the part chosen for the session: « J'ai terminé » goes on to the next step, « Continuer la lecture » keeps reading
 * beyond (outside the session's coverage). Once the person continues, only the discreet line stays.
 */
@Composable
internal fun PartEndMarker(continued: Boolean, canContinue: Boolean, onFinish: () -> Unit, onContinue: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                stringResource(R.string.reader_part_end),
                style = if (continued) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp).testTag("reader_part_end").semantics { heading() },
            )
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        }
        if (!continued) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onFinish, modifier = Modifier.heightIn(min = 52.dp).testTag("reader_part_finish")) {
                Text(stringResource(R.string.reader_finish))
            }
            if (canContinue) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onContinue, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_part_continue")) {
                    Text(stringResource(R.string.reader_part_continue))
                }
            }
        }
    }
}
