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
import io.github.benidrissa.lectio.model.isProse
import io.github.benidrissa.lectio.model.keyTextMark
import io.github.benidrissa.lectio.model.sentence

/**
 * What keeps one request small: the paragraphs to choose in, and the text of the pages it carries. A page of a book is far below
 * both: these are a safety, not a setting. The text is counted as the document holds it, before the message shortens what is
 * long: the limit is an upper bound, and a request can carry a little less than it would allow.
 */
data class KeyLimits(val maxBlocks: Int = 40, val maxChars: Int = 12_000)

/**
 * What one request would send: whole pages of the document (see [KeyPages]), and in them the paragraphs in which there is a
 * sentence to choose, in the order of the text. It is worked out before anything leaves the phone, so that the person can be told
 * how much goes.
 */
class KeyPlan internal constructor(
    /** The blocks asked about. */
    val blocks: List<Int>,
    /** The words of the document the request carries: the pages whole, not only the paragraphs asked about. */
    val words: Int,
    /** True when the pages asked for held more than one request takes: [blocks] is the beginning. */
    val cut: Boolean,
    /** The message, as it would leave: the pages, with what says where they stand. */
    internal val message: String,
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
 * The model is shown a whole page, to judge each paragraph in its context, with the sentences of the paragraphs to choose in
 * numbered. It answers with numbers only: it writes no text, so nothing it says can be shown in place of the document, and a wrong
 * answer costs one badly chosen sentence. Only the cloud model answers, with the person's key and agreement. This class sends
 * nothing by itself: its caller decides when ([plan] for a request the person asks for, [planAhead] for the one the reader makes as
 * the reading advances).
 */
class KeySentences(private val llm: LlmClient, val limits: KeyLimits = KeyLimits()) {
    /** The pages of the document last worked on: a textbook has tens of thousands of blocks, and a plan is made at every page. */
    @Volatile
    private var paged: Pair<DocumentContent, List<KeyPage>>? = null

    /** True when a model can answer now. */
    suspend fun ready(): Boolean = llm.ready(ROUTE) == AiEngineKind.CLOUD

    private fun pages(content: DocumentContent): List<KeyPage> {
        paged?.let { (of, pages) -> if (of === content) return pages }
        return KeyPages.of(content, limits.maxChars).also { paged = content to it }
    }

    /**
     * What a request for the pages shown on screen (the blocks [first] to [last]) would send: those pages whole, to choose in the
     * paragraphs of which the skim mode shows only the first sentence ([skeleton]) and that have at least two. [skip] holds the
     * blocks that need no answer (already asked, or shown in full for another reason): they go as context. Empty when no page on
     * screen has a paragraph left to choose in.
     */
    fun plan(content: DocumentContent, skeleton: Skeleton, first: Int, last: Int, skip: Set<Int> = emptySet()): KeyPlan {
        val pages = pages(content)
        if (pages.isEmpty()) return NOTHING
        return run(content, skeleton, pages, KeyPages.holding(pages, minOf(first, last)), KeyPages.holding(pages, maxOf(first, last)), skip)
    }

    /**
     * What a request made without the person asking would send, while they read the blocks [first] to [last]. The pages on screen
     * first, alone, so that their answer is not kept waiting. Once they are asked about, the page after them: a reader going forward
     * finds it ready. On a screen that shows more than a page (two side by side), as much ahead as the screen holds. A page with no
     * paragraph to choose in (a figure, a table, a list) is not that next page: the one after it is. Nothing more until the reader
     * reaches a new page: what is sent stays close to what is read, never a chapter, never the document. [limits] holds as for any
     * request.
     */
    fun planAhead(content: DocumentContent, skeleton: Skeleton, first: Int, last: Int, skip: Set<Int> = emptySet()): KeyPlan {
        val pages = pages(content)
        if (pages.isEmpty()) return NOTHING
        val from = minOf(first, last)
        val to = maxOf(first, last)
        val top = KeyPages.holding(pages, from)
        val bottom = KeyPages.holding(pages, to)
        val here = run(content, skeleton, pages, top, bottom, skip)
        if (!here.isEmpty) return here
        var reach = maxOf(bottom + 1, KeyPages.holding(pages, to + (to - from + 1)))
        var stepped = 0
        var next = bottom + 1
        while (next <= reach && next <= pages.lastIndex && stepped < MAX_PAGES_STEPPED_OVER) {
            val page = pages[next]
            if ((page.first..page.last).none { eligible(content.blocks[it], skeleton) }) {
                reach++
                stepped++
            }
            next++
        }
        return run(content, skeleton, pages, bottom + 1, reach, skip)
    }

    /**
     * The request for the pages numbered [firstPage] to [lastPage]: it opens on the first of them that has a paragraph to choose in
     * and takes the following ones as far as [limits] allow. A page with nothing to choose in is carried only between two that have.
     */
    private fun run(content: DocumentContent, skeleton: Skeleton, pages: List<KeyPage>, firstPage: Int, lastPage: Int, skip: Set<Int>): KeyPlan {
        val blocks = content.blocks
        val chosen = ArrayList<Int>()
        var from = -1
        var to = -1
        var chars = 0
        // The text of the pages with nothing to choose in met since the last page taken.
        var between = 0
        var cut = false
        for (p in firstPage.coerceAtLeast(0)..lastPage.coerceAtMost(pages.lastIndex)) {
            val page = pages[p]
            val open = (page.first..page.last).filter { blocks[it].index !in skip && eligible(blocks[it], skeleton) }
            val size = (page.first..page.last).sumOf { blocks[it].text.length }
            if (open.isEmpty()) {
                if (from >= 0) between += size
                continue
            }
            if (from >= 0 && (chosen.size + open.size > limits.maxBlocks || chars + between + size > limits.maxChars)) {
                cut = true
                break
            }
            if (from < 0) from = page.first
            to = page.last
            chars += between + size
            between = 0
            // The first page always goes, even when it holds more paragraphs than a request takes: the rest is for a second one.
            if (open.size > limits.maxBlocks) {
                chosen.addAll(open.take(limits.maxBlocks))
                cut = true
                break
            }
            chosen.addAll(open)
        }
        if (chosen.isEmpty()) return NOTHING
        val asked = chosen.map { blocks[it].index }
        val message = KeyWire.compose(content, asked, from, to)
        return KeyPlan(asked, message.words, cut, message.text)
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
                    prompt = plan.message,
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
         * wait for the person to say to carry on. With the main model that should be a few dozen pages of a textbook (an estimate:
         * nothing was measured); with the small one it is never reached in practice.
         */
        const val PAUSE_STEP_USD: Double = 1.0
        private const val EPSILON = 1e-9

        /** The amount at which the automatic requests next pause, [acceptedUsd] being what was spent when the person last said to carry on. */
        fun pauseAt(acceptedUsd: Double): Double = (Math.floor(acceptedUsd.coerceAtLeast(0.0) / PAUSE_STEP_USD + EPSILON) + 1) * PAUSE_STEP_USD

        fun mustPause(spentUsd: Double, acceptedUsd: Double): Boolean = spentUsd + EPSILON >= pauseAt(acceptedUsd)

        private val NOTHING = KeyPlan(emptyList(), 0, false, "")

        /** How many pages with no paragraph to choose in the look ahead goes past, to prepare the page after them. */
        private const val MAX_PAGES_STEPPED_OVER = 2

        /** Sentences put forward in one paragraph, at most. */
        internal const val MAX_PICKED = 2

        internal val ROUTE = LlmRoute.CLOUD

        /**
         * The answer is a few characters a paragraph, but the cloud model's thinking shares this budget, and a request can carry
         * several pages. An answer cut short is billed and gives nothing: the ceiling is set well above what a request should use.
         * Only what is used is paid for.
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
