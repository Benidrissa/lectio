package io.github.benidrissa.lectio.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.sentence
import io.github.benidrissa.lectio.model.targetSentence
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import io.github.benidrissa.lectio.model.sentenceBounds as translatedBounds

private fun languageName(code: String): Int = if (code == "fr") R.string.reader_tr_lang_french else R.string.reader_tr_lang_english

// ---- the strip ------------------------------------------------------------------------------------------------------------

/**
 * Under the top bar once the translation has been used for the document: what is shown, and one touch to switch. It carries the
 * work in progress in its words, and goes with the bars.
 */
@Composable
internal fun TranslationStrip(
    display: TranslationDisplay,
    direction: TranslationDirection?,
    working: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    /** The phone's model is translating: the strip says that its quality is lower, and offers to add a key. */
    phone: Boolean = false,
    onAddKey: () -> Unit = {},
) {
    val label =
        when {
            display == TranslationDisplay.ORIGINAL -> stringResource(R.string.reader_tr_strip_original)
            working -> stringResource(R.string.reader_tr_strip_working)
            display == TranslationDisplay.BOTH -> stringResource(R.string.reader_tr_strip_both)
            else -> stringResource(R.string.reader_tr_strip_translation, stringResource(languageName(direction?.target ?: "en")))
        }
    val action = stringResource(if (display == TranslationDisplay.ORIGINAL) R.string.reader_tr_strip_description_to_translation else R.string.reader_tr_strip_description_to_original)
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
                .padding(horizontal = 16.dp)
                .testTag("reader_tr_strip"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                // Not a live region: the label changes each time the work starts or stops, and would be read over the text being read.
                modifier = Modifier.weight(1f),
            )
        }
        if (phone && display != TranslationDisplay.ORIGINAL) {
            // Beside the touch row, not inside it: the button keeps its own place in the screen reader's order.
            Row(Modifier.fillMaxWidth().padding(start = 44.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.reader_tr_phone_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("reader_tr_strip_phone"),
                )
                TextButton(onClick = onAddKey, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_tr_strip_add_key")) {
                    Text(stringResource(R.string.reader_tr_phone_add_key))
                }
            }
        }
    }
}

// ---- the translation sheet --------------------------------------------------------------------------------------------------

