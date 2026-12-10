package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.SpeechAnswer
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.SpeechSource
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSession
import io.github.benidrissa.lectio.model.TranslationState
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.asBlock
import io.github.benidrissa.lectio.model.sentence
import io.github.benidrissa.lectio.model.targetSentence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The stops that end by themselves: the session tries again when it is told where the voice is. */
private val PASSING = setOf(TranslationProblem.OFFLINE, TranslationProblem.SERVICE_BUSY, TranslationProblem.RATE_LIMITED)

/** How long a session is given to try again after such a stop, before the stop is believed: a little more than its own settling time. */
private const val RETRY_GRACE_MILLIS = 1_500L

/**
 * What the voice says when it reads the translation: the text of each item of the request is asked for here, shortly before it is
 * said. The items keep the block and sentence numbers of the source document (see [SpeechSource]), so the highlight and the position
 * are those of the original; only the words change.
 *
 * It holds neither the view model nor anything of the screen: the player keeps it for as long as the request lives, with the screen
 * off and after the reader is closed. It therefore owns a translation session of its own, opened at the first text that needs it and
 * closed by [release]. The reader's session cannot serve: it is closed when the screen is left and rests while the player is open.
 *
 * Rules:
 * - Nothing is sent to the cloud before the person has said yes once in the reader (the note of the translation). Without it the
 *   answer is [SpeechAnswer.Stop], and the session is closed, so that nothing goes on by itself.
 * - The session is only told which block the voice is on ([TranslationSession.follow]); it translates that block and keeps its own
 *   bounded read-ahead in front of it, which keeps the translation ahead of the voice without ever translating the whole document.
 *   It is never resumed, never moved to the phone's model: a spending pause stays the person's to accept.
 * - A block that will never come (refused, checks failed) is announced when the voice gets to it, and not read.
 * - Two source sentences that the translation made into one are said once, with the first; with the second when the voice starts
 *   or lands on it.
 * - A block that is written in the language of the translation already is said as it is written.
 * - In skim mode, where an AI chose the sentences a paragraph puts forward, those are said and not the first one ([SkimPicks]).
 *
 * Known limit: a block flagged [io.github.benidrissa.lectio.model.TranslationFlag.PARTIAL] is read as it is shown on screen, so
 * some of its sentences may be said in the source language.
 *
 * [textFor] and [release] are called one at a time on the player's single thread; a cancelled call may still be unwinding when the
 * next one starts, so only plain fields are used. The work of the planner runs on [compute].
 */
