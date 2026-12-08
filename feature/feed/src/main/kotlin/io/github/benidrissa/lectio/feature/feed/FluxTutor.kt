package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * What Flux hands to the tutor when the person accepts a talk about an idea that resists: where the idea is in the document
 * (its block), the question that was missed, and what the person answered (null for « Je ne sais pas »). The expected answer
 * is never part of it: the tutor has the passage, and is there to make the person find the answer, not to be told it. Flux
 * only hands it over on the touch of the button: nothing is sent anywhere before, and what the tutor does with it is the tutor's.
 */
data class FluxTutorInvite(val documentId: String, val block: Int, val question: String, val given: String?)

/** The way to the tutor, given by the app; null (no tutor in the app) leaves every proposal of a talk out of the screen. */
internal val LocalFluxTutor = staticCompositionLocalOf<((FluxTutorInvite) -> Unit)?> { null }

// Test tags of the proposal.
internal const val TutorOfferTag = "flux-tutor-offer"
internal const val TutorButtonTag = "flux-tutor-button"

internal fun inviteOf(card: FluxCard): FluxTutorInvite =
    FluxTutorInvite(
        documentId = card.item.fact.documentId,
        block = card.item.fact.passage.block,
        question = card.item.prompt,
        given = card.givenText.takeIf { it.isNotBlank() },
    )

/**
 * « Cette idée vous résiste »: the proposal of a talk with the tutor about the idea of [card]. Under the answer the question is
 * already on screen; on the recap ([withQuestion]) it is said again. Draws nothing when the app gives no way to the tutor.
 */
@Composable
internal fun TutorOffer(card: FluxCard, vm: FluxViewModel, modifier: Modifier = Modifier, withQuestion: Boolean = false) {
    val open = LocalFluxTutor.current ?: return
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth().testTag(TutorOfferTag),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Forum, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(if (withQuestion) R.string.flux_tutor_recap_title else R.string.flux_tutor_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (withQuestion) Text(card.item.prompt, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.flux_tutor_line), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(
                onClick = {
                    vm.tutorOpened(card.item.key)
                    open(inviteOf(card))
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(TutorButtonTag),
            ) { Text(stringResource(R.string.flux_tutor_button)) }
        }
    }
}
