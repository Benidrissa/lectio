package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.SpeechAnswer
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.SpeechSource
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.model.sentence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** The choice that changes nothing: the first sentence alone is what the skim puts forward anyway. */
private val FIRST_ONLY = listOf(0)

/**
 * The sentences of [block] that the skim puts forward in place of the first one, from what an AI chose for it ([picks], indices in
 * the block): only sentences the block has, and nothing when the choice is the first sentence alone. One rule for the screen, which
 * draws them, and for the voice, which says them.
 */
internal fun chosenSentences(block: Block, picks: List<Int>?): List<Int> {
    if (picks == null || !block.isProse) return emptyList()
    val valid = picks.filter { it in block.sentenceStarts.indices && !spokenRange(block, it).collapsed }
    return if (valid == FIRST_ONLY) emptyList() else valid
}

/**
 * What the skim puts forward now, for the voice. The reader writes [drawn] (the sentences an AI chose, by block, as the text draws
 * them) each time it changes; the voice reads it when it prepares a paragraph, which may be after the reader's screen is gone: it
 * then keeps what was drawn last.
 */
internal class SkimPicks(private val skeleton: Skeleton) {
    @Volatile
    var drawn: Map<Int, List<Int>> = emptyMap()

    /**
     * The sentences of [block] to say in place of its first one, in the order of the text. Empty when the first sentence is the one
     * put forward, and for a block of which the skim does not keep the first sentence only.
     */
    fun of(block: Block): List<Int> =
        if (skeleton.level(block.index) != SkimLevel.FIRST_SENTENCE) emptyList() else chosenSentences(block, drawn[block.index]).sorted()
}

/**
 * What the voice of the skim says when an AI chooses the sentences to put forward: in a paragraph of which the skim keeps one
 * sentence, the request holds the first, and this gives the chosen ones in its place, as they stand on screen when the paragraph
 * is prepared. Everything else is said as the request holds it.
 *
 * It keeps nothing of the screen but [picks], so the player can hold it after the reader is closed.
 */
internal class SkimSpeech(
    private val content: DocumentContent,
    private val language: String,
    private val dictionary: List<PronunciationEntry>,
    private val coach: Coach,
    private val picks: SkimPicks,
    private val compute: CoroutineDispatcher,
) : SpeechSource {
    override val translates: Boolean get() = false

    private var preparedBlock = -1
    private var prepared: List<SpeechItem> = emptyList()

    override suspend fun textFor(index: Int, item: SpeechItem): SpeechAnswer {
        if (item.kind != SpeechKind.TEXT) return SpeechAnswer.AsIs
        val block = content.blocks.getOrNull(item.block) ?: return SpeechAnswer.AsIs
        val chosen = picks.of(block)
        if (chosen.isEmpty()) return SpeechAnswer.AsIs
        return try {
            // The sentences of the block are cleaned for the voice as any text is; once for the block.
            if (preparedBlock != block.index) {
                prepared = withContext(compute) { coach.speech(DocumentContent(listOf(block), content.sections), language, false, dictionary, 0) }
                preparedBlock = block.index
            }
            val said = chosen.filter { k -> prepared.any { it.sentence == k } }
            if (said.isEmpty()) return SpeechAnswer.AsIs
            SpeechAnswer.Say(
                spoken = said.joinToString(" ") { k -> prepared.first { it.sentence == k }.text },
                shown = said.joinToString(" ") { block.sentence(it) },
                sentence = said.first(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The first sentence is better than silence.
            SpeechAnswer.AsIs
        }
    }
}
