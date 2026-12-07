package io.github.benidrissa.lectio.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode

/** Everything the screens need. Provided once by the app; tests provide `FakeGraph`. */
val LocalGraph = staticCompositionLocalOf<LectioGraph> { error("LocalGraph is not provided") }

/** Colours with a meaning of their own, the same in every theme: evidence levels, found and missed ideas, the spoken sentence. */
@Immutable
data class LectioColors(
    val evidenceHigh: Color,
    val evidenceModerate: Color,
    val evidenceLimited: Color,
    val evidenceUntested: Color,
    /** Ideas found again in a recall (green). */
    val found: Color,
    val onFound: Color,
    /** Ideas forgotten in a recall (orange). */
    val missed: Color,
    val onMissed: Color,
    /** Background of the sentence the voice is reading. */
    val spoken: Color,
    /** Background of a passage that answers a pre-question. */
    val answerPassage: Color,
    /** Text dimmed by the skim mode. */
    val dimmedText: Color,
    val isDark: Boolean,
    val isSepia: Boolean,
)

val LocalLectioColors = staticCompositionLocalOf { lightLectioColors }

private val lightScheme =
    lightColorScheme(
        primary = Color(0xFF1F5E7A),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFC5E7F8),
        onPrimaryContainer = Color(0xFF001E2B),
        secondary = Color(0xFF4E616D),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFD1E5F3),
        onSecondaryContainer = Color(0xFF0A1E28),
        tertiary = Color(0xFF7A5A1F),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFFFDEA6),
        onTertiaryContainer = Color(0xFF271900),
        background = Color(0xFFFAFCFE),
        onBackground = Color(0xFF191C1E),
        surface = Color(0xFFFAFCFE),
        onSurface = Color(0xFF191C1E),
        surfaceVariant = Color(0xFFDCE3E9),
        onSurfaceVariant = Color(0xFF40484D),
        outline = Color(0xFF70787D),
        outlineVariant = Color(0xFFC0C7CD),
        error = Color(0xFFBA1A1A),
        onError = Color.White,
    )

private val darkScheme =
    darkColorScheme(
        primary = Color(0xFF8FD0EE),
        onPrimary = Color(0xFF003547),
        primaryContainer = Color(0xFF004D66),
        onPrimaryContainer = Color(0xFFC5E7F8),
        secondary = Color(0xFFB5C9D7),
        onSecondary = Color(0xFF20333D),
        secondaryContainer = Color(0xFF364955),
        onSecondaryContainer = Color(0xFFD1E5F3),
        tertiary = Color(0xFFEBC06C),
        onTertiary = Color(0xFF412D00),
        tertiaryContainer = Color(0xFF5E4200),
        onTertiaryContainer = Color(0xFFFFDEA6),
        background = Color(0xFF111416),
        onBackground = Color(0xFFE1E3E5),
        surface = Color(0xFF111416),
        onSurface = Color(0xFFE1E3E5),
        surfaceVariant = Color(0xFF40484D),
        onSurfaceVariant = Color(0xFFC0C7CD),
        outline = Color(0xFF8A9297),
        outlineVariant = Color(0xFF40484D),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
    )

private val sepiaScheme =
    lightColorScheme(
        primary = Color(0xFF7A4F1F),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFF3D9B5),
        onPrimaryContainer = Color(0xFF2B1700),
        secondary = Color(0xFF6B5B45),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFEBDCC3),
        onSecondaryContainer = Color(0xFF241A08),
        tertiary = Color(0xFF4F6535),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFD9E7BF),
        onTertiaryContainer = Color(0xFF0F2000),
        background = Color(0xFFF7EEDC),
        onBackground = Color(0xFF2E2416),
        surface = Color(0xFFF7EEDC),
        onSurface = Color(0xFF2E2416),
        surfaceVariant = Color(0xFFE9DCC4),
        onSurfaceVariant = Color(0xFF4F4533),
        surfaceContainerLowest = Color(0xFFFCF5E6),
        surfaceContainerLow = Color(0xFFF3E9D4),
        surfaceContainer = Color(0xFFEEE3CC),
        surfaceContainerHigh = Color(0xFFE8DCC3),
        surfaceContainerHighest = Color(0xFFE2D5BA),
        outline = Color(0xFF817562),
        outlineVariant = Color(0xFFD3C5AC),
        error = Color(0xFFBA1A1A),
        onError = Color.White,
    )

private val lightLectioColors =
    LectioColors(
        evidenceHigh = Color(0xFF1B7A3E),
        evidenceModerate = Color(0xFF8A6100),
        evidenceLimited = Color(0xFFA5461A),
        evidenceUntested = Color(0xFF5F6368),
        found = Color(0xFFD3F0DB),
        onFound = Color(0xFF0B3D1E),
        missed = Color(0xFFFFE0C2),
        onMissed = Color(0xFF5A2B00),
        spoken = Color(0xFFFFF0A8),
        answerPassage = Color(0xFFD6ECFF),
        dimmedText = Color(0xFF191C1E).copy(alpha = 0.28f),
        isDark = false,
        isSepia = false,
    )

private val darkLectioColors =
    LectioColors(
        evidenceHigh = Color(0xFF7BD99A),
        evidenceModerate = Color(0xFFF0C25A),
        evidenceLimited = Color(0xFFFFAB80),
        evidenceUntested = Color(0xFFB0B5BA),
        found = Color(0xFF12452A),
        onFound = Color(0xFFCDEED6),
        missed = Color(0xFF5C3410),
        onMissed = Color(0xFFFFDDBF),
        spoken = Color(0xFF5A4D00),
        answerPassage = Color(0xFF123B5C),
        dimmedText = Color(0xFFE1E3E5).copy(alpha = 0.30f),
        isDark = true,
        isSepia = false,
    )

private val sepiaLectioColors =
    lightLectioColors.copy(
        spoken = Color(0xFFF2D98A),
        answerPassage = Color(0xFFD9E3C8),
        dimmedText = Color(0xFF2E2416).copy(alpha = 0.30f),
        isSepia = true,
    )

/**
 * The app's theme: light, dark or sepia. It wraps [content] in a themed [Surface], so text and icons always get the right colour.
 */
@Composable
fun LectioTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark =
        when (mode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.DARK -> true
            ThemeMode.LIGHT, ThemeMode.SEPIA -> false
        }
    val scheme: ColorScheme
    val colors: LectioColors
    when {
        mode == ThemeMode.SEPIA -> {
            scheme = sepiaScheme
            colors = sepiaLectioColors
        }
        dark -> {
            scheme = darkScheme
            colors = darkLectioColors
        }
        else -> {
            scheme = lightScheme
            colors = lightLectioColors
        }
    }
    CompositionLocalProvider(LocalLectioColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = Typography()) {
            Surface(modifier = Modifier, color = MaterialTheme.colorScheme.background, content = content)
        }
    }
}
