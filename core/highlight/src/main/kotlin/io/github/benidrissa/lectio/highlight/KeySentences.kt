package io.github.benidrissa.lectio.highlight

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.CloudModels
import io.github.benidrissa.lectio.model.CloudPricing
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.KeyPick
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.countWords
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.model.keyTextMark
import io.github.benidrissa.lectio.model.sentence

/** What keeps one request small. A phone or a tablet shows far less at once: these are a safety, not a setting. */
data class KeyLimits(val maxBlocks: Int = 40, val maxChars: Int = 12_000)

/**
 * What one request would send: the paragraphs of the screen in which there is a sentence to choose, in the order of the text. It is
 * worked out before anything leaves the phone, so that the person can be told how much goes.
 */
class KeyPlan internal constructor(
    /** The blocks asked about. */
    val blocks: List<Int>,
    /** The words of their text. */
    val words: Int,
    /** True when the screen held more than one request takes: [blocks] is its beginning. */
    val cut: Boolean,
    /** The stretch of the document the plan was made on: the headings in it are given to the model as context. */
    internal val from: Int,
    internal val to: Int,
) {
    val isEmpty: Boolean get() = blocks.isEmpty()
}

/** What the model chose, and what the request used. */
class KeyOutcome(
    /** For each block the model answered about: the sentences to put forward (indices in the block, the main one first, two at most). */
    val picks: Map<Int, List<Int>>,
    /** The blocks that were sent, answered or not. */
    val asked: List<Int>,
    val engine: AiEngineKind,
    /** The model that answered, as the service names it. */
    val model: String,
    /** Null when the service did not say. */
    val usage: LlmUsage?,
    /** US dollars, from [usage] and the app's price table; null without [usage]. */
    val costUsd: Double?,
) {
    /** The blocks in which the choice is not simply the first sentence: what the person would see change. */
    val moved: Int get() = picks.values.count { it != FIRST_ONLY }

    private companion object {
        val FIRST_ONLY = listOf(0)
    }
}

/** What is still true, for a document as it is now, of the choices kept with it. */
class KeyRestored(
    /** The sentences to put forward, by block. */
    val picks: Map<Int, List<Int>>,
    /** The blocks that were sent and need not be again: those of [picks], and those the model gave no usable answer for. */
    val asked: Set<Int>,
)

/**
 * The sentences to put forward in skim mode, chosen by a model instead of always taking the first of each paragraph.
 *
 * The model is shown the paragraphs with their sentences numbered and answers with numbers only: it writes no text, so nothing it
 * says can be shown in place of the document, and a wrong answer costs one badly chosen sentence. Only the cloud model answers, with
 * the person's key and agreement. This class sends nothing by itself: its caller decides when ([plan] for a request the person
 * asks for, [planAhead] for the one the reader makes as the reading advances).
 */
class KeySentences(private val llm: LlmClient, val limits: KeyLimits = KeyLimits()) {
    /** True when a model can answer now. */
    suspend fun ready(): Boolean = llm.ready(ROUTE) == AiEngineKind.CLOUD

    /**
     * What a request on the blocks [first] to [last] (the screen) would send. A paragraph is asked about when the skim mode shows only
     * its first sentence ([skeleton]) and it has at least two sentences; [skip] holds the blocks that need no answer (already asked, or
     * shown in full for another reason).
     */
    fun plan(content: DocumentContent, skeleton: Skeleton, first: Int, last: Int, skip: Set<Int> = emptySet()): KeyPlan {
        val blocks = content.blocks
        if (blocks.isEmpty()) return KeyPlan(emptyList(), 0, false, 0, 0)
        val from = minOf(first, last).coerceIn(0, blocks.lastIndex)
        val to = maxOf(first, last).coerceIn(0, blocks.lastIndex)
        val chosen = ArrayList<Int>()
        var chars = 0
        var words = 0
        var cut = false
        for (i in from..to) {
            val block = blocks[i]
            if (block.index in skip || !eligible(block, skeleton)) continue
            if (chosen.size >= limits.maxBlocks || (chosen.isNotEmpty() && chars + block.text.length > limits.maxChars)) {
                cut = true
                break
            }
            chosen.add(i)
            chars += block.text.length
            words += countWords(block.text)
        }
        return KeyPlan(chosen.map { blocks[it].index }, words, cut, from, to)
    }

    /**
     * What a request made without the person asking would send, while they read the blocks [first] to [last]. Nothing as long as the
     * screen and the screen after it have been asked about; otherwise what is missing from the screen to two screens ahead. So a
     * reader going forward finds the next page ready, a request carries about a screen of text (each one pays for its instructions
     * again, whatever it carries), and what is sent stays close to what is read: never a chapter, never the document. [limits] holds
     * as for any request.
     */
    fun planAhead(content: DocumentContent, skeleton: Skeleton, first: Int, last: Int, skip: Set<Int> = emptySet()): KeyPlan {
        val from = minOf(first, last)
        val to = maxOf(first, last)
        val screen = (to - from + 1).coerceIn(MIN_SCREEN_BLOCKS, MAX_SCREEN_BLOCKS)
        val near = plan(content, skeleton, from, to + screen, skip)
        return if (near.isEmpty) near else plan(content, skeleton, from, to + 2 * screen, skip)
    }

    /** What to keep of a request's answer: every paragraph sent, with what the model chose in it (nothing, when it gave no usable answer). */
    fun keep(content: DocumentContent, outcome: KeyOutcome): Map<Int, KeyPick> = kept(content, outcome.asked, outcome.picks, outcome.model)

