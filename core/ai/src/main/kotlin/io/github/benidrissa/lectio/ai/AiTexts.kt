package io.github.benidrissa.lectio.ai

import android.content.Context
import androidx.annotation.StringRes
import java.util.Locale

/** The French sentences this module hands to the rest of the app (status errors, catalogue notes). */
internal class AiTexts(context: Context) {
    private val context: Context = context.applicationContext ?: context

    fun get(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    /** "2,6 Go" or "480 Mo", in French number style. */
    fun size(bytes: Long): String {
        val gigabytes = bytes / GIGABYTE
        return if (gigabytes >= 1.0) {
            get(R.string.ai_size_gigabytes, String.format(Locale.FRANCE, "%.1f", gigabytes))
        } else {
            get(R.string.ai_size_megabytes, String.format(Locale.FRANCE, "%.0f", (bytes / MEGABYTE).coerceAtLeast(1.0)))
        }
    }

    private companion object {
        const val GIGABYTE = 1_000_000_000.0
        const val MEGABYTE = 1_000_000.0
    }
}
