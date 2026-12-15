package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmDocument
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmImage
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmTurn
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.model.SocraticPages
import io.github.benidrissa.lectio.model.SocraticSpeaker
import io.github.benidrissa.lectio.model.SocraticTurn

/** What the tutor concluded on a chapter already worked: it is what the next chapters are told about it. */
data class SocraticNote(val title: String, val text: String)

/** What the tutor teaches from in one conversation: the book it belongs to, and the chapter itself, as Markdown. */
data class SocraticSession(
    val bookTitle: String,
    val author: String?,
    /** The table of contents, one heading per line (see [SocraticSessions.of]). Blank for a document without headings. */
    val outline: String,
    val chapterTitle: String,
    val text: String,
    /** True when the chapter held more than the tutor is given: [text] is then its beginning. */
    val cut: Boolean = false,
) {
    /** What tells this text from another one under the same blocks: a conversation held on another text is not taken up. */
    val textMark: Int get() = SocraticUnits.textMark(text)
}

object SocraticSessions {
    /** The session on [unit] of [content]. At most [maxChars] characters of the chapter are given, whole lines only. */
    fun of(bookTitle: String, author: String?, content: DocumentContent, unit: SocraticUnit, chapterTitle: String, maxChars: Int = SocraticLimits().maxChapterChars): SocraticSession {
        val whole = SocraticMarkdown.of(content, unit.firstBlock, unit.lastBlock)
        // Cut at the end of a line, so that no paragraph, no row of a table is given by halves.
        val text = if (whole.length <= maxChars) whole else whole.take(maxChars).substringBeforeLast('\n', whole.take(maxChars)).trimEnd()
        return SocraticSession(bookTitle.trim(), author?.trim(), SocraticPrompts.outline(content), chapterTitle.trim(), text, cut = text.length < whole.length)
    }
}

/** What keeps a conversation with the Socratic tutor within bounds. */
data class SocraticLimits(
    /** A chapter is closed by the tutor at this many messages of the reader: a longer conversation loses its thread and costs more with each message. */
    val maxReaderMessages: Int = 60,
    val maxMessageChars: Int = 2_000,
    /** A safety far above what the cut of a document gives ([SocraticCut.maxWords] words): about fifty pages. */
    val maxChapterChars: Int = 150_000,
    /** The reader's messages on one idea before the app tells the tutor to say what the text establishes and move on. */
    val maxAttempts: Int = 2,
    /** How much of each earlier chapter's conclusion the next chapters are told, and of how many chapters. */
    val maxNoteChars: Int = 500,
    val maxNotes: Int = 8,
    /** The pictures the reader may join to their answers in one chapter: each is sent again with every message that follows it. */
    val maxPictures: Int = 8,
)

/** A message of the tutor as the screen shows it, and what it says about where the work stands. */
class SocraticReading(
    /** The message without the plan and the marks. */
    val shown: String,
    /** The ideas of the plan when this message holds one; null otherwise. */
    val plan: List<String>?,
    /** The idea being worked and how many there are, from the mark that ends the message; null when it has none. */
    val idea: Int?,
    val ideas: Int?,
    /** True when the message closes the chapter. */
    val done: Boolean,
)

/** Where a conversation stands, read from the tutor's own messages. */
data class SocraticProgress(
    /** The ideas of the chapter, as the tutor planned them. Empty when it wrote no plan. */
    val plan: List<String> = emptyList(),
    /** The idea being worked, from 1; 0 before the first mark. */
    val idea: Int = 0,
    /** How many ideas there are: the size of [plan], or what the marks say when there is no plan. */
    val ideas: Int = 0,
    /** How many messages the reader has sent since [idea] became the idea being worked. */
    val attempts: Int = 0,
    val done: Boolean = false,
)

class SocraticReply(val turn: SocraticTurn, val done: Boolean, val engine: AiEngineKind, val model: String, val usage: LlmUsage?)

