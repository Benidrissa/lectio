package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.CropPortrait
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.ImportContacts
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.StayCurrentLandscape
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TwoPages
import io.github.benidrissa.lectio.ui.VisualDropdown
import io.github.benidrissa.lectio.ui.VisualOption
import io.github.benidrissa.lectio.ui.zoom.TextSizeControl
import io.github.benidrissa.lectio.ui.zoom.TextZoom

internal const val ThemeDropdownTag = "display-theme"
internal const val FontScaleTag = "display-font-scale"
internal const val TextSizePhoneNoteTag = "display-text-size-phone"
internal const val LineSpacingTag = "display-line-spacing"
internal const val FontDropdownTag = "display-font"
internal const val JustifyTag = "display-justify"
internal const val PagedDropdownTag = "display-paged"
internal const val TwoPagesDropdownTag = "display-two-pages"
internal const val KeepScreenOnTag = "display-keep-on"
internal const val SampleTag = "display-sample"
internal const val WordsPerMinuteTag = "display-wpm"

/** The reader's body text at a text size of 1.0, in sp: the sample scales from it. */
private const val BASE_TEXT_SP = 16f

@Composable
internal fun themeName(mode: ThemeMode): String =
    stringResource(
        when (mode) {
            ThemeMode.SYSTEM -> R.string.settings_theme_system
            ThemeMode.LIGHT -> R.string.settings_theme_light
            ThemeMode.DARK -> R.string.settings_theme_dark
            ThemeMode.SEPIA -> R.string.settings_theme_sepia
        },
    )

@Composable
internal fun DisplayPage(onBack: (() -> Unit)?) {
    val viewModel = settingsViewModel()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    DisplayContent(settings = settings, onChange = viewModel::update, onBack = onBack)
}

