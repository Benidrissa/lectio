package io.github.benidrissa.lectio.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.EvidenceLevel
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.Technique

/* The French names of the model's values, in one place so that every screen says the same thing. */

@Composable
fun EvidenceLevel.label(): String =
    stringResource(
        when (this) {
            EvidenceLevel.HIGH -> R.string.ui_evidence_high
            EvidenceLevel.MODERATE -> R.string.ui_evidence_moderate
            EvidenceLevel.LIMITED -> R.string.ui_evidence_limited
            EvidenceLevel.UNTESTED -> R.string.ui_evidence_untested
        },
    )

@Composable
fun DocType.label(): String =
    stringResource(
        when (this) {
            DocType.SCIENTIFIC_ARTICLE -> R.string.ui_type_article
            DocType.TEXTBOOK -> R.string.ui_type_textbook
            DocType.REPORT -> R.string.ui_type_report
            DocType.ESSAY -> R.string.ui_type_essay
            DocType.NARRATIVE -> R.string.ui_type_narrative
            DocType.UNKNOWN -> R.string.ui_type_unknown
        },
    )

@Composable
fun DocFormat.label(): String =
    stringResource(
        when (this) {
            DocFormat.EPUB -> R.string.ui_format_epub
            DocFormat.PDF -> R.string.ui_format_pdf
            DocFormat.PDF_SCANNED -> R.string.ui_format_pdf_scanned
            DocFormat.WEB -> R.string.ui_format_web
            DocFormat.TEXT -> R.string.ui_format_text
        },
    )

@Composable
fun SourceKind.label(): String =
    stringResource(
        when (this) {
            SourceKind.FILE -> R.string.ui_source_file
            SourceKind.DRIVE -> R.string.ui_source_drive
            SourceKind.URL -> R.string.ui_source_url
            SourceKind.WEB_PAGE -> R.string.ui_source_web
            SourceKind.DOI -> R.string.ui_source_doi
            SourceKind.SHARED -> R.string.ui_source_shared
        },
    )

@Composable
fun Goal.label(): String =
    stringResource(
        when (this) {
            Goal.TRIAGE -> R.string.ui_goal_triage
            Goal.UNDERSTAND -> R.string.ui_goal_understand
            Goal.RETAIN -> R.string.ui_goal_retain
        },
    )

/** The one-line explanation of a goal. */
@Composable
fun Goal.description(): String =
    stringResource(
        when (this) {
            Goal.TRIAGE -> R.string.ui_goal_triage_description
            Goal.UNDERSTAND -> R.string.ui_goal_understand_description
            Goal.RETAIN -> R.string.ui_goal_retain_description
        },
    )

@Composable
fun Technique.label(): String =
    stringResource(
        when (this) {
            Technique.SKIM -> R.string.ui_technique_skim
            Technique.PREQUESTIONS -> R.string.ui_technique_prequestions
            Technique.RECALL -> R.string.ui_technique_recall
            Technique.SPACED_REVIEW -> R.string.ui_technique_spaced
            Technique.FULL_ROUTINE -> R.string.ui_technique_routine
            Technique.LISTENING -> R.string.ui_technique_listening
        },
    )

/** Who wrote a question or compared a recall, said plainly. */
@Composable
fun AiEngineKind.label(): String =
    stringResource(
        when (this) {
            AiEngineKind.RULES -> R.string.ui_engine_rules
            AiEngineKind.LOCAL_MODEL -> R.string.ui_engine_local
            AiEngineKind.CLOUD -> R.string.ui_engine_cloud
        },
    )

/** The clear message for a failed import. */
@Composable
fun ImportError.message(): String =
    stringResource(
        when (this) {
            ImportError.UNSUPPORTED_FORMAT -> R.string.ui_import_unsupported
            ImportError.DRM_PROTECTED -> R.string.ui_import_drm
            ImportError.PASSWORD_PROTECTED -> R.string.ui_import_password
            ImportError.EMPTY_DOCUMENT -> R.string.ui_import_empty
            ImportError.CORRUPTED -> R.string.ui_import_corrupted
            ImportError.TOO_LARGE -> R.string.ui_import_too_large
            ImportError.NETWORK -> R.string.ui_import_network
            ImportError.NOT_FOUND -> R.string.ui_import_not_found
            ImportError.NO_OPEN_ACCESS -> R.string.ui_import_no_open_access
            ImportError.OCR_FAILED -> R.string.ui_import_ocr_failed
            ImportError.STORAGE_FULL -> R.string.ui_import_storage_full
            ImportError.UNKNOWN -> R.string.ui_import_unknown
        },
    )

@Composable
fun ImportWarning.message(): String =
    stringResource(
        when (this) {
            ImportWarning.OCR_USED -> R.string.ui_warning_ocr_used
            ImportWarning.OCR_LOW_QUALITY -> R.string.ui_warning_ocr_low
            ImportWarning.COMPLEX_LAYOUT -> R.string.ui_warning_layout
            ImportWarning.TRUNCATED -> R.string.ui_warning_truncated
            ImportWarning.ABSTRACT_ONLY -> R.string.ui_warning_abstract_only
        },
    )

/** "12 min", "1 h 05". Durations are indicative: screens say so where they show them. */
@Composable
fun minutesLabel(minutes: Int): String =
    if (minutes < 60) {
        stringResource(R.string.ui_minutes, minutes)
    } else {
        stringResource(R.string.ui_hours_minutes, minutes / 60, minutes % 60)
    }

@Composable
fun wordsLabel(words: Int): String = pluralStringResource(R.plurals.ui_words, words, formatThousands(words))

/** 9000 becomes "9 000", with a narrow no-break space as French typography asks. */
fun formatThousands(value: Int): String {
    val digits = value.toString()
    val out = StringBuilder()
    for ((i, c) in digits.withIndex()) {
        if (i > 0 && (digits.length - i) % 3 == 0) out.append(' ')
        out.append(c)
    }
    return out.toString()
}