/**
 * The Socratic tutor: a way to master a document without reading it. The tutor is given one chapter at a time; it plans the ideas
 * to master, brings each one in with a question, says what the text establishes once the reader has tried, and has it said again
 * in the reader's words (see [SocraticPrompts]). It holds no state: the conversation is kept by the caller, as it was held, and
 * handed back for each answer.
 *
 * Only the cloud model answers. The chapter is too long for a model that runs on a phone, and leading this dialogue asks for more
 * than such a model gives: when the cloud may not be used, this tutor is not available, and nothing is ever sent.
 *
 * A chapter of a PDF can be given with its original pages, already deposited at the service ([SocraticPages]): the tutor then
 * sees the figures and the formulas as the book prints them, which the text alone cannot give it. A conversation keeps what it
 * started with, the pages or the text alone, to its end.
 */
class SocraticTutor(
    private val llm: LlmClient,
    val limits: SocraticLimits = SocraticLimits(),
    /** True when the person chose, in the settings, that only the model on the phone may answer. */
    private val phoneOnly: () -> Boolean = { false },
) {
    /** True when the cloud model can answer now, and the person has not asked for the phone alone. */
    suspend fun ready(): Boolean = !phoneOnly() && llm.ready(LlmRoute.CLOUD) == AiEngineKind.CLOUD

    /** True when the person's own choice rules the cloud out, whatever key they gave. */
    fun phoneOnlyChosen(): Boolean = phoneOnly()

    /** The message that starts a chapter, written by the app in the reader's place. [earlier] are the chapters already closed, the last one worked first. */
    fun opening(earlier: List<SocraticNote>): SocraticTurn {
        val notes = earlier.take(limits.maxNotes).map { SocraticNote(oneLine(it.title).take(MAX_TITLE), oneLine(it.text).take(limits.maxNoteChars)) }
        return SocraticTurn(SocraticSpeaker.APP, SocraticPrompts.opening(notes.firstOrNull(), notes))
    }

    /**
     * The reader's message [text] after [turns], with what the app adds under it: where the work stands and, when the message
     * comes with a picture, the reference [picture] it is kept under.
     */
    fun readerTurn(text: String, turns: List<SocraticTurn>, picture: String? = null): SocraticTurn {
        val message = text.trim().take(limits.maxMessageChars)
        val joined = picture?.let { SocraticTurn.pictureLine(it) }
        val sentSoFar = turns.count { it.speaker == SocraticSpeaker.READER }
        val standing =
            if (sentSoFar + 1 >= limits.maxReaderMessages) {
                SocraticPrompts.LAST_EXCHANGE
            } else {
                val progress = Socratic.progress(turns)
                if (progress.idea in 1..progress.ideas) {
                    SocraticPrompts.reminder(progress.idea, progress.ideas, progress.plan.getOrNull(progress.idea - 1).orEmpty(), progress.attempts + 1, limits.maxAttempts)
                } else {
                    ""
                }
            }
        return SocraticTurn(SocraticSpeaker.READER, message, listOfNotNull(joined, standing.takeIf { it.isNotEmpty() }).joinToString("\n"))
    }

    /** How many pictures the reader may still join in the chapter of [turns]. */
    fun remainingPictures(turns: List<SocraticTurn>): Int = (limits.maxPictures - Socratic.pictures(turns).size).coerceAtLeast(0)

    /** The message that asks the tutor to close the chapter now, written by the app in the reader's place. */
    fun closing(): SocraticTurn = SocraticTurn(SocraticSpeaker.APP, SocraticPrompts.CLOSE_NOW)

    /** How many messages the reader may still send after [turns]. */
    fun remaining(turns: List<SocraticTurn>): Int = (limits.maxReaderMessages - turns.count { it.speaker == SocraticSpeaker.READER }).coerceAtLeast(0)

    /**
     * The tutor's answer to the last of [turns], which must be the reader's or the app's. [pages] are the original pages of the
     * chapter, deposited at the service, when the conversation is held with them. [pictures] gives, for each picture the reader
     * joined that the service holds, the name of its deposit by its reference: a picture that is not there is left out, and its
     * message says that one was joined. Throws [LlmException] when the cloud model does not answer (and when it may not be
     * asked), and [IllegalArgumentException] when there is nothing to answer.
     */
    suspend fun reply(session: SocraticSession, turns: List<SocraticTurn>, pages: SocraticPages? = null, pictures: Map<String, String> = emptyMap()): SocraticReply {
        require(turns.isNotEmpty() && turns.last().speaker != SocraticSpeaker.TUTOR) { "The last message must be the reader's or the app's." }
        require(turns.first().speaker != SocraticSpeaker.TUTOR) { "A conversation does not start with the tutor." }
        require(pages == null || pages.fileId.isNotBlank()) { "The pages must be deposited before the tutor is asked." }
        // Never the cloud when the person chose the phone alone, whatever happened since the screen opened.
        if (phoneOnly()) throw LlmException(LlmFailure.NOT_READY)
        val sides = merged(turns, pictures)
        val request =
            LlmRequest(
                system = SocraticPrompts.system(session, pages?.let { it.first..it.last }),
                prompt = sides.last().text,
                history = sides.dropLast(1),
                maxOutputTokens = MAX_OUTPUT_TOKENS,
                route = LlmRoute.CLOUD,
                // The same for every message of a chapter: a change of effort would lose the cache.
                effort = LlmEffort.LOW,
                // The rules and the chapter are the same from the first message to the last, and the conversation is sent again
                // whole each time: both are paid in full once, then at the cache's price.
                cacheSystem = true,
                cacheConversation = true,
                documents = pages?.let { listOf(LlmDocument(it.fileId, SocraticPrompts.pagesTitle(it.first..it.last))) }.orEmpty(),
                images = sides.last().images,
            )
        val reply = llm.complete(request)
        val raw = reply.text.trim()
        val reading = Socratic.read(raw)
        // A plan and nothing else, or nothing at all: nothing to show, so nothing is kept and the message can be sent again.
        if (reading.shown.isEmpty()) throw LlmException(LlmFailure.OTHER, detail = LlmDetail.EMPTY, usage = reply.usage)
        return SocraticReply(SocraticTurn(SocraticSpeaker.TUTOR, raw), reading.done, reply.engine, reply.model, reply.usage)
    }

    /** The conversation as the service wants it: two sides that take turns, the reader's side first. */
    private fun merged(turns: List<SocraticTurn>, pictures: Map<String, String>): List<LlmTurn> {
        val out = ArrayList<LlmTurn>()
        for (turn in turns) {
            val said = turn.sent.trim()
            if (said.isEmpty()) continue
            val fromModel = turn.speaker == SocraticSpeaker.TUTOR
            val reference = turn.picture
            val images = reference?.let { pictures[it] }?.takeIf { it.isNotBlank() }?.let { listOf(LlmImage(it)) }.orEmpty()
            // A message that says a picture is joined, without the picture: the tutor is told, so that it does not describe what it never saw.
            val text = if (reference != null && images.isEmpty()) said + "\n" + SocraticPrompts.PICTURE_UNAVAILABLE else said
            val previous = out.lastOrNull()
            if (previous != null && previous.fromModel == fromModel) {
                out[out.lastIndex] = LlmTurn(fromModel, previous.text + "\n\n" + text, previous.images + images)
            } else {
                out.add(LlmTurn(fromModel, text, images))
            }
        }
        return out
    }

    private fun oneLine(text: String): String = text.replace(Whitespace, " ").trim()

    private companion object {
        /** A plan and a short message fit well below this; thinking has its own budget (see the cloud client). */
        const val MAX_OUTPUT_TOKENS = 1_500
        const val MAX_TITLE = 120
        val Whitespace = Regex("\\s+")
    }
}

