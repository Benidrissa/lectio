package io.github.benidrissa.lectio.feature.feed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import java.time.ZoneId

/** « demain 8 h », « ce soir 19 h », « dans 3 jours 8 h »: the moment [at] as the reader says it, seen from now. */
@Composable
internal fun whenText(at: Long): String {
    val parts = remember(at) { FluxFormat.appointmentParts(at, System.currentTimeMillis(), ZoneId.systemDefault()) }
    val hour = FluxFormat.hourLabel(parts.hour, parts.minute)
    val dayRes = parts.dayRes
    val day = if (dayRes != null) stringResource(dayRes) else pluralStringResource(AppointmentParts.IN_DAYS_PLURAL, parts.days, parts.days)
    return "$day $hour"
}

/** « Prochain rendez-vous : demain 8 h, 6 idées », or null when no appointment is known. */
@Composable
internal fun nextAppointmentText(at: Long?, count: Int): String? {
    if (at == null || at <= 0) return null
    val moment = whenText(at)
    return if (count > 0) {
        stringResource(R.string.flux_next_appointment_count, moment, pluralStringResource(R.plurals.flux_ideas, count, count))
    } else {
        stringResource(R.string.flux_next_appointment, moment)
    }
}