@Composable
internal fun TranslationSheet(
    state: ReaderState,
    onDisplay: (TranslationDisplay) -> Unit,
    onLanguage: (String?) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onAddKey: () -> Unit = {},
) {
    val ui = state.translation
    val direction = state.direction
    val language = direction?.source
    val engine = ui.engine
    SheetPanel(stringResource(R.string.reader_tr_title), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            InfoNote(stringResource(R.string.reader_tr_note), Modifier.testTag("reader_tr_note"))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                VisualDropdown(
                    label = stringResource(R.string.reader_tr_language_label),
                    options =
                        listOf(
                            VisualOption<String?>(null, Icons.Filled.Translate, stringResource(R.string.reader_tr_language_unknown_title), stringResource(R.string.reader_tr_language_unknown_description)),
                            VisualOption("fr", Icons.Filled.Translate, stringResource(R.string.reader_tr_language_fr_title), stringResource(R.string.reader_tr_language_fr_description)),
                            VisualOption("en", Icons.Filled.Translate, stringResource(R.string.reader_tr_language_en_title), stringResource(R.string.reader_tr_language_en_description)),
                        ),
                    selected = language,
                    onSelect = onLanguage,
                    modifier = Modifier.testTag("reader_tr_language"),
                )
                Text(
                    when (direction) {
                        TranslationDirection.FR_TO_EN -> stringResource(R.string.reader_tr_direction_fr_en)
                        TranslationDirection.EN_TO_FR -> stringResource(R.string.reader_tr_direction_en_fr)
                        null -> stringResource(R.string.reader_tr_direction_ask)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reader_tr_direction"),
                )
            }
            VisualDropdown(
                label = stringResource(R.string.reader_tr_display_label),
                options =
                    listOf(
                        VisualOption(TranslationDisplay.ORIGINAL, Icons.AutoMirrored.Filled.MenuBook, stringResource(R.string.reader_tr_display_original_title), stringResource(R.string.reader_tr_display_original_description)),
                        VisualOption(TranslationDisplay.TRANSLATION, Icons.Filled.Translate, stringResource(R.string.reader_tr_display_translation_title), stringResource(R.string.reader_tr_display_translation_description)),
                        VisualOption(TranslationDisplay.BOTH, Icons.Filled.Splitscreen, stringResource(R.string.reader_tr_display_both_title), stringResource(R.string.reader_tr_display_both_description)),
                    ),
                selected = ui.doc.display,
                onSelect = onDisplay,
                enabled = direction != null,
                modifier = Modifier.testTag("reader_tr_display"),
            )
            val used = engine?.engine ?: ui.availability?.engine
            Text(
                stringResource(
                    when {
                        state.settings.translation.phoneOnly && ui.availability?.localReady == true -> R.string.reader_tr_engine_local
                        used == AiEngineKind.CLOUD -> R.string.reader_tr_engine_cloud
                        used == AiEngineKind.LOCAL_MODEL -> R.string.reader_tr_engine_local
                        else -> R.string.reader_tr_engine_none
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("reader_tr_engine"),
            )
            if (state.phoneTranslates) {
                Text(
                    stringResource(R.string.reader_tr_phone_note),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("reader_tr_phone_note"),
                )
                if (!state.settings.translation.phoneOnly) {
                    OutlinedButton(onClick = onAddKey, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_tr_add_key")) {
                        Text(stringResource(R.string.reader_tr_phone_add_key))
                    }
                }
            }
            val spent = maxOf(ui.doc.spentUsd, engine?.spentUsd ?: 0.0)
            Text(
                when {
                    spent <= 0.0 -> stringResource(R.string.reader_tr_spent_none)
                    isBelowOneCent(spent) -> stringResource(R.string.reader_tr_spent_less)
                    else -> stringResource(R.string.reader_tr_spent, formatUsd(spent))
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("reader_tr_spent"),
            )
            Text(stringResource(R.string.reader_tr_cost), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val ahead = state.settings.translation.readAhead
            Text(stringResource(if (ahead) R.string.reader_tr_scope_note else R.string.reader_tr_scope_note_no_ahead), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("reader_tr_scope"))
            Text(stringResource(R.string.reader_tr_longpress_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("reader_tr_longpress_hint"))
        }
    }
}

// ---- first use ------------------------------------------------------------------------------------------------------------

/**
 * The first use, in the reader: what is sent and to whom, what it costs, the key and the agreement. Nothing leaves before the person
 * has switched the agreement on. The key lives in this composable only: it is not in the reader's saved state, and not logged.
 */
@Composable
internal fun TranslationSetupSheet(
    then: AfterSetup,
    phoneReady: Boolean,
    readAhead: Boolean,
    agreementOnly: Boolean,
    confirm: Boolean,
    saveFailed: Boolean,
    onSave: (key: String, consent: Boolean) -> Unit,
    onConfirm: () -> Unit,
    onUsePhone: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var key by remember { mutableStateOf("") }
    var consent by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    val canSave = (agreementOnly || key.isNotBlank()) && consent
    SheetPanel(stringResource(R.string.reader_tr_setup_title), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(if (readAhead) R.string.reader_tr_setup_sent else R.string.reader_tr_setup_sent_no_ahead),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("reader_tr_setup_sent"),
            )
            Text(stringResource(R.string.reader_tr_setup_agreement), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.reader_tr_cost), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("reader_tr_setup_cost"))
            InfoNote(stringResource(R.string.reader_tr_note))
            if (confirm) {
                Text(stringResource(R.string.reader_tr_setup_confirm_intro), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("reader_tr_confirm_intro"))
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_tr_confirm"),
                ) {
                    Text(stringResource(if (then.peek != null) R.string.reader_tr_setup_confirm_peek else R.string.reader_tr_setup_confirm))
                }
            } else if (agreementOnly) {
                Text(stringResource(R.string.reader_tr_setup_key_stored), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("reader_tr_key_stored"))
            } else {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(stringResource(R.string.reader_tr_setup_key_label)) },
                    supportingText = { Text(stringResource(R.string.reader_tr_setup_key_help)) },
                    singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }, modifier = Modifier.touchTarget().testTag("reader_tr_key_toggle")) {
                            Icon(
                                if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = stringResource(if (visible) R.string.reader_tr_setup_key_hide else R.string.reader_tr_setup_key_show),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("reader_tr_key"),
                )
            }
            if (!confirm) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .toggleable(value = consent, role = Role.Switch, onValueChange = { consent = it })
                        .testTag("reader_tr_consent"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.reader_tr_setup_consent), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = consent, onCheckedChange = null)
                }
                if (saveFailed) {
                    Text(
                        stringResource(R.string.reader_tr_setup_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("reader_tr_setup_failed"),
                    )
                }
                Button(
                    onClick = { onSave(key, consent) },
                    enabled = canSave,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("reader_tr_save"),
                ) {
                    Text(stringResource(if (then.peek != null) R.string.reader_tr_setup_save_peek else R.string.reader_tr_setup_save))
                }
            }
            if (!phoneReady) {
                Text(
                    stringResource(R.string.reader_tr_setup_no_model),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reader_tr_setup_no_model"),
                )
            }
            if (phoneReady) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(stringResource(R.string.reader_tr_setup_local_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.reader_tr_setup_local_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onUsePhone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reader_tr_use_phone")) {
                    Text(stringResource(R.string.reader_tr_setup_local_button))
                }
            }
        }
    }
}