    /**
     * What to keep of a request the service billed without giving a usable answer (cut short, declined, empty): every paragraph of
     * [plan], with nothing chosen. They were sent and paid for; sending them again would most often buy the same failure.
     */
    fun keepUnanswered(content: DocumentContent, plan: KeyPlan): Map<Int, KeyPick> = kept(content, plan.blocks, emptyMap(), "")

    private fun kept(content: DocumentContent, asked: List<Int>, picks: Map<Int, List<Int>>, model: String): Map<Int, KeyPick> {
        val byIndex = content.blocks.associateBy { it.index }
        return asked.mapNotNull { index ->
            val block = byIndex[index] ?: return@mapNotNull null
            index to KeyPick(picks[index].orEmpty(), keyTextMark(block.text), model)
        }.toMap()
    }

    /**
     * What [kept] still says about [content]. A choice is believed only for a block that exists, whose text is the one that was sent
     * and whose sentences exist: the file may come from a backup, or the document may have been imported again since.
     */
    fun restore(content: DocumentContent, kept: Map<Int, KeyPick>): KeyRestored {
        if (kept.isEmpty()) return KeyRestored(emptyMap(), emptySet())
        val byIndex = content.blocks.associateBy { it.index }
        val picks = HashMap<Int, List<Int>>()
        val asked = HashSet<Int>()
        for ((index, pick) in kept) {
            val block = byIndex[index] ?: continue
            if (keyTextMark(block.text) != pick.text) continue
            asked.add(index)
            val sentences = pick.sentences.filter { readable(block, it) }.distinct().take(MAX_PICKED)
            if (sentences.isNotEmpty()) picks[index] = sentences
        }
        return KeyRestored(picks, asked)
    }

    /** Asks [model] to choose in the paragraphs of [plan]. Throws [LlmException] when no model answers; see [billed]. */
    suspend fun ask(content: DocumentContent, plan: KeyPlan, model: CloudModel = CloudModel.MAIN): KeyOutcome {
        require(!plan.isEmpty) { "Nothing to ask." }
        val reply =
            llm.complete(
                LlmRequest(
                    system = KeyPrompts.SYSTEM,
                    prompt = KeyWire.render(content, plan),
                    maxOutputTokens = MAX_OUTPUT_TOKENS,
                    route = ROUTE,
                    effort = LlmEffort.LOW,
                    cloudModel = model,
                ),
            )
        return KeyOutcome(
            picks = KeyWire.parse(reply.text, content, plan),
            asked = plan.blocks,
            engine = reply.engine,
            model = reply.model,
            usage = reply.usage,
            costUsd = reply.usage?.let { CloudPricing.usd(it, reply.model) },
        )
    }

    /**
     * What a request that failed still cost: the service bills an answer it declined, cut short or left empty. Null when it billed
     * nothing, or did not say. A request the main model declined was run again on the dearer one, and is priced as such.
     */
    fun billed(failure: LlmException, model: CloudModel): Double? {
        val usage = failure.usage ?: return null
        val name =
            when {
                model == CloudModel.SMALL -> SMALL_MODEL
                failure.detail == LlmDetail.REFUSED -> FALLBACK_MODEL
                else -> MAIN_MODEL
            }
        return CloudPricing.usd(usage, name)
    }

    companion object {
        /**
         * The requests made without the person asking stop each time a document's choices have cost this many US dollars more, and
         * wait for the person to say to carry on. With the main model that is some forty screens of a textbook; with the small one it
         * is never reached in practice.
         */
        const val PAUSE_STEP_USD: Double = 1.0
        private const val EPSILON = 1e-9

        /** The amount at which the automatic requests next pause, [acceptedUsd] being what was spent when the person last said to carry on. */
        fun pauseAt(acceptedUsd: Double): Double = (Math.floor(acceptedUsd.coerceAtLeast(0.0) / PAUSE_STEP_USD + EPSILON) + 1) * PAUSE_STEP_USD

        fun mustPause(spentUsd: Double, acceptedUsd: Double): Boolean = spentUsd + EPSILON >= pauseAt(acceptedUsd)

        // A screen is counted in blocks. A phone held upright shows a handful; a page of two columns, thirty or so.
        private const val MIN_SCREEN_BLOCKS = 4
        private const val MAX_SCREEN_BLOCKS = 30

        /** Sentences put forward in one paragraph, at most. */
        internal const val MAX_PICKED = 2

        internal val ROUTE = LlmRoute.CLOUD

        /**
         * The answer is a few characters a paragraph, but the cloud model's thinking shares this budget, and a request made ahead of
         * the reading carries up to three screens. An answer cut short is billed and gives nothing: the ceiling is set well above what
         * a request should use. Only what is used is paid for.
         */
        internal const val MAX_OUTPUT_TOKENS = 4096

        // The names the service and the price table know the cloud's models by.
        internal const val MAIN_MODEL = CloudModels.MAIN
        internal const val SMALL_MODEL = CloudModels.SMALL
        internal const val FALLBACK_MODEL = CloudModels.REFUSAL_FALLBACK

        /** A paragraph of running text of which the skim mode shows the first sentence only, with a choice to make. */
        internal fun eligible(block: Block, skeleton: Skeleton): Boolean =
            block.isProse && skeleton.level(block.index) == SkimLevel.FIRST_SENTENCE && (0 until block.sentenceStarts.size).count { readable(block, it) } >= 2

        /** A sentence with something to read in it: the segmentation of a PDF can leave one made of signs only. */
        internal fun readable(block: Block, sentence: Int): Boolean =
            sentence in block.sentenceStarts.indices && block.sentence(sentence).any { it.isLetterOrDigit() }
    }
}
