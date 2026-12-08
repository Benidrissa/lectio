package io.github.benidrissa.lectio.feature.feed

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

/**
 * The sentence with a blank. The page already shows the sentence as its title, so this face adds one short line of instruction
 * above the usual asking body (field, bet buttons, hint and small buttons).
 */
internal object ClozeItemFace : ItemFace {
    @Composable
    override fun Ask(card: FluxCard, state: FluxState, vm: FluxViewModel) {
        Text(
            text = stringResource(R.string.flux_cloze_instruction),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag(ClozeInstructionTag),
        )
        AskingBody(card, state, vm)
    }
}