// ---- the problem card -------------------------------------------------------------------------------------------------------

internal enum class ProblemAction { CONFIGURE, FIX_KEY, RETRY, PHONE, CONTINUE, ORIGINAL, CHANGE_LANGUAGE }

/** The buttons of a problem, in order: at most two. The phone is offered only when a model is installed, and never taken without a touch. */
internal fun problemActions(problem: TranslationProblem, phoneReady: Boolean): List<ProblemAction> =
    when (problem) {
        TranslationProblem.NO_ENGINE, TranslationProblem.CONSENT_WITHDRAWN -> listOf(ProblemAction.CONFIGURE, ProblemAction.ORIGINAL)
        TranslationProblem.KEY_REFUSED -> listOf(ProblemAction.FIX_KEY, ProblemAction.ORIGINAL)
        TranslationProblem.BILLING -> listOf(ProblemAction.RETRY, ProblemAction.ORIGINAL)
        TranslationProblem.OFFLINE, TranslationProblem.RATE_LIMITED, TranslationProblem.SERVICE_BUSY ->
            if (phoneReady) listOf(ProblemAction.RETRY, ProblemAction.PHONE) else listOf(ProblemAction.RETRY, ProblemAction.ORIGINAL)
        TranslationProblem.OUT_OF_MEMORY, TranslationProblem.QUALITY -> listOf(ProblemAction.RETRY, ProblemAction.ORIGINAL)
        TranslationProblem.SPENDING_PAUSE -> listOf(ProblemAction.CONTINUE, ProblemAction.ORIGINAL)
        TranslationProblem.SAME_LANGUAGE -> listOf(ProblemAction.CHANGE_LANGUAGE, ProblemAction.ORIGINAL)
    }

@Composable
private fun problemText(problem: TranslationProblem, spentUsd: Double, direction: TranslationDirection?): String =
    when (problem) {
        TranslationProblem.NO_ENGINE -> stringResource(R.string.reader_tr_problem_no_engine)
        TranslationProblem.CONSENT_WITHDRAWN -> stringResource(R.string.reader_tr_problem_consent)
        TranslationProblem.KEY_REFUSED -> stringResource(R.string.reader_tr_problem_key)
        TranslationProblem.BILLING -> stringResource(R.string.reader_tr_problem_billing)
        TranslationProblem.OFFLINE -> stringResource(R.string.reader_tr_problem_offline)
        TranslationProblem.RATE_LIMITED, TranslationProblem.SERVICE_BUSY -> stringResource(R.string.reader_tr_problem_busy)
        TranslationProblem.OUT_OF_MEMORY -> stringResource(R.string.reader_tr_problem_memory)
        TranslationProblem.SPENDING_PAUSE -> stringResource(R.string.reader_tr_problem_spending, formatUsd(spentUsd))
        TranslationProblem.SAME_LANGUAGE -> stringResource(R.string.reader_tr_problem_same, stringResource(languageName(direction?.target ?: "en")))
        TranslationProblem.QUALITY -> stringResource(R.string.reader_tr_problem_quality)
    }

/**
 * The one problem that stops the translation, above the bottom toolbar: one sentence and one or two buttons, announced politely.
 * It is part of the layout, so it never covers the text; it goes when the problem does.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProblemCard(
    problem: TranslationProblem,
    spentUsd: Double,
    direction: TranslationDirection?,
    phoneReady: Boolean,
    onAction: (ProblemAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = problemActions(problem, phoneReady)
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("reader_tr_problem"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 2.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Text(
                problemText(problem, spentUsd, direction),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("reader_tr_problem_text"),
            )
            if (ProblemAction.PHONE in actions) {
                Text(
                    stringResource(R.string.reader_tr_phone_warning),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp, end = 8.dp),
                )
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                actions.forEach { action ->
                    TextButton(onClick = { onAction(action) }, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_tr_action_${action.name.lowercase()}")) {
                        Text(
                            stringResource(
                                when (action) {
                                    ProblemAction.CONFIGURE -> R.string.reader_tr_action_configure
                                    ProblemAction.FIX_KEY -> R.string.reader_tr_action_fix_key
                                    ProblemAction.RETRY -> R.string.reader_tr_action_retry
                                    ProblemAction.PHONE -> R.string.reader_tr_action_phone
                                    ProblemAction.CONTINUE -> R.string.reader_tr_action_continue
                                    ProblemAction.ORIGINAL -> R.string.reader_tr_action_original
                                    ProblemAction.CHANGE_LANGUAGE -> R.string.reader_tr_action_change_language
                                },
                            ),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

// ---- the peek -------------------------------------------------------------------------------------------------------------

/**
 * The small sheet of a long press: the original sentence, its translation (one block, asked for now), and the word under the finger
 * with its meaning in this sentence. « Traduire à partir d'ici » puts the translation in place of the text.
 */