@Composable
internal fun DisplayContent(settings: AppSettings?, onChange: ((AppSettings) -> AppSettings) -> Unit, onBack: (() -> Unit)?) {
    PageScaffold(SettingsPage.DISPLAY, stringResource(R.string.settings_display_title), onBack) {
        if (settings == null) return@PageScaffold
        val reader = settings.reader
        val edit: (ReaderSettings.() -> ReaderSettings) -> Unit = { change -> onChange { it.copy(reader = it.reader.change()) } }

        VisualDropdown(
            label = stringResource(R.string.settings_display_theme),
            options = themeOptions(),
            selected = settings.theme,
            onSelect = { theme -> onChange { it.copy(theme = theme) } },
            modifier = Modifier.testTag(ThemeDropdownTag),
        )

        SectionHeading(stringResource(R.string.settings_display_reader))

        // The line-spacing slider moves a local value while the finger is down: the sample follows at once, the choice is saved on release.
        var spacing by remember(reader.lineSpacing) { mutableFloatStateOf(reader.lineSpacing) }

        SettingsCard {
            TextSizeControl(
                scale = reader.fontScale,
                onScale = { value -> edit { copy(fontScale = TextZoom.clamp(value)) } },
                onReset = { edit { copy(fontScale = TextZoom.DEFAULT) } },
                hint = null,
                modifier = Modifier.testTag(FontScaleTag),
            )
            Text(
                stringResource(R.string.settings_display_text_size_phone),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TextSizePhoneNoteTag),
            )
            LabeledSlider(
                label = stringResource(R.string.settings_display_line_spacing),
                valueText = frenchDecimal(roundToTenth(spacing)),
                value = spacing,
                onValueChange = { spacing = it },
                onValueChangeFinished = { edit { copy(lineSpacing = roundToTenth(spacing).coerceIn(LINE_SPACING_MIN, LINE_SPACING_MAX)) } },
                valueRange = LINE_SPACING_MIN..LINE_SPACING_MAX,
                steps = sliderSteps(LINE_SPACING_MIN, LINE_SPACING_MAX, 0.1f),
                modifier = Modifier.testTag(LineSpacingTag),
            )
        }

        ReaderSample(reader = reader, scale = reader.fontScale, spacing = spacing)

        VisualDropdown(
            label = stringResource(R.string.settings_display_font),
            options = fontOptions(),
            selected = reader.font,
            onSelect = { font -> edit { copy(font = font) } },
            modifier = Modifier.testTag(FontDropdownTag),
        )
        VisualDropdown(
            label = stringResource(R.string.settings_display_paged),
            options = pagedOptions(),
            selected = reader.paged,
            onSelect = { paged -> edit { copy(paged = paged) } },
            modifier = Modifier.testTag(PagedDropdownTag),
        )
        VisualDropdown(
            label = stringResource(R.string.settings_display_two_pages),
            options = twoPagesOptions(),
            selected = reader.twoPages,
            onSelect = { choice -> edit { copy(twoPages = choice) } },
            modifier = Modifier.testTag(TwoPagesDropdownTag),
        )
        if (!reader.paged) {
            Text(
                stringResource(R.string.settings_two_pages_needs_pages),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SettingsCard {
            SwitchRow(
                title = stringResource(R.string.settings_display_justify),
                supporting = stringResource(R.string.settings_display_justify_help),
                checked = reader.justify,
                onCheckedChange = { on -> edit { copy(justify = on) } },
                modifier = Modifier.testTag(JustifyTag),
            )
            SwitchRow(
                title = stringResource(R.string.settings_display_keep_on),
                supporting = stringResource(R.string.settings_display_keep_on_help),
                checked = reader.keepScreenOn,
                onCheckedChange = { on -> edit { copy(keepScreenOn = on) } },
                modifier = Modifier.testTag(KeepScreenOnTag),
            )
        }

        SectionHeading(stringResource(R.string.settings_display_wpm_title))
        var wpm by remember(settings.wordsPerMinute) {
            mutableFloatStateOf(settings.wordsPerMinute.toFloat().coerceIn(WORDS_PER_MINUTE_MIN.toFloat(), WORDS_PER_MINUTE_MAX.toFloat()))
        }
        SettingsCard {
            LabeledSlider(
                label = stringResource(R.string.settings_display_wpm),
                valueText = stringResource(R.string.settings_display_wpm_value, roundWordsPerMinute(wpm)),
                value = wpm,
                onValueChange = { wpm = it },
                onValueChangeFinished = { onChange { it.copy(wordsPerMinute = roundWordsPerMinute(wpm)) } },
                valueRange = WORDS_PER_MINUTE_MIN.toFloat()..WORDS_PER_MINUTE_MAX.toFloat(),
                steps = (WORDS_PER_MINUTE_MAX - WORDS_PER_MINUTE_MIN) / WORDS_PER_MINUTE_STEP - 1,
                modifier = Modifier.testTag(WordsPerMinuteTag),
            )
            Text(
                stringResource(R.string.settings_display_wpm_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ReaderSample(reader: ReaderSettings, scale: Float, spacing: Float) {
    SettingsCard {
        Text(
            stringResource(R.string.settings_display_sample_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val size = BASE_TEXT_SP * scale
        Text(
            text = stringResource(R.string.settings_display_sample),
            style =
                MaterialTheme.typography.bodyLarge.copy(
                    fontSize = size.sp,
                    lineHeight = (size * roundToTenth(spacing)).sp,
                    fontFamily = if (reader.font == ReaderFont.SERIF) FontFamily.Serif else FontFamily.SansSerif,
                    textAlign = if (reader.justify) TextAlign.Justify else TextAlign.Start,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().testTag(SampleTag),
        )
    }
}

@Composable
private fun themeOptions(): List<VisualOption<ThemeMode>> =
    listOf(
        VisualOption(ThemeMode.SYSTEM, Icons.Outlined.BrightnessAuto, stringResource(R.string.settings_theme_system), stringResource(R.string.settings_theme_system_description)),
        VisualOption(ThemeMode.LIGHT, Icons.Outlined.LightMode, stringResource(R.string.settings_theme_light), stringResource(R.string.settings_theme_light_description)),
        VisualOption(ThemeMode.DARK, Icons.Outlined.DarkMode, stringResource(R.string.settings_theme_dark), stringResource(R.string.settings_theme_dark_description)),
        VisualOption(ThemeMode.SEPIA, Icons.Outlined.AutoStories, stringResource(R.string.settings_theme_sepia), stringResource(R.string.settings_theme_sepia_description)),
    )

@Composable
private fun fontOptions(): List<VisualOption<ReaderFont>> =
    listOf(
        VisualOption(ReaderFont.SERIF, Icons.Outlined.AutoStories, stringResource(R.string.settings_font_serif), stringResource(R.string.settings_font_serif_description)),
        VisualOption(ReaderFont.SANS, Icons.Outlined.TextFields, stringResource(R.string.settings_font_sans), stringResource(R.string.settings_font_sans_description)),
    )

@Composable
private fun pagedOptions(): List<VisualOption<Boolean>> =
    listOf(
        VisualOption(false, Icons.Outlined.Swipe, stringResource(R.string.settings_paged_scroll), stringResource(R.string.settings_paged_scroll_description)),
        VisualOption(true, Icons.Outlined.ViewCarousel, stringResource(R.string.settings_paged_pages), stringResource(R.string.settings_paged_pages_description)),
    )

@Composable
private fun twoPagesOptions(): List<VisualOption<TwoPages>> =
    listOf(
        VisualOption(TwoPages.AUTO, Icons.Outlined.ImportContacts, stringResource(R.string.settings_two_pages_auto), stringResource(R.string.settings_two_pages_auto_description)),
        VisualOption(TwoPages.LANDSCAPE, Icons.Outlined.StayCurrentLandscape, stringResource(R.string.settings_two_pages_landscape), stringResource(R.string.settings_two_pages_landscape_description)),
        VisualOption(TwoPages.NEVER, Icons.Outlined.CropPortrait, stringResource(R.string.settings_two_pages_never), stringResource(R.string.settings_two_pages_never_description)),
    )
