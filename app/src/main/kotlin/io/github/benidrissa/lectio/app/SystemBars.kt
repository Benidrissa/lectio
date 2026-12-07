package io.github.benidrissa.lectio.app

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import io.github.benidrissa.lectio.model.ThemeMode

/** True when the theme is dark. "Système" follows the phone; the sepia theme is a light one. */
internal fun ThemeMode.isDark(systemDark: Boolean): Boolean =
    when (this) {
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT, ThemeMode.SEPIA -> false
    }

internal fun Context.isSystemDark(): Boolean =
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

/**
 * Edge to edge, with the icons of the status and navigation bars drawn for the theme of the app (not the phone's): dark icons on a
 * light or sepia page, light icons on a dark one. The scrims are the ones of the Android guidelines: they only show behind the three
 * buttons of the old navigation bar, and keep the buttons visible on whatever colour the screen has under them.
 */
internal fun ComponentActivity.applySystemBars(dark: Boolean) {
    val lightScrim = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
    val darkScrim = Color.argb(0x80, 0x1B, 0x1B, 0x1B)
    enableEdgeToEdge(
        statusBarStyle = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        navigationBarStyle = if (dark) SystemBarStyle.dark(darkScrim) else SystemBarStyle.light(lightScrim, darkScrim),
    )
}

internal fun Context.findActivity(): ComponentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        current = current.baseContext
    }
    return null
}

/** Redraws the system bars whenever the theme changes, live. Does nothing outside an activity (previews, tests of a single screen). */
@Composable
internal fun SystemBarsEffect(mode: ThemeMode) {
    val dark = mode.isDark(isSystemInDarkTheme())
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity, dark) {
        activity?.applySystemBars(dark)
        onDispose {}
    }
}

/**
 * The theme of the last run, kept apart from the settings so that the first frame can be drawn in the right colours without waiting
 * for the settings file: a person who chose the dark theme never sees a white flash.
 */
internal object ThemeCache {
    private const val PREFS = "lectio_app"
    private const val KEY_THEME = "theme"

    fun read(context: Context): ThemeMode =
        runCatching {
            ThemeMode.valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_THEME, null) ?: ThemeMode.SYSTEM.name)
        }.getOrDefault(ThemeMode.SYSTEM)

    fun write(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_THEME, mode.name).apply()
    }
}
