package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.Passage

/** Passages of one block that overlap are one fact. */
object FactIndex {
    /**
     * The passages with those that overlap made one (start before the running end of the previous one, or the same start), sorted
     * by block then start. Stretches that only touch (end equal to the next start) stay apart.
     */
    fun merge(passages: List<Passage>): List<Passage> {
        val out = ArrayList<Passage>()
        for (p in passages.sortedWith(compareBy({ it.block }, { it.start }, { it.end }))) {
            val last = out.lastOrNull()
            if (last != null && last.block == p.block && (p.start < last.end || p.start == last.start)) {
                out[out.size - 1] = Passage(last.block, last.start, maxOf(last.end, p.end))
            } else {
                out.add(p)
            }
        }
        return out
    }

    /** A stable text id for the fact of [passage] in the document [documentId]: the same input always gives the same id. */
    fun id(documentId: String, passage: Passage): FactId = FactId("$documentId#${passage.block}:${passage.start}-${passage.end}")
}
