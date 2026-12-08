package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind

/** Makes the item of one kind out of a fact, or null when the fact cannot be asked in that form. */
fun interface ItemFactory {
    fun make(snapshot: FactSnapshot, freshness: Freshness, now: Long, seed: Long): FeedItem?
}

/** The forms a fact can be asked in. */
object ItemFactories {
    // One line per kind: CARD (the question of the fact) and CLOZE (its sentence with a blank).
    private val factories: Map<ItemKind, ItemFactory> =
        mapOf(
            ItemKind.CARD to CardFactory,
            ItemKind.CLOZE to ClozeFactory,
        )

    /** The item of [kind] for the fact, or null when that kind is not registered or the fact cannot be asked that way. */
    fun make(snapshot: FactSnapshot, kind: ItemKind, freshness: Freshness, now: Long, seed: Long): FeedItem? =
        factories[kind]?.make(snapshot, freshness, now, seed)
}