internal class TranslatedSpeech(
    private val documentId: String,
    private val direction: TranslationDirection,
    private val content: DocumentContent,
    private val items: List<SpeechItem>,
    private val dictionary: List<PronunciationEntry>,
    private val translator: Translator,
    private val coach: Coach,
    private val settings: SettingsRepository,
    private val compute: CoroutineDispatcher,
    private val patienceMillis: Long = 120_000L,
    /** In skim mode with sentences chosen by an AI: what the screen puts forward, to say those and not the first sentence. */
    private val picks: SkimPicks? = null,
) : SpeechSource {
    private var session: TranslationSession? = null
    private var followed = -1
    private var prepared: TranslatedBlock? = null
    private var preparedItems: List<SpeechItem> = emptyList()

    /** The item that got its text last: the next one in the list follows it, any other is a start or a jump. */
    private var lastAsked = -1

    /** The only block the open session was told about, or -1 once it was told about several: see the same-language stop. */
    private var sole = -1

    /** A block the session found to be written in the language of the translation already: it is said as it is written. */
    private var asWritten: TranslatedBlock? = null

    override suspend fun textFor(index: Int, item: SpeechItem): SpeechAnswer {
        // The voice comes from the item before, as opposed to starting or landing here. (The sound between two sections is not
        // asked for: the item after it counts as a start, which is right, since it opens its block.)
        val follows = lastAsked == index - 1
        val answer = textOf(index, item, follows)
        // Only an item that got its text counts as passed: a wait that is cancelled (a jump) or a stop leaves it unsaid.
        if (answer != SpeechAnswer.Stop) lastAsked = index
        return answer
    }

    private suspend fun textOf(index: Int, item: SpeechItem, follows: Boolean): SpeechAnswer {
        if (item.kind == SpeechKind.SECTION_CUE || item.kind == SpeechKind.NOTICE) return SpeechAnswer.Say(item.text)
        val source = content.blocks.getOrNull(item.block) ?: return SpeechAnswer.Skip
        return try {
            answer(index, item, source, follows)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SpeechAnswer.Stop
        }
    }

    private suspend fun answer(index: Int, item: SpeechItem, source: Block, follows: Boolean): SpeechAnswer {
        asWritten?.takeIf { it.block == item.block }?.let { return say(index, item, source, it, follows) }
        // Twice at most: a same-language stop is only believed from a session that was told about this block and no other.
        repeat(2) {
            if (!wayIsClear()) {
                // The cloud is what would translate and the person has not said yes to it: an open session must not go on by itself.
                closeSession()
                return SpeechAnswer.Stop
            }
            val open = session ?: translator.open(documentId, direction).also { session = it }
            if (followed != item.block) {
                sole = if (followed == -1) item.block else -1
                followed = item.block
                open.follow(item.block, item.block)
            }
            when (val verdict = verdictIn(open.state.value, item.block, stops = false) ?: await(open, item.block)) {
                is Verdict.Ready -> return say(index, item, source, verdict.block, follows)
                // Announced where the voice gets to the block, then left out.
                Verdict.Failed ->
                    return if (follows && items.getOrNull(index - 1)?.block == item.block) SpeechAnswer.Skip else SpeechAnswer.Say(untranslatedNotice())
                is Verdict.Stopped -> {
                    if (verdict.problem != TranslationProblem.SAME_LANGUAGE) return SpeechAnswer.Stop
                    // The session looked at what it was to translate, found it written in the language of the translation already,
                    // and stopped to ask the person. Such a block is not translated: it is said as it is written. The stop does not
                    // name its block, so it is believed only from a session that knows this block alone; otherwise the block is
                    // asked again of a new session. Either way the session is closed: it stays stopped (it is the reader's that the
                    // person tells to carry on), and the next block gets a session of its own.
                    val aboutThisBlock = sole == item.block
                    closeSession()
                    if (aboutThisBlock) {
                        val kept = writtenAsItIs(source)
                        asWritten = kept
                        return say(index, item, source, kept, follows)
                    }
                }
                null -> return SpeechAnswer.Stop
            }
        }
        return SpeechAnswer.Stop
    }

    private sealed interface Verdict {
        data class Ready(val block: TranslatedBlock) : Verdict

        data object Failed : Verdict

        data class Stopped(val problem: TranslationProblem) : Verdict
    }

    /** What [state] says of [block]: its translation, that it will not come, or (with [stops]) that the session has stopped. */
    private fun verdictIn(state: TranslationState, block: Int, stops: Boolean = true): Verdict? {
        state.view[block]?.let { return Verdict.Ready(it) }
        if (state.view.failure(block) != null) return Verdict.Failed
        val problem = state.problem
        return if (stops && state.phase == TranslationPhase.STOPPED && problem != null) Verdict.Stopped(problem) else null
    }

    /** Waits for the block, for the reason it will not come, or for the session to stop, for as long as the patience lasts. */
    private suspend fun await(open: TranslationSession, block: Int): Verdict? = withTimeoutOrNull(patienceMillis) { settled(open, block) }

    private suspend fun settled(open: TranslationSession, block: Int): Verdict {
        var forgiven = false
        while (true) {
            val found = open.state.mapNotNull { verdictIn(it, block) }.first()
            // A stop for the network or a busy service may be an old one, left by the reading ahead: the session tries again a
            // moment after it is told where the voice is. It is given that moment, once.
            if (found is Verdict.Stopped && found.problem in PASSING && !forgiven) {
                forgiven = true
                delay(RETRY_GRACE_MILLIS)
            } else {
                return found
            }
        }
    }

    /** The reader's rule: nothing goes to the cloud for translation before the person has said yes once in the reader. */
    private suspend fun wayIsClear(): Boolean {
        if (AppSettings.HINT_TRANSLATION_NOTE in settings.current().hintsSeen) return true
        return !translator.availability().cloudReady
    }

    private fun untranslatedNotice(): String =
        if (direction.target.startsWith("fr")) "Passage non traduit, voir l'écran." else "Untranslated passage, see the screen."

    /** [source] as a block that is kept as it is: the same text, the same sentences. */
    private fun writtenAsItIs(source: Block): TranslatedBlock {
        val starts = source.sentenceStarts.ifEmpty { listOf(0) }
        return TranslatedBlock(source.index, source.text, starts, starts.indices.toList(), TranslatedOrigin.KEPT)
    }

    private suspend fun say(index: Int, item: SpeechItem, source: Block, tb: TranslatedBlock, follows: Boolean): SpeechAnswer {
        val shown = tb.asBlock(source)
        // The planner runs once for each translated block: the sentences of a block come one after the other.
        if (prepared !== tb) {
            val planned = withContext(compute) { coach.speech(DocumentContent(listOf(shown), content.sections), direction.target, false, dictionary, 0) }
            prepared = tb
            preparedItems = planned
        }
        // A translation that is one sentence for the whole block (the model could not be matched sentence by sentence) is said
        // whole, and so is an item that is not one sentence of its block (a heading; sentence -1).
        val oneSentence = shown.sentenceStarts.size <= 1

        // The skim, where an AI chose the sentences of this paragraph: they are said in place of the first one, in the order of
        // the text, and the highlight goes to the first of them.
        val chosen = if (item.kind == SpeechKind.TEXT) picks?.of(source).orEmpty() else emptyList()
        if (chosen.isNotEmpty()) {
            val targets = chosen.map { if (oneSentence) 0 else tb.targetSentence(it) }.distinct()
            val spoken = targets.joinToString(" ") { t -> preparedItems.filter { oneSentence || it.sentence == t }.joinToString(" ") { it.text } }
            if (spoken.isNotBlank()) {
                val text = if (oneSentence) shown.text.trim() else targets.joinToString(" ") { shown.sentence(it) }
                return SpeechAnswer.Say(spoken, text, chosen.first())
            }
        }

        fun targetOf(of: SpeechItem): Int = if (oneSentence || of.sentence < 0) 0 else tb.targetSentence(of.sentence)
        val target = targetOf(item)
        // Said already, with the item before: two sentences of the source that the translation made into one. Only when the voice
        // comes from that item: when it starts or lands on the second of the two, the sentence has not been heard.
        val previous = items.getOrNull(index - 1)
        if (follows && item.kind != SpeechKind.HEADING && previous != null && previous.block == item.block && previous.kind.isSentence() && targetOf(previous) == target) {
            return SpeechAnswer.Skip
        }
        val whole = item.kind == SpeechKind.HEADING || item.sentence < 0 || oneSentence
        val spoken = if (whole) preparedItems.joinToString(" ") { it.text } else preparedItems.filter { it.sentence == target }.joinToString(" ") { it.text }
        if (spoken.isBlank()) return SpeechAnswer.Skip
        return SpeechAnswer.Say(spoken, if (whole) shown.text.trim() else shown.sentence(target))
    }

    private fun SpeechKind.isSentence() = this != SpeechKind.HEADING && this != SpeechKind.NOTICE && this != SpeechKind.SECTION_CUE

    private fun closeSession() {
        val open = session ?: return
        session = null
        followed = -1
        sole = -1
        try {
            open.close()
        } catch (e: Exception) {
            // Closing a session that is already gone changes nothing for the person.
        }
    }

    override fun release() {
        closeSession()
        prepared = null
        preparedItems = emptyList()
        asWritten = null
        lastAsked = -1
    }
}
