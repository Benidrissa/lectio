package io.github.benidrissa.lectio.feature.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalLectioColors

/** Size of the running text at a text-size setting of 1.0, in sp. The system font size scales it further. */
internal const val BASE_TEXT_SP = 17f

/** The text styles of every kind of block, worked out from the person's display settings. */
internal class ReaderStyle(
    val body: TextStyle,
    val quote: TextStyle,
    val caption: TextStyle,
    val small: TextStyle,
    val code: TextStyle,
    val formula: TextStyle,
    val table: TextStyle,
    private val headings: List<TextStyle>,
) {
    fun heading(level: Int): TextStyle = headings[(level - 1).coerceIn(0, headings.lastIndex)]
}

internal fun buildReaderStyle(settings: ReaderSettings, language: String): ReaderStyle {
    val scale = settings.fontScale.coerceIn(0.8f, 2f)
    val spacing = settings.lineSpacing.coerceIn(1.2f, 2f)
    val baseFamily = if (settings.font == ReaderFont.SERIF) FontFamily.Serif else FontFamily.SansSerif
    val locale = if (language.length in 2..3 && language.all { it.isLetter() } && language != "und") LocaleList(language) else LocaleList.current

    fun make(
        sizeFactor: Float,
        family: FontFamily = baseFamily,
        weight: FontWeight? = null,
        style: FontStyle? = null,
        align: TextAlign = TextAlign.Start,
        spacingFactor: Float = spacing,
    ): TextStyle {
        val size = BASE_TEXT_SP * scale * sizeFactor
        return TextStyle(
            fontFamily = family,
            fontSize = size.sp,
            lineHeight = (size * spacingFactor).sp,
            fontWeight = weight,
            fontStyle = style,
            textAlign = align,
            localeList = locale,
        )
    }

    val justified = settings.justify
    val body =
        make(1f, align = if (justified) TextAlign.Justify else TextAlign.Start)
            .let { if (justified) it.copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph) else it }
    val headings =
        listOf(1.55f, 1.35f, 1.2f, 1.1f, 1.05f, 1f).map { factor ->
            make(factor, weight = FontWeight.Bold, spacingFactor = 1.3f).copy(lineBreak = LineBreak.Heading)
        }
    return ReaderStyle(
        body = body,
        quote = body.copy(fontStyle = FontStyle.Italic),
        caption = make(0.88f, style = FontStyle.Italic, spacingFactor = 1.4f),
        small = make(0.82f, spacingFactor = 1.4f),
        code = make(0.85f, family = FontFamily.Monospace, spacingFactor = 1.4f),
        formula = make(1.05f, family = FontFamily.Serif, style = FontStyle.Italic, align = TextAlign.Center, spacingFactor = 1.5f),
        table = make(0.85f, family = FontFamily.SansSerif, spacingFactor = 1.35f),
        headings = headings,
    )
}

@Composable
internal fun rememberReaderStyle(settings: ReaderSettings, language: String): ReaderStyle =
    remember(settings.fontScale, settings.lineSpacing, settings.font, settings.justify, language) { buildReaderStyle(settings, language) }

/** How much of the tint of a code block shows over the page (the same value as where the block is drawn). */
internal const val CODE_PANEL_ALPHA = 0.6f

/**
 * The colours laid over the text, from the current theme. The dimmed colour is raised until it reads at 3:1 against the page, the
 * colours of a listing until they read at 4.5:1 on the panel of the code block: comments are there to be read.
 */
@Composable
internal fun rememberBlockPalette(): BlockPalette {
    val colors = LocalLectioColors.current
    val scheme = MaterialTheme.colorScheme
    return remember(colors, scheme) {
        val panel = scheme.surfaceVariant.copy(alpha = CODE_PANEL_ALPHA).compositeOver(scheme.background)
        BlockPalette(
            dimmed = readableDimmed(colors.dimmedText, scheme.background),
            spoken = colors.spoken,
            answerPassage = colors.answerPassage,
            match = scheme.tertiary.copy(alpha = 0.28f),
            currentMatch = scheme.primary.copy(alpha = 0.38f),
            link = scheme.primary,
            codeBackground = scheme.surfaceVariant.copy(alpha = 0.7f),
            codeKeyword = readableOn(scheme.primary, panel, scheme.onSurface),
            codeString = readableOn(colors.evidenceHigh, panel, scheme.onSurface),
            codeComment = readableOn(scheme.outline, panel, scheme.onSurface),
            codeNumber = readableOn(scheme.tertiary, panel, scheme.onSurface),
        )
    }
}

/**
 * The reader follows the theme chosen in its display sheet. "Système" leaves the surrounding theme alone, so that the app (or a test)
 * that wraps the screen in a theme of its own keeps it.
 *
 * The content is moved between the two cases rather than rebuilt, so that choosing a theme does not throw away the scroll position
 * or the open sheet.
 */
@Composable
internal fun ReaderTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val current by rememberUpdatedState(content)
    val movable = remember { movableContentOf { current() } }
    if (mode == ThemeMode.SYSTEM) movable() else LectioTheme(mode) { movable() }
}