/** Reading what the tutor wrote: the app follows the work from the tutor's own plan and marks, and shows neither. */
object Socratic {
    fun read(raw: String): SocraticReading {
        // A plan the model forgot to close ends at the first blank line: what it holds must never reach the screen.
        val planned = SocraticPrompts.PLAN.find(raw) ?: SocraticPrompts.OPEN_PLAN.find(raw)
        val plan = planned?.let { planLines(it.groupValues[1]) }?.takeIf { it.isNotEmpty() }
        val mark = SocraticPrompts.IDEA_MARK.findAll(raw).lastOrNull()
        val ideas = mark?.groupValues?.get(2)?.toIntOrNull()?.takeIf { it in 1..MAX_IDEAS }
        val idea = mark?.groupValues?.get(1)?.toIntOrNull()?.takeIf { ideas != null && it in 1..ideas }
        // The chapter is closed by the mark that ends the message, not by one the tutor merely quotes while speaking.
        val done = raw.lines().lastOrNull { it.isNotBlank() }?.let { SocraticPrompts.DONE_MARK.containsMatchIn(it) } == true
        val shown =
            (if (planned == null) raw else raw.removeRange(planned.range))
                .replace(SocraticPrompts.IDEA_MARK, "")
                .replace(SocraticPrompts.DONE_MARK, "")
                .lines()
                .joinToString("\n") { it.trimEnd() }
                .replace(BlankLines, "\n\n")
                .trim()
        return SocraticReading(shown, plan, idea, if (idea != null) ideas else null, done)
    }

