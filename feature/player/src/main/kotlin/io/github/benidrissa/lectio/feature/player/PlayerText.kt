package io.github.benidrissa.lectio.feature.player

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.benidrissa.lectio.model.AudioError
import io.github.benidrissa.lectio.model.VoiceEngine

/* The French wording of the values of the audio model, in one place so that the bar and the sheet say the same thing. */

@StringRes
internal fun AudioError.messageRes(): Int =
    when (this) {
        AudioError.NO_VOICE -> R.string.player_error_no_voice_for_language
        AudioError.VOICE_FAILED -> R.string.player_error_voice_failed
        AudioError.STORAGE_FULL -> R.string.player_error_storage_full
        AudioError.TRANSLATION_STOPPED -> R.string.player_error_translation_stopped
        AudioError.OTHER -> R.string.player_error_other
    }

@Composable
internal fun AudioError.message(): String = stringResource(messageRes())

/** The engine of a voice, said simply. */
@StringRes
internal fun VoiceEngine.labelRes(): Int =
    when (this) {
        VoiceEngine.SYSTEM -> R.string.player_engine_system
        VoiceEngine.EMBEDDED -> R.string.player_engine_embedded
    }

/** A speed read out for a screen reader: "1,5 fois la vitesse normale" rather than "1,5 multiplié par". */
@Composable
internal fun spokenSpeed(speed: Float): String = stringResource(R.string.player_speed_spoken, formatSpeedNumber(speed))

@StringRes
internal fun sleepTitleRes(minutes: Int): Int =
    when (minutes) {
        5 -> R.string.player_sleep_5
        15 -> R.string.player_sleep_15
        30 -> R.string.player_sleep_30
        60 -> R.string.player_sleep_60
        else -> R.string.player_sleep_off
    }

@StringRes
internal fun sleepDescriptionRes(minutes: Int): Int =
    when (minutes) {
        5 -> R.string.player_sleep_5_description
        15 -> R.string.player_sleep_15_description
        30 -> R.string.player_sleep_30_description
        60 -> R.string.player_sleep_60_description
        else -> R.string.player_sleep_off_description
    }
