package io.github.benidrissa.lectio.feature.feed

import androidx.compose.runtime.Composable
import io.github.benidrissa.lectio.model.ItemKind

/** How one kind of challenge is asked: what sits between the question and the « Sûr » / « Pas sûr » buttons. */
internal interface ItemFace {
    @Composable
    fun Ask(card: FluxCard, state: FluxState, vm: FluxViewModel)
}

/** The plain « Fiche »: the question, a field for the answer from memory. */
private object CardItemFace : ItemFace {
    @Composable
    override fun Ask(card: FluxCard, state: FluxState, vm: FluxViewModel) = AskingBody(card, state, vm)
}

/**
 * The asking face of each kind of challenge. Only CARD exists tonight; another package adds a line for CLOZE. A kind with no face
 * is asked like a card, so a new kind never leaves a blank screen.
 */
internal val ItemFaces: Map<ItemKind, ItemFace> = mapOf(ItemKind.CARD to CardItemFace)

internal fun faceOf(kind: ItemKind): ItemFace = ItemFaces[kind] ?: CardItemFace