    /** Where the conversation [turns] stands. */
    fun progress(turns: List<SocraticTurn>): SocraticProgress {
        var plan = emptyList<String>()
        var idea = 0
        var marked = 0
        var attempts = 0
        var done = false
        for (turn in turns) {
            when (turn.speaker) {
                SocraticSpeaker.TUTOR -> {
                    val reading = read(turn.text)
                    if (plan.isEmpty() && reading.plan != null) plan = reading.plan
                    if (reading.idea != null && reading.ideas != null) {
                        // The plan says how many ideas there are; the marks only when there is no plan.
                        val count = if (plan.isNotEmpty()) plan.size else reading.ideas
                        val now = reading.idea.coerceIn(1, count)
                        if (now != idea) attempts = 0
                        idea = now
                        marked = count
                    }
                    if (reading.done) done = true
                }
                SocraticSpeaker.READER -> attempts++
                SocraticSpeaker.APP -> Unit
            }
        }
        val ideas = if (plan.isNotEmpty()) plan.size else marked
        return SocraticProgress(plan, idea.coerceAtMost(ideas), ideas, attempts, done)
    }

    /** The reference of the picture the reader joined to [turn], or null (see [SocraticTurn.picture]). */
    fun pictureOf(turn: SocraticTurn): String? = turn.picture

    /** The references of the pictures joined in [turns], in their order. */
    fun pictures(turns: List<SocraticTurn>): List<String> = turns.mapNotNull { it.picture }

    /** What the tutor concluded on a closed chapter, for the chapters that follow: its last message, as the screen showed it. */
    fun conclusion(turns: List<SocraticTurn>): String = turns.lastOrNull { it.speaker == SocraticSpeaker.TUTOR }?.let { read(it.text).shown }.orEmpty()

    /** The ideas of a plan, one per numbered line; a line without a number carries on the idea above it. */
    private fun planLines(block: String): List<String> {
        val ideas = ArrayList<String>()
        for (raw in block.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val numbered = Numbering.containsMatchIn(line)
            val text = Numbering.replace(line, "").trim()
            if (text.isEmpty()) continue
            if (numbered || ideas.isEmpty()) ideas.add(text) else ideas[ideas.lastIndex] = ideas.last() + " " + text
        }
        return ideas.take(MAX_IDEAS)
    }

    private const val MAX_IDEAS = 12
    private val Numbering = Regex("^(?:\\d+\\s*[.)\\-:]|[-•*])\\s*")
    private val BlankLines = Regex("\\n{3,}")
}