@Composable
internal fun PeekSheet(
    state: ReaderState,
    peek: Peek,
    block: Block?,
    onFromHere: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** « Continuer » when the spending stands at a step the person has not accepted: the same acceptance as the card's. */
    onContinue: () -> Unit = {},
    /** « Réessayer » on a passage that failed. */
    onRetry: (block: Int) -> Unit = {},
) {
    val engine = state.translation.engine
    val written = engine?.view?.get(peek.block)?.takeIf { it.isWritten }
    val failed = written == null && engine?.view?.failure(peek.block) != null
    SheetPanel(stringResource(R.string.reader_tr_peek_title), onDismiss, modifier) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PeekPart(
                stringResource(R.string.reader_tr_peek_original),
                block?.let { if (it.sentenceStarts.isEmpty()) it.text else it.sentence(peek.sourceSentence.coerceIn(0, it.sentenceStarts.lastIndex)) }.orEmpty(),
                "reader_peek_original",
                state.direction?.source,
            )
            val translation =
                when {
                    written != null -> {
                        val index = written.targetSentence(peek.sourceSentence)
                        val (start, end) = written.translatedBounds(index)
                        written.text.substring(start, end).trim()
                    }
                    failed -> stringResource(R.string.reader_tr_peek_failed)
                    else -> stringResource(R.string.reader_tr_peek_waiting)
                }
            PeekPart(stringResource(R.string.reader_tr_peek_translation), translation, "reader_peek_translation", if (written != null) state.direction?.target else null)
            if (failed) {
                TextButton(onClick = { onRetry(peek.block) }, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_peek_retry")) {
                    Text(stringResource(R.string.reader_tr_block_retry))
                }
            }
            val problem = engine?.problem
            if (written == null && !failed && engine != null && problem != null) {
                Text(
                    problemText(problem, engine.spentUsd, state.direction),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("reader_peek_problem"),
                )
            }
            if (peek.word != null) {
                val meaning = peek.meaning
                val spent = maxOf(state.translation.doc.spentUsd, engine?.spentUsd ?: 0.0)
                val body =
                    when (meaning) {
                        is MeaningState.Done -> meaning.meaning.translation + (meaning.meaning.sense?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
                        MeaningState.Failed -> stringResource(R.string.reader_tr_peek_word_failed)
                        MeaningState.Paused -> problemText(TranslationProblem.SPENDING_PAUSE, spent, state.direction)
                        else -> stringResource(R.string.reader_tr_peek_word_loading)
                    }
                PeekPart(stringResource(R.string.reader_tr_peek_word, peek.word), body, "reader_peek_word", if (meaning is MeaningState.Done) peek.wordTarget else null)
                if (meaning is MeaningState.Done && meaning.meaning.others.isNotEmpty()) {
                    Text(
                        stringResource(R.string.reader_tr_peek_others, meaning.meaning.others.joinToString("\u00A0; ") { o -> o.translation + (o.gloss?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("reader_peek_others"),
                    )
                }
            }
            if (peek.meaning == MeaningState.Paused || (written == null && !failed && problem == TranslationProblem.SPENDING_PAUSE)) {
                TextButton(onClick = onContinue, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_peek_continue")) {
                    Text(stringResource(R.string.reader_tr_action_continue), fontWeight = FontWeight.SemiBold)
                }
            }
            InfoNote(stringResource(R.string.reader_tr_note))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_peek_close")) { Text(stringResource(R.string.reader_tr_peek_close)) }
                FilledTonalButton(onClick = onFromHere, modifier = Modifier.heightIn(min = 48.dp).testTag("reader_peek_from_here")) {
                    Text(stringResource(R.string.reader_tr_peek_from_here))
                }
            }
        }
    }
}

@Composable
private fun PeekPart(label: String, text: String, tag: String, language: String? = null) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // The text carries its own language, so that a screen reader does not read it with the voice of the other one.
        val style = MaterialTheme.typography.bodyLarge
        Text(text, style = if (language != null) style.copy(localeList = LocaleList(language)) else style, modifier = Modifier.testTag(tag))
    }
}

/** True while the session has requests on their way: the strip says « Traduction en cours… ». */
internal val ReaderState.translationWorking: Boolean
    get() = translation.engine?.let { (it.phase == TranslationPhase.WORKING || it.phase == TranslationPhase.WAITING) && it.problem == null } == true
