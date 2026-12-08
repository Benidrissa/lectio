package io.github.benidrissa.lectio.feature.reviews

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.benidrissa.lectio.ui.inLanguages

/** The French words for a delay: « demain », « dans 7 jours », « aujourd'hui à 18 h ». */
@Composable
internal fun WhenLabel.text(): String =
    when (kind) {
        WhenKind.TODAY ->
            if (timeOfDay != null) stringResource(R.string.reviews_when_today_at, timeOfDay) else stringResource(R.string.reviews_when_today)
        WhenKind.TOMORROW -> stringResource(R.string.reviews_when_tomorrow)
        WhenKind.DAYS -> pluralStringResource(R.plurals.reviews_when_days, count, count)
        WhenKind.MONTHS -> pluralStringResource(R.plurals.reviews_when_months, count, count)
        WhenKind.YEARS -> pluralStringResource(R.plurals.reviews_when_years, count, count)
    }

/** « Prochaine révision demain. » */
@Composable
internal fun WhenLabel.nextReviewText(): String = stringResource(R.string.reviews_next_review, text())

@Composable
internal fun VoiceNotice.text(language: String): String =
    if (this == VoiceNotice.NO_NATURAL_VOICE && language.isNotEmpty()) {
        stringResource(R.string.reviews_voice_no_voice_language, inLanguages(listOf(language)))
    } else {
        stringResource(this.textRes())
    }

private fun VoiceNotice.textRes(): Int =
    when (this) {
        VoiceNotice.NO_NATURAL_VOICE -> R.string.reviews_voice_no_voice
        VoiceNotice.LANGUAGE_UNKNOWN -> R.string.reviews_voice_language_unknown
        VoiceNotice.NEEDS_VALIDATION -> R.string.reviews_voice_needs_validation
        VoiceNotice.VOICE_FAILED -> R.string.reviews_voice_failed
    }

@Composable
internal fun DictationNotice.text(): String =
    stringResource(
        when (this) {
            DictationNotice.UNAVAILABLE -> R.string.reviews_dictation_unavailable
            DictationNotice.PERMISSION_DENIED -> R.string.reviews_dictation_denied
            DictationNotice.OFFLINE_PACK_MISSING -> R.string.reviews_dictation_offline
            DictationNotice.NOTHING_HEARD -> R.string.reviews_dictation_silent
        },
    )
