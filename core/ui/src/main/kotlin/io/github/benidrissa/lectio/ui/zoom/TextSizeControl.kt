package io.github.benidrissa.lectio.ui.zoom

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.R
import kotlin.math.roundToInt

/** Test tags of the parts of [TextSizeControl], for the screens that embed it and for their tests. */
object TextSizeControlTags {
    const val ROOT = "text_size"
    const val VALUE = "text_size_value"
    const val SMALLER = "text_size_smaller"
    const val LARGER = "text_size_larger"
    const val SLIDER = "text_size_slider"
    const val RESET = "text_size_reset"
    const val HINT = "text_size_hint"
}

/**
 * The text-size control, one for the reader's display sheet and for the settings page: a label and the percentage, a "-" and a "+"
 * button (48 dp), a slider over the stops of [TextZoom.STOPS], a way back to the normal size and a line of hint.
 *
 * The buttons are the single-finger alternative to pinching, so they never go away. [scale] is any value of the contract (a pinch
 * may leave 1.35 or 1.4); [onScale] gets the new value, always a stop. [onReset] is the normal size. In the reader these call the
 * controller (`setScale`, `reset`) so that the passage being read stays in place.
 *
 * Pass [hint] as null to leave the line out.
 */
@Composable
fun TextSizeControl(
    scale: Float,
    onScale: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = stringResource(R.string.ui_zoom_hint),
) {
    val value = TextZoom.clamp(scale)
    val percentText = stringResource(R.string.ui_zoom_percent, TextZoom.percent(value))
    val title = stringResource(R.string.ui_zoom_title)
    val stops = TextZoom.STOPS
    Column(modifier.fillMaxWidth().testTag(TextSizeControlTags.ROOT), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            Text(
                text = percentText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(TextSizeControlTags.VALUE),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onScale(TextZoom.stepDown(value)) },
                enabled = value > TextZoom.MIN,
                modifier = Modifier.size(48.dp).testTag(TextSizeControlTags.SMALLER),
            ) {
                Icon(Icons.Filled.TextDecrease, contentDescription = stringResource(R.string.ui_zoom_smaller))
            }
            Slider(
                value = TextZoom.nearestStop(value).toFloat(),
                onValueChange = { position ->
                    val index = position.roundToInt().coerceIn(0, stops.lastIndex)
                    if (stops[index] != value) onScale(stops[index])
                },
                valueRange = 0f..stops.lastIndex.toFloat(),
                steps = stops.size - 2,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(TextSizeControlTags.SLIDER)
                        .semantics {
                            contentDescription = title
                            stateDescription = percentText
                        },
            )
            IconButton(
                onClick = { onScale(TextZoom.stepUp(value)) },
                enabled = value < TextZoom.MAX,
                modifier = Modifier.size(48.dp).testTag(TextSizeControlTags.LARGER),
            ) {
                Icon(Icons.Filled.TextIncrease, contentDescription = stringResource(R.string.ui_zoom_larger))
            }
        }
        TextButton(
            onClick = onReset,
            enabled = value != TextZoom.DEFAULT,
            // No side padding, so that the words line up with the label above; the button is still wide and 48 dp high.
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag(TextSizeControlTags.RESET),
        ) {
            Text(stringResource(R.string.ui_zoom_reset))
        }
        if (!hint.isNullOrBlank()) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(TextSizeControlTags.HINT),
            )
        }
    }
}
