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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalLectioColors
import io.github.benidrissa.lectio.ui.zoom.TextZoom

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

    /**
     * The style a block of this kind is drawn with. The one place that says it: the screen and the zoom's style resolver both ask
     * here, so that the anchor of a pinch is planned with the style the block really gets.
     */
    fun of(block: Block): TextStyle =
        when (block.kind) {
            BlockKind.HEADING -> heading(block.level)
            BlockKind.PARAGRAPH, BlockKind.LIST_ITEM -> body
            BlockKind.QUOTE -> quote
            BlockKind.CAPTION -> caption
            BlockKind.FOOTNOTE, BlockKind.REFERENCE -> small
            BlockKind.FORMULA -> formula
            BlockKind.CODE -> code
            BlockKind.TABLE, BlockKind.IMAGE -> body
        }
}

/** Space the running text keeps on each side of the column, in dp (the block's own padding). */
internal const val TEXT_SIDE_PADDING_DP = 16f

/** The reading column has always been at most this wide; it only grows beyond it when the text does (see [readingColumnDp]). */
internal const val BASE_COLUMN_DP = 720f

/**
 * The reading column on a screen [screenWidthDp] wide when the body is [bodyDp] tall: the 720 dp it always had, or 34 ems of the body
 * when that is more (so that a zoomed text keeps a comfortable measure), and never more than the screen.
 */
internal fun readingColumnDp(screenWidthDp: Float, bodyDp: Float): Float = minOf(screenWidthDp, maxOf(BASE_COLUMN_DP, TextZoom.maxColumnDp(bodyDp)))

/** Characters on a line of the body when the width is not known: plenty, so that nothing is changed from what the person asked. */
private const val ROOMY = 1000f

/**
 * [screenWidthDp] and [density] let the style adapt to the line length at the size chosen (justification and hyphenation are decided
 * by the number of characters per line, so that a narrow column at 400 % does not open gaps between words). Without them the style
 * is what the settings say. Every style gets `hyphens` and `lineBreak` explicitly: an unspecified value would be
 * inherited, on merge, from the size the text had before.
 */
internal fun buildReaderStyle(
    settings: ReaderSettings,
    language: String,
    screenWidthDp: Float? = null,
    density: Density? = null,
): ReaderStyle {
    val scale = settings.fontScale.let { if (it.isNaN()) 1f else it }.coerceIn(ReaderSettings.MIN_FONT_SCALE, ReaderSettings.MAX_FONT_SCALE)
    val spacing = settings.lineSpacing.coerceIn(1.2f, 2f)
    val baseFamily = if (settings.font == ReaderFont.SERIF) FontFamily.Serif else FontFamily.SansSerif
    val locale = if (language.length in 2..3 && language.all { it.isLetter() } && language != "und") LocaleList(language) else LocaleList.current

    val charsPerLine =
        if (screenWidthDp == null || density == null) {
            ROOMY
        } else {
            val bodyDp = with(density) { (BASE_TEXT_SP * scale).sp.toDp().value }
            val columnDp = readingColumnDp(screenWidthDp, bodyDp) - 2 * TEXT_SIDE_PADDING_DP
            TextZoom.charsPerLine(columnDp, bodyDp)
        }
    val justified = TextZoom.justifyAllowed(settings.justify, charsPerLine)
    val hyphenated = TextZoom.hyphenate(justified, charsPerLine)

    fun make(
        sizeFactor: Float,
        family: FontFamily = baseFamily,
        weight: FontWeight? = null,
        style: FontStyle? = null,
        align: TextAlign = TextAlign.Start,
        spacingFactor: Float = spacing,
        hyphens: Hyphens = if (hyphenated) Hyphens.Auto else Hyphens.None,
        lineBreak: LineBreak = LineBreak.Simple,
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
            hyphens = hyphens,
            lineBreak = lineBreak,
        )
    }

    val body = make(1f, align = if (justified) TextAlign.Justify else TextAlign.Start, lineBreak = if (justified) LineBreak.Paragraph else LineBreak.Simple)
    // A heading keeps a share of its excess over the body that shrinks with the zoom, so that a word of a title still fits a narrow column.
    val headings =
        listOf(1.55f, 1.35f, 1.2f, 1.1f, 1.05f, 1f).map { factor ->
            make(
                TextZoom.headingFactor(factor, scale),
                weight = FontWeight.Bold,
                spacingFactor = 1.3f,
                hyphens = if (scale >= HEADING_HYPHENS_FROM) Hyphens.Auto else Hyphens.None,
                lineBreak = LineBreak.Heading,
            )
        }
    return ReaderStyle(
        body = body,
        quote = body.copy(fontStyle = FontStyle.Italic),
        caption = make(0.88f, style = FontStyle.Italic, spacingFactor = 1.4f),
        small = make(0.82f, spacingFactor = 1.4f),
        // Code, formulas and tables are laid out as they are: indentation is meaning, and they scroll sideways rather than break.
        code = make(0.85f, family = FontFamily.Monospace, spacingFactor = 1.4f, hyphens = Hyphens.None),
        formula = make(1.05f, family = FontFamily.Serif, style = FontStyle.Italic, align = TextAlign.Center, spacingFactor = 1.5f, hyphens = Hyphens.None),
        table = make(0.85f, family = FontFamily.SansSerif, spacingFactor = 1.35f),
        headings = headings,
    )
}

/** From this zoom a heading may be hyphenated: a long word of a title would otherwise break at any letter. */
private const val HEADING_HYPHENS_FROM = 1.5f

@Composable
internal fun rememberReaderStyle(settings: ReaderSettings, language: String, screenWidthDp: Float? = null, density: Density? = null): ReaderStyle =
    remember(settings.fontScale, settings.lineSpacing, settings.font, settings.justify, language, screenWidthDp, density) {
        buildReaderStyle(settings, language, screenWidthDp, density)
    }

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
